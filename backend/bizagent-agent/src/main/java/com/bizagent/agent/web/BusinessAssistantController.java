package com.bizagent.agent.web;

import com.bizagent.agent.dto.AgentAnswer;
import com.bizagent.agent.harness.AssistantFailure;
import com.bizagent.agent.harness.BusinessAssistant;
import com.bizagent.common.error.ApiError;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.iam.api.IamSession;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** 同源 Session 下的单轮经营问答，使用已配置的 CSRF 保护。 */
@RestController
@RequestMapping("/api/agent")
@Profile("local & !demo & !prod & !production")
class BusinessAssistantController {
    private static final String METER_SESSION = BusinessAssistantController.class.getName() + ".meter-session";
    private final BusinessAssistant assistant;

    BusinessAssistantController(BusinessAssistant assistant) {
        this.assistant = assistant;
    }

    /** 返回当前有权查看的模型模式。此请求不触发模型调用。 */
    @GetMapping("/status")
    AgentAnswer.ModelState status(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                  @RequestParam long tenantId, @RequestParam long shopId) {
        return assistant.status(access, tenantId, shopId);
    }

    /** 已授权经营用户可查看当前 MANUAL 策略允许选择的模型。 */
    @GetMapping("/model-options")
    ResponseEntity<?> modelOptions(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                   @RequestParam long tenantId, @RequestParam long shopId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(assistant.options(access, tenantId, shopId));
    }

    /** 身份取自 IAM，客户端范围仅用于防止跨标签页错配。 */
    @PostMapping("/ask")
    ResponseEntity<AgentAnswer> ask(@RequestAttribute(IamSession.REQUEST_ATTRIBUTE) IamSession access,
                                    @RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess recheck,
                                    HttpSession session, @RequestBody Question input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(assistant.ask(access, recheck, input.tenantId(), input.shopId(), sessionReference(session), input.question()));
    }

    /** 独立生成台账所需的会话编号，避免将 Session Cookie 或凭据写进用量记录。 */
    private UUID sessionReference(HttpSession session) {
        synchronized (session) {
            if (session.getAttribute(METER_SESSION) instanceof UUID id) return id;
            var id = UUID.randomUUID();
            session.setAttribute(METER_SESSION, id);
            return id;
        }
    }

    @ExceptionHandler(AssistantFailure.class)
    ResponseEntity<ApiError> failure(AssistantFailure failure) {
        var reason = failure.reason();
        return ResponseEntity.status(reason.status()).cacheControl(CacheControl.noStore())
                .body(new ApiError(reason.name(), reason.message()));
    }

    /** @param tenantId 页面预期的当前租户编号
     *  @param shopId 页面预期的当前店铺编号
     *  @param question 用户本轮输入的业务问题
     */
    record Question(Long tenantId, Long shopId, String question) {}
}
