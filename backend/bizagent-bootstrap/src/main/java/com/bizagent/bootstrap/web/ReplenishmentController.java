package com.bizagent.bootstrap.web;

import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.service.AgentConversationStore;
import com.bizagent.agent.service.AgentTasks;
import com.bizagent.business.api.command.ReplenishmentOperations.Proposal;
import com.bizagent.business.api.query.BusinessQueries.Contributions;
import com.bizagent.business.api.query.BusinessQueries.InventoryPosition;
import com.bizagent.business.api.query.BusinessQueries.SalesSummary;
import com.bizagent.common.error.ApiError;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.execution.api.ReplenishmentViews.Citation;
import com.bizagent.execution.api.ReplenishmentViews.Draft;
import com.bizagent.execution.api.ReplenishmentViews.Source;
import com.bizagent.execution.service.ReplenishmentService;
import com.bizagent.execution.service.ReplenishmentService.Scope;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.knowledge.api.KnowledgeQueries;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Locale;

/** 用 HTTP 会话连接只读分析与人工审批。只有组装层读取分析任务，执行模块不依赖 Agent。 */
@RestController
@RequestMapping("/api/execution/replenishments")
@Profile("local & !demo & !prod & !production")
final class ReplenishmentController {
    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private final AgentTasks analyses;
    private final ReplenishmentService execution;
    private final JsonMapper json;

    ReplenishmentController(AgentTasks analyses, ReplenishmentService execution, JsonMapper json) {
        this.analyses = analyses;
        this.execution = execution;
        this.json = json;
    }

    /** 只接受已归属且成功的分析编号。金额、件数、SKU 和规则全部来自应用证据。 */
    @PostMapping("/previews")
    Draft preview(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access, @RequestBody String raw) {
        var body = parse(raw);
        String taskId = identifier(body.path("taskId").asText());
        var scope = mutationScope(access, body, taskId);
        fields(scope, taskId, body, "taskId");
        var task = analyses.get(AgentConversationStore.bind(access, scope.tenant(), scope.shop()), taskId);
        if (task.status() != TaskStatus.SUCCEEDED || task.result() == null) throw invalidAnalysis();
        return execution.preview(scope, verifiedSource(taskId, task.result()));
    }

    @GetMapping
    List<Draft> list(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                     @RequestParam long tenantId, @RequestParam long shopId) {
        return execution.list(ReplenishmentService.bind(access, tenantId, shopId));
    }

    @GetMapping("/{id}")
    Draft detail(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access, @PathVariable String id,
                 @RequestParam long tenantId, @RequestParam long shopId) {
        return execution.detail(ReplenishmentService.bind(access, tenantId, shopId), identifier(id));
    }

    /** 客户端只提交同一预览标识和重放键。 */
    @PostMapping("/{id}/submit")
    Draft submit(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                 @PathVariable String id, @RequestBody String raw) {
        var body = parse(raw);
        id = identifier(id);
        var scope = mutationScope(access, body, id);
        fields(scope, id, body, "clientKey");
        return execution.submit(scope, id, identifier(body.path("clientKey").asText()));
    }

    /** 主管只能处理所见状态版本。通过和驳回都不能改写冻结参数。 */
    @PostMapping("/{id}/decision")
    Draft decide(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                 @PathVariable String id, @RequestBody String raw) {
        var body = parse(raw);
        id = identifier(id);
        var scope = mutationScope(access, body, id);
        fields(scope, id, body, "revision", "approve", "reason");
        var revision = body.path("revision");
        var approve = body.path("approve");
        var reasonNode = body.path("reason");
        String reason = reasonNode.isString() ? reasonNode.asText().strip() : "";
        if (!revision.isIntegralNumber() || !revision.canConvertToInt() || revision.asInt() < 1
                || !approve.isBoolean() || !reasonNode.isString() || reason.length() > 240
                || (approve.asBoolean() ? !reason.isEmpty() : reason.isEmpty())) {
            throw new InvalidRequestException("请提交有效版本。驳回时填写原因，通过时原因留空。");
        }
        return execution.decide(scope, id, revision.asInt(), approve.asBoolean(), reason.isEmpty() ? null : reason);
    }

    /** 恢复只对原批准版本查询或明确申请一次人工重试。 */
    @PostMapping("/{id}/recover")
    Draft recover(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                  @PathVariable String id, @RequestBody String raw) {
        var body = parse(raw);
        id = identifier(id);
        var scope = mutationScope(access, body, id);
        fields(scope, id, body, "retry");
        if (!body.path("retry").isBoolean()) throw new InvalidRequestException("请选择核对或授权重试。");
        return execution.recover(scope, id, body.path("retry").asBoolean());
    }

    /** 仅输出执行模块生成的公开拒绝原因。 */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> rejected(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(new ApiError("EXECUTION_REJECTED", failure.getReason()));
    }

    /** 只解析应用保存的、过去已完成证据校验的答复。 */
    private Source verifiedSource(String taskId, JsonNode result) {
        var advice = result.path("advice");
        var quantity = advice.path("quantity");
        if (!"REPLENISHMENT".equals(result.path("focus").asText()) || !"SUGGESTED".equals(advice.path("status").asText())
                || !quantity.isIntegralNumber() || !quantity.canConvertToLong() || quantity.asLong() <= 0) {
            throw invalidAnalysis();
        }
        var stock = json.treeToValue(fact(result, "queryInventory").path("inventory"), InventoryPosition.class);
        var sales = json.treeToValue(fact(result, "querySalesStatistics").path("statistics"), SalesSummary.class);
        var contributions = json.treeToValue(fact(result, "querySkuContribution").path("contribution"), Contributions.class);
        var units = contributions.rows().stream().filter(row -> stock.sku().equals(row.sku())).findFirst()
                .orElseThrow(this::invalidAnalysis);
        var source = fact(result, "searchKnowledge").path("knowledge").path("references");
        for (var reference : source) {
            String policy = reference.path("policyCode").asText();
            if (KnowledgeQueries.REPLENISHMENT_POLICY.equals(policy)) {
                var citation = new Citation(reference.path("chunkId").asText(), reference.path("versionId").asLong(),
                        reference.path("documentName").asText(), reference.path("version").asInt(), reference.path("page").asInt());
                return new Source(taskId, Proposal.of(stock, sales, units, policy, quantity.asLong()), citation);
            }
        }
        throw invalidAnalysis();
    }

    /** 所需证据由服务端工具登记名定位。 */
    private JsonNode fact(JsonNode result, String tool) {
        for (var evidence : result.path("evidence")) {
            if (tool.equals(evidence.path("tool").asText())) return evidence.path("data");
        }
        throw invalidAnalysis();
    }

    private ResponseStatusException invalidAnalysis() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "分析缺少有效补货证据，请重新分析。");
    }

    /** 阻止重复键和尾随 JSON，限制本地审批请求的大小。 */
    private JsonNode parse(String raw) {
        if (raw.length() > 4096) throw new InvalidRequestException("审批请求过长。");
        try {
            var node = STRICT.readTree(raw);
            if (node != null && node.isObject()) return node;
        } catch (JacksonException malformed) {
            throw new InvalidRequestException("审批请求不是有效 JSON。");
        }
        throw new InvalidRequestException("审批请求必须是 JSON 对象。");
    }

    private Scope mutationScope(IamRequestAccess access, JsonNode body, String reference) {
        var tenant = body.path("tenantId");
        var shop = body.path("shopId");
        if (!tenant.isIntegralNumber() || !tenant.canConvertToLong() || tenant.asLong() <= 0
                || !shop.isIntegralNumber() || !shop.canConvertToLong() || shop.asLong() <= 0) {
            throw new InvalidRequestException("请选择有效的租户和店铺。");
        }
        return execution.bindMutation(access, tenant.asLong(), shop.asLong(), reference);
    }

    /** 只接受该动作规定的字段。额外的数量、政策、审批人等不进入服务层。 */
    private void fields(Scope scope, String id, JsonNode body, String... expected) {
        if (body.size() != expected.length + 2 || !List.of(expected).stream().allMatch(body::has)) {
            execution.recordInvalidPayload(scope, id);
            throw new InvalidRequestException("审批参数超出允许范围。");
        }
    }

    private String identifier(String raw) {
        var value = raw.toLowerCase(Locale.ROOT);
        if (!value.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")) {
            throw new InvalidRequestException("请求编号无效。");
        }
        return value;
    }
}
