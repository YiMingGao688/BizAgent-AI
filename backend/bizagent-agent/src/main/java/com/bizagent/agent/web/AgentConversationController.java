package com.bizagent.agent.web;

import com.bizagent.agent.dto.AgentUi;
import com.bizagent.agent.dto.AgentUi.PresentationFormat;
import com.bizagent.agent.dto.ConversationViews.Conversation;
import com.bizagent.agent.dto.ConversationViews.Task;
import com.bizagent.agent.service.AgentConversationStore;
import com.bizagent.agent.service.AgentTaskStream;
import com.bizagent.agent.service.AgentTasks;
import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamRequestAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static com.bizagent.agent.service.AgentConversationStore.bind;

/** 同源经营聊天工作区。创建任务是模型运行的唯一持久化入口。 */
@RestController
@RequestMapping("/api/agent")
@Profile("local & !demo & !prod & !production")
class AgentConversationController {
    private final AgentConversationStore conversations;
    private final AgentTasks tasks;
    private final AgentTaskStream stream;

    AgentConversationController(AgentConversationStore conversations, AgentTasks tasks, AgentTaskStream stream) {
        this.conversations = conversations;
        this.tasks = tasks;
        this.stream = stream;
    }

    @GetMapping("/conversations")
    ResponseEntity<List<Conversation>> list(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                           @RequestParam long tenantId, @RequestParam long shopId,
                                           @RequestParam(defaultValue = "0") int offset) {
        return uncached(conversations.list(bind(access, tenantId, shopId), offset));
    }

    @PostMapping("/conversations")
    ResponseEntity<Conversation> create(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                        @RequestBody Selection input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(conversations.create(bind(access, input.tenantId(), input.shopId())));
    }

    @PatchMapping("/conversations/{id}")
    ResponseEntity<Conversation> rename(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                        @PathVariable UUID id, @RequestBody Rename input) {
        return uncached(conversations.rename(bind(access, input.tenantId(), input.shopId()), id.toString(), input.title()));
    }

    @DeleteMapping("/conversations/{id}")
    ResponseEntity<Void> delete(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @PathVariable UUID id, @RequestParam long tenantId, @RequestParam long shopId) {
        conversations.delete(bind(access, tenantId, shopId), id.toString());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    /** 保留问答数组契约，通过响应头返回基于源记录的下一页位置。 */
    @GetMapping("/conversations/{id}/messages")
    ResponseEntity<List<Task>> messages(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                        @PathVariable UUID id, @RequestParam long tenantId, @RequestParam long shopId,
                                        @RequestParam(defaultValue = "0") int offset) {
        var page = conversations.history(bind(access, tenantId, shopId), id.toString(), offset);
        var reply = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (page.nextOffset() != null) reply.header("X-BizAgent-Next-Offset", page.nextOffset().toString());
        return reply.body(page.items());
    }

    @PostMapping("/conversations/{id}/tasks")
    ResponseEntity<Task> submit(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @PathVariable UUID id, @RequestBody Submit input) {
        if (input.clientRequestId() == null) throw new InvalidRequestException("请提供有效的提交标识。");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                .body(tasks.submit(bind(access, input.tenantId(), input.shopId()), id.toString(),
                        input.clientRequestId().toString(), input.question(), input.modelKey()));
    }

    @GetMapping("/tasks/{id}")
    ResponseEntity<Task> task(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                              @PathVariable UUID id, @RequestParam long tenantId, @RequestParam long shopId) {
        return uncached(tasks.get(bind(access, tenantId, shopId), id.toString()));
    }

    /** 显式展示操作仅接受原任务、格式和页面范围。任何查询条件或证据参数均拒绝。 */
    @GetMapping("/conversations/{id}/tasks/{taskId}/presentation/{format}")
    ResponseEntity<AgentUi> presentation(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                         @PathVariable UUID id, @PathVariable UUID taskId, @PathVariable PresentationFormat format,
                                         @RequestParam long tenantId, @RequestParam long shopId,
                                         @RequestParam MultiValueMap<String, String> parameters) {
        if (parameters.size() != 2 || parameters.values().stream().anyMatch(values -> values.size() != 1)) {
            throw new InvalidRequestException("展示切换仅接受当前租户和店铺范围。");
        }
        return uncached(conversations.presentation(bind(access, tenantId, shopId), id.toString(), taskId.toString(), format));
    }

    /** 原任务订阅按应用序号重放，自动和手动恢复都不会重新提交。 */
    @GetMapping(path = "/tasks/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    void events(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                @PathVariable UUID id, @RequestParam long tenantId, @RequestParam long shopId,
                @RequestParam(defaultValue = "0") int after,
                @RequestHeader(name = "Last-Event-ID", required = false) String last,
                HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (after < 0 || last != null && !last.matches("[0-9]{1,2}")) {
            throw new InvalidRequestException("事件游标无效。");
        }
        int cursor = last == null ? after : Math.max(after, Integer.parseInt(last));
        stream.subscribe(bind(access, tenantId, shopId), id.toString(), cursor, request, response);
    }

    @PostMapping("/tasks/{id}/cancel")
    ResponseEntity<Task> cancel(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @PathVariable UUID id, @RequestBody Selection input) {
        return uncached(tasks.cancel(bind(access, input.tenantId(), input.shopId()), id.toString()));
    }

    private <T> ResponseEntity<T> uncached(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    /** @param tenantId 页面预期租户，仅用于匹配可信选择
     *  @param shopId 页面预期店铺，仅用于匹配可信选择
     */
    record Selection(long tenantId, long shopId) {}

    /** @param tenantId 页面预期租户
     *  @param shopId 页面预期店铺
     *  @param title 用户修改后的标题
     */
    record Rename(long tenantId, long shopId, String title) {}

    /** @param tenantId 页面预期租户
     *  @param shopId 页面预期店铺
     *  @param clientRequestId 页面为一次提交生成的 UUID
     *  @param question 本轮用户输入
     *  @param modelKey 手动模式下可选的目录键
     */
    record Submit(long tenantId, long shopId, UUID clientRequestId, String question, String modelKey) {}
}
