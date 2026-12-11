package com.bizagent.agent.service;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.dto.AgentUi;
import com.bizagent.agent.dto.AgentUi.PresentationFormat;
import com.bizagent.agent.harness.AgentUiBinder;
import com.bizagent.agent.mcp.SupplierContract;
import com.bizagent.agent.dto.ConversationViews.Conversation;
import com.bizagent.agent.dto.ConversationViews.HistoryTurn;
import com.bizagent.agent.dto.ConversationViews.RecentHistory;
import com.bizagent.agent.dto.ConversationViews.Task;
import com.bizagent.agent.dto.ConversationViews.TaskStatus;
import com.bizagent.agent.dto.ConversationViews.ToolStep;
import com.bizagent.agent.dto.ConversationViews.TurnContext;
import com.bizagent.agent.mapper.ConversationMapper;
import com.bizagent.agent.mapper.ConversationMapper.Owner;
import com.bizagent.agent.mapper.ConversationMapper.TaskRow;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import com.bizagent.knowledge.api.KnowledgeQueries;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashSet;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** 在 MySQL 维护会话所有权、消息、任务状态和有限的可重放工具记录。 */
@Service
@Profile("local & !demo & !prod & !production")
public class AgentConversationStore {
    private static final TypeReference<List<ToolStep>> STEPS = new TypeReference<>() {};
    /** 模型上下文按同一会话读取最近问答，轮数与单条文本长度分别限制。 */
    private static final int CONTEXT_TURNS = 8;
    private static final int CONTEXT_TEXT_LIMIT = 400;
    private final ConversationMapper mapper;
    private final JsonMapper json;
    private final KnowledgeQueries knowledge;
    private final IamAuthority iam;
    private final TransactionTemplate deliveries;

    AgentConversationStore(ConversationMapper mapper, JsonMapper json, KnowledgeQueries knowledge,
                           IamAuthority iam, PlatformTransactionManager transactions) {
        this.mapper = mapper;
        this.json = json;
        this.knowledge = knowledge;
        this.iam = iam;
        deliveries = new TransactionTemplate(transactions);
        deliveries.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 捕获当前真实用户与店铺。请求中的范围只用于识别跨标签页错配。
     *
     * @param recheck IAM 提供的原 Session 复核入口
     * @param tenantId 页面预期租户
     * @param shopId 页面预期店铺
     * @return 服务端绑定范围和供长任务使用的复核能力
     * @throws AccessDeniedException 无当前经营权限或页面范围错配
     */
    public static Scope bind(IamRequestAccess recheck, long tenantId, long shopId) {
        var initial = recheck.current();
        initial.requireShop(IamSession.DASHBOARD_READ, tenantId, shopId);
        return new Scope(initial, recheck);
    }

    /**
     * 读取当前用户在已选店铺的会话列表，交付前再次检查权限。
     *
     * @param scope 服务端已绑定的请求范围
     * @param offset 按最近活动倒序分页的起点
     * @return 当前可见的会话条目，最多 40 项
     * @throws AccessDeniedException 已失去当前范围的读取权限
     */
    public List<Conversation> list(Scope scope, int offset) {
        var rows = mapper.list(scope.owner(), checkedOffset(offset));
        scope.check(false);
        return rows;
    }

    /**
     * 在当前真实范围内创建空会话。
     *
     * @param scope 服务端绑定的用户及店铺
     * @return 新会话的 ID、默认标题和更新时间
     * @throws AccessDeniedException 提交前授权失效
     */
    public Conversation create(Scope scope) {
        scope.check(false);
        String id = UUID.randomUUID().toString();
        mapper.create(scope.owner(), id, "新对话");
        return find(scope, id);
    }

    /**
     * 修改唯一归属会话的标题及活动时间。
     *
     * @param scope 服务端绑定的用户及店铺
     * @param id 目标会话
     * @param title 1 至 80 字的标题
     * @return 修改后的会话条目
     * @throws InvalidRequestException 标题长度非法
     * @throws ResponseStatusException 会话已删除或不在当前范围内
     * @throws AccessDeniedException 当前经营权限失效
     */
    public Conversation rename(Scope scope, String id, String title) {
        scope.check(false);
        String value = requireText(title, 80, "请输入 1 至 80 字的会话名称。");
        if (mapper.rename(scope.owner(), id, value) == 0) throw missing();
        return find(scope, id);
    }

    /**
     * 删除当前范围内的历史会话及关联消息。活跃任务需要先结束。
     *
     * @param scope 服务端绑定的用户及店铺
     * @param id 目标会话
     * @throws ResponseStatusException 会话不可见或仍有任务在执行
     * @throws AccessDeniedException 当前经营权限失效
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(Scope scope, String id) {
        lock(scope, id);
        if (mapper.active(id) != null) throw busyConversation();
        scope.check(false);
        mapper.delete(scope.owner(), id);
    }

    /**
     * 读取会话最近的消息与任务状态，逐次排除超出当前工具权限的历史结果。
     *
     * @param scope 服务端绑定的用户及店铺
     * @param id 目标会话
     * @param offset 从最新一轮向前翻页的起点
     * @return 当前可见问答和基于源记录的下一页位置，最新在前
     * @throws ResponseStatusException 会话不可见
     * @throws AccessDeniedException 查询过程中权限发生变化
     */
    public HistoryPage history(Scope scope, String id, int offset) {
        find(scope, id);
        boolean inventory = scope.hasInventory();
        var rows = mapper.history(scope.owner(), id, inventory, checkedOffset(offset));
        var current = scope.check(inventory);
        int scanned = Math.min(rows.size(), ConversationMapper.HISTORY_PAGE_SIZE);
        var items = rows.stream().limit(scanned).map(row -> snapshot(row).task())
                .filter(task -> visibleKnowledge(current, task.result(), task.steps())).toList();
        return new HistoryPage(items, rows.size() > scanned ? offset + scanned : null);
    }

    /**
     * 将本会话已完成的原答复投影为另一种显示格式。先读取并校验原任务，绑定新布局后在交付门禁中再次核权。
     * 原答复、时间口径和工具记录保持原值。本操作不创建新任务或产生业务查询。
     *
     * @param scope 当前服务端会话、用户及已选店铺
     * @param conversationId 原任务归属的会话
     * @param taskId 用于定位服务端快照的原任务标识
     * @param format 用户显式选择的显示格式
     * @return 仅供当前页面使用的已核验布局
     * @throws ResponseStatusException 原任务不可见或没有可转换布局
     * @throws AccessDeniedException 原快照与范围不符、证据失效或当前授权撤销
     */
    public AgentUi presentation(Scope scope, String conversationId, String taskId, PresentationFormat format) {
        var item = poll(scope, taskId);
        if (!item.task().conversationId().equals(conversationId)) throw missing();
        requireDelivery(scope, item);
        var answer = item.task().result();
        if (item.task().status() != TaskStatus.SUCCEEDED || answer == null || verifiedFocus(answer) == null) {
            throw unavailablePresentation();
        }
        var owner = scope.owner();
        var savedScope = answer.path("scope");
        if (!taskId.equals(answer.path("requestId").asText()) || savedScope.path("tenantId").asLong() != owner.tenantId()
                || savedScope.path("shopId").asLong() != owner.shopId() || !answer.path("analysisDate").isString()) {
            throw new AccessDeniedException("Invalid snapshot scope");
        }
        var layout = answer.path("ui");
        if (!layout.isObject()) throw unavailablePresentation();
        AgentUi projection;
        try {
            projection = AgentUiBinder.project(json.treeToValue(layout, AgentUi.class), answer, format);
        } catch (JacksonException invalid) {
            throw unavailablePresentation();
        }
        if (projection == null) throw unavailablePresentation();
        // 仅在锁内放行内存布局。普通 HTTP 响应由 Controller 在事务结束后序列化。
        return authorizedDelivery(scope, item, () -> projection);
    }

    /** 受理时在一个事务中创建任务和用户消息。客户端重发相同问题时返回原任务。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    Submission submit(Scope scope, String id, String key, String question, AgentAnswer.ModelState model, String requested) {
        String trimmed = requireText(question, 400, "请输入 1 至 400 字的经营问题。");
        lock(scope, id);
        var existing = mapper.submission(scope.owner(), id, key);
        if (existing != null) {
            var replay = snapshot(existing);
            requireDelivery(scope, replay);
            if (!existing.question().equals(trimmed) || !java.util.Objects.equals(existing.requestedModel(), requested)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同一提交标识对应了不同的问题或模型。");
            }
            return new Submission(replay.task(), false);
        }
        if (mapper.active(id) != null) throw busyConversation();
        scope.check(scope.hasInventory());
        String taskId = UUID.randomUUID().toString();
        mapper.submit(taskId, id, key, model.mode(), model.name(), scope.hasInventory(), requested);
        mapper.message(taskId, "USER", trimmed);
        mapper.touch(id);
        return new Submission(snapshot(mapper.task(scope.owner(), taskId)).task(), true);
    }

    /** 读取当前范围内的任务，并将数据库快照投影成可重放的序列。 */
    Snapshot load(Scope scope, String id) {
        var item = poll(scope, id);
        requireDelivery(scope, item);
        return item;
    }

    /** 普通读回和连接预检使用当前身份及引用范围。 */
    void requireDelivery(Scope scope, Snapshot item) {
        var current = scope.check(item.inventoryScope());
        checkKnowledge(current, item.task().result(), item.task().steps());
    }

    /** 会话及数据授权行锁保护单帧的非阻塞写入。出口变为不可写时保留原游标，重试时重新核权。 */
    boolean deliver(Scope scope, Snapshot item, java.util.function.BooleanSupplier write) {
        return authorizedDelivery(scope, item, write::getAsBoolean);
    }

    /** 将当前会话、角色权限和有效知识版本作为同一个放行边界。回调限内存处理或非阻塞整帧写入。 */
    private <T> T authorizedDelivery(Scope scope, Snapshot item, Supplier<T> release) {
        var sources = deliverySources(item.task().result(), item.task().steps());
        var required = new LinkedHashSet<String>();
        required.add(IamSession.DASHBOARD_READ);
        if (item.inventoryScope()) required.add(BusinessQueries.INVENTORY_READ);
        required.addAll(sources.permissions());
        return scope.recheck().withBoundSession(() -> deliveries.execute(transaction -> {
            iam.lockShopPermissions(scope.initial(), required);
            var current = scope.check(item.inventoryScope());
            sources.permissions().forEach(current::requirePermission);
            if (!sources.citations().isEmpty() && current.permissions().contains(KnowledgeQueries.MANAGE)) {
                iam.lockShopPermissions(current, Set.of(KnowledgeQueries.MANAGE));
            }
            knowledge.lockReferences(current, sources.citations());
            return release.get();
        }));
    }

    /** 订阅轮询仅查归属行，真正发出事件前还需核验当前 IAM。 */
    Snapshot poll(Scope scope, String id) {
        var row = mapper.task(scope.owner(), id);
        if (row == null) throw missing();
        return snapshot(row);
    }

    /** 装配同一会话最近仍可见的问答，遇到失效记录就截断，避免把更早的答复当成被隐藏的上一轮。 */
    TurnContext memory(Scope scope, String id) {
        var rows = mapper.recentAnswers(scope.owner(), id, CONTEXT_TURNS);
        var current = scope.check(scope.hasInventory());
        var turns = new ArrayList<HistoryTurn>();
        var permissions = new LinkedHashSet<String>();
        var citations = new LinkedHashSet<String>();
        JsonNode latest = null;
        for (var row : rows) {
            if (row.answer() == null || row.inventoryScope() && !scope.hasInventory()) break;
            try {
                var previous = snapshot(row).task();
                var answer = previous.result();
                String status = answer.path("status").asText();
                if (!"ANSWER".equals(status) && !"CLARIFY".equals(status)) break;
                var sources = deliverySources(answer, previous.steps());
                requireSources(current, sources);
                if (latest == null) latest = answer;
                if (row.inventoryScope()) permissions.add(BusinessQueries.INVENTORY_READ);
                permissions.addAll(sources.permissions());
                citations.addAll(sources.citations());
                var summary = answer.path("summary");
                if (!summary.isString() || summary.asString().isBlank()
                        || previous.question() == null || previous.question().isBlank()) break;
                turns.add(new HistoryTurn(contextText(previous.question()), contextText(summary.asString())));
            } catch (AccessDeniedException | JacksonException unavailable) {
                break;
            }
        }
        if (latest == null) return TurnContext.EMPTY;
        return contextOf(latest, new RecentHistory(turns.reversed(), permissions, List.copyOf(citations)));
    }

    /** 限定每条历史文本的 Unicode 字符数，避免截断成半个字符。 */
    private String contextText(String text) {
        int length = Math.min(text.codePointCount(0, text.length()), CONTEXT_TEXT_LIMIT);
        return text.substring(0, text.offsetByCodePoints(0, length));
    }

    /** 只从最近一条授权结果恢复明确的 SKU、周期、焦点和知识话题。 */
    private TurnContext contextOf(JsonNode answer, RecentHistory history) {
        var facts = answer.path("evidence");
        var skus = new HashSet<String>();
        var windows = new HashSet<Integer>();
        var topics = new HashSet<String>();
        for (var fact : facts) {
            var args = fact.path("arguments");
            var sku = args.path("sku");
            if (sku.isString() && sku.asString().matches("[A-Z0-9][A-Z0-9._-]{0,39}")) {
                skus.add(sku.asString());
            }
            var days = args.path("days");
            if (days.isIntegralNumber() && days.asInt() >= 1 && days.asInt() <= 30) {
                windows.add(days.asInt());
            }
            var query = args.path("query");
            if ("searchKnowledge".equals(fact.path("tool").asText()) && query.isString() && query.asString().length() <= 400
                    && !fact.path("data").path("knowledge").path("references").isEmpty()) topics.add(query.asString());
        }
        return new TurnContext(skus.size() == 1 ? skus.iterator().next() : null,
                windows.size() == 1 ? windows.iterator().next() : null, verifiedFocus(answer),
                topics.size() == 1 ? topics.iterator().next() : null, history);
    }

    /** 仅信任应用枚举和已答复状态，忽略旧结构及澄清意图。 */
    private AgentAnswer.Focus verifiedFocus(JsonNode answer) {
        var focus = answer.path("focus");
        if (!"ANSWER".equals(answer.path("status").asText()) || !focus.isString()) return null;
        try {
            return AgentAnswer.Focus.valueOf(focus.asString());
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
    }

    /** 条件领取，取消、停机和重复提交路径都不能再次启动已领取任务。 */
    boolean start(String id) {
        return mapper.start(id) == 1;
    }

    /** 保存由 Harness 白名单事件转换出的工具进度。 */
    void step(String id, ToolStep step) {
        mapper.step(id, json.writeValueAsString(step));
    }

    /** 助手结果与成功状态原子提交，最后一次权限复核失败时回滚。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    boolean succeed(Scope scope, String id, AgentAnswer answer) {
        var result = json.valueToTree(answer);
        checkKnowledge(scope.check(scope.hasInventory()), result, List.of());
        if (mapper.finish(id, TaskStatus.SUCCEEDED, null) == 1) {
            mapper.message(id, "ASSISTANT", json.writeValueAsString(result));
            mapper.completedModel(id, answer.model().mode(), answer.model().name());
            checkKnowledge(scope.check(scope.hasInventory()), result, List.of());
            return true;
        }
        return false;
    }

    /** 任一来源已失效时隐藏整轮结果，保证已落库摘要与建议也不会泄漏。 */
    private boolean visibleKnowledge(IamSession current, JsonNode result, List<ToolStep> steps) {
        try {
            checkKnowledge(current, result, steps);
            return true;
        } catch (AccessDeniedException revoked) {
            return false;
        }
    }

    /** 从服务器保存的固定结构读取引用，当前版本和角色都必须仍然有效。 */
    private void checkKnowledge(IamSession current, JsonNode result, List<ToolStep> steps) {
        requireSources(current, deliverySources(result, steps));
    }

    /** 历史展示与模型上下文共用来源校验，引用须属于当下仍生效且对当前用户可见的版本。 */
    private void requireSources(IamSession current, DeliverySources sources) {
        sources.permissions().forEach(current::requirePermission);
        if (!sources.citations().isEmpty()) knowledge.requireReferences(current, sources.citations());
    }

    /** 提取进度及答案依赖的权限和稳定来源 ID，便于读回检查及发送锁定共用规则。 */
    private DeliverySources deliverySources(JsonNode result, List<ToolStep> steps) {
        var permissions = new LinkedHashSet<String>();
        if (steps.stream().anyMatch(step -> SupplierContract.TOOL.equals(step.tool()))) permissions.add(BusinessQueries.INVENTORY_READ);
        if (steps.stream().anyMatch(step -> "searchKnowledge".equals(step.tool()))) permissions.add(KnowledgeQueries.READ);
        var references = new ArrayList<String>();
        if (result == null) return new DeliverySources(permissions, references);
        for (var fact : result.path("evidence")) {
            String tool = fact.path("tool").asText();
            if (SupplierContract.TOOL.equals(tool)) permissions.add(BusinessQueries.INVENTORY_READ);
            if (!"searchKnowledge".equals(tool)) continue;
            permissions.add(KnowledgeQueries.READ);
            for (var ref : fact.path("data").path("knowledge").path("references")) {
                var id = ref.path("chunkId");
                if (!id.isString() || !id.asText().matches("[0-9]+-[0-9]+")) {
                    throw new AccessDeniedException("Invalid knowledge citation");
                }
                references.add(id.asText());
            }
        }
        return new DeliverySources(permissions, references);
    }

    /** 失败、超时和人工取消只允许先到的一个终态写入。 */
    boolean stop(String id, TaskStatus status, String error) {
        return mapper.finish(id, status, error) == 1;
    }

    /** 单实例恢复时终结全部遗留任务。 */
    void interruptUnfinished() {
        mapper.interruptUnfinished();
    }

    /** 读取所有者可见的条目，并在交付前排除查询过程中发生的撤权。 */
    private Conversation find(Scope scope, String id) {
        var item = mapper.find(scope.owner(), id);
        scope.check(false);
        if (item == null) throw missing();
        return item;
    }

    /** 所有提交和删除使用同一会话行锁，锁范围包含当前所有者。 */
    private void lock(Scope scope, String id) {
        scope.check(false);
        if (mapper.lock(scope.owner(), id) == null) throw missing();
    }

    /** 用实际持久化字段推导事件游标，保证同一任务重连时序号一致。 */
    private Snapshot snapshot(TaskRow row) {
        var steps = json.readValue(row.toolSteps(), STEPS);
        var answer = row.answer() == null ? null : json.readTree(row.answer());
        boolean started = row.startedAt() != null;
        int sequence = 1 + (started ? 1 : 0) + steps.size() + (answer == null ? 0 : 1)
                + (row.status().terminal() ? 1 : 0);
        var task = new Task(row.id(), row.conversationId(), row.status(),
                new AgentAnswer.ModelState(row.modelMode(), row.modelName()), row.question(), steps, answer,
                row.errorCode(), sequence);
        return new Snapshot(task, started, row.inventoryScope());
    }

    /** 限定历史分页起点，避免客户端提交过大的数据库偏移量。 */
    private int checkedOffset(int offset) {
        if (offset < 0 || offset > 100_000) throw new InvalidRequestException("历史分页位置无效。");
        return offset;
    }

    /** 按 Unicode 字符检查用户输入，持久化已去除首尾空白的值。 */
    private String requireText(String input, int limit, String error) {
        String value = input == null ? "" : input.strip();
        if (value.isBlank() || value.codePointCount(0, value.length()) > limit) throw new InvalidRequestException(error);
        return value;
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到当前范围的会话或任务。");
    }

    /** 没有已核验或可单独切换的图表时，保持原回复及其历史布局。 */
    private ResponseStatusException unavailablePresentation() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "该答复没有可单独切换展示的历史图表。");
    }

    private ResponseStatusException busyConversation() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "该会话已有分析任务，请等待或停止生成。");
    }

    /** @param initial 初次确认的主体、范围与工具权限
     *  @param recheck 原 Session 的当前授权复核入口
     */
    public record Scope(IamSession initial, IamRequestAccess recheck) {
        Owner owner() {
            return new Owner(initial.userId(), initial.tenant().id(), initial.shop().id());
        }

        boolean hasInventory() {
            return initial.permissions().contains(BusinessQueries.INVENTORY_READ);
        }

        /** 核对原登录主体及选店，必要时额外复核本轮依赖的库存权限。 */
        IamSession check(boolean inventory) {
            var current = recheck.current();
            if (current.userId() != initial.userId()) throw new AccessDeniedException("Access denied");
            current.requireShop(IamSession.DASHBOARD_READ, initial.tenant().id(), initial.shop().id());
            if (inventory) current.requirePermission(BusinessQueries.INVENTORY_READ);
            return current;
        }
    }

    record Submission(Task task, boolean created) {}
    record Snapshot(Task task, boolean started, boolean inventoryScope) {}

    /** @param items 当前页仍获授权的问答
     *  @param nextOffset 向前扫描的下一位置，源记录已读完时为空
     */
    public record HistoryPage(List<Task> items, Integer nextOffset) {}

    /** @param permissions 结果中业务事实和引用的额外读取权限
     *  @param citations 交付内容依赖的知识切片
     */
    private record DeliverySources(Set<String> permissions, List<String> citations) {}
}
