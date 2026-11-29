package com.bizagent.bootstrap.web;

import com.bizagent.agent.config.AssistantModels;
import com.bizagent.agent.dto.AgentAnswer.ModelState;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/** 本地前端上线前核对后端协议、构建版本和实际监听端口。 */
@RestController
@Profile("(local & !demo & !prod & !production) | (demo & !local & !prod & !production)")
final class LocalRuntimeController {
    private final BuildProperties build;
    private final Environment environment;
    private final AssistantModels assistant;

    LocalRuntimeController(ObjectProvider<BuildProperties> build, Environment environment,
                           ObjectProvider<AssistantModels> assistant) {
        this.build = build.getIfAvailable();
        this.environment = environment;
        this.assistant = assistant.getIfAvailable();
    }

    /** 返回无凭据的运行身份。读取状态不触发任何模型或向量调用。 */
    @GetMapping("/api/runtime")
    ResponseEntity<RuntimeView> runtime(HttpServletRequest request) {
        boolean demo = assistant == null;
        String requested = environment.getProperty("bizagent.ai.mode", "deepseek");
        if (!"deepseek".equals(requested) && !"controlled".equals(requested) && !"dashscope".equals(requested)) {
            requested = "unavailable";
        }
        String embedding = switch (environment.getProperty("bizagent.knowledge.embedding.mode", "off")) {
            case "qwen" -> "text-embedding-v4";
            case "test" -> "TEST_128";
            default -> "OFF";
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new RuntimeView("bizagent-ai", 1,
                build == null ? "开发构建" : build.getVersion(), build == null ? null : build.getTime(),
                environment.getProperty("bizagent.deployment-release", ""),
                request.getLocalPort(), demo ? "demo" : "local", demo ? "off" : requested,
                demo ? new ModelState("UNAVAILABLE", null) : assistant.state(), demo ? "OFF" : embedding,
                demo ? "off" : environment.getProperty("bizagent.knowledge.ingest.transport", "database"),
                !demo && environment.getProperty("bizagent.knowledge.ingest.consume", Boolean.class, true),
                !demo && !environment.getProperty("bizagent.mcp.supplier.endpoint", "").isBlank(),
                !demo && !environment.getProperty("bizagent.trace.otlp-endpoint", "").isBlank()));
    }

    /**
     * @param application 本地协议所属应用
     * @param protocol 前后端握手协议版本
     * @param version Maven 构件版本
     * @param buildTime 实际运行构件的生成时间
     * @param release 镜像内置的发布标识，供 Nginx 同源入口核对
     * @param port 接收请求的后端本机端口
     * @param profile 当前安全运行模式
     * @param modelMode 请求配置的模型模式
     * @param model 实际可用的模型和状态
     * @param embedding 配置中的向量策略
     * @param knowledgeQueue 当前知识任务传输方式
     * @param knowledgeConsumer 是否启用入库消费
     * @param supplierMcpConfigured 是否配置本机供应商工具，不表示该次连接健康
     * @param traceExportConfigured 是否配置外部导出，不表示后端健康
     */
    record RuntimeView(String application, int protocol, String version, Instant buildTime, String release, int port,
                       String profile, String modelMode, ModelState model, String embedding, String knowledgeQueue, boolean knowledgeConsumer,
                       boolean supplierMcpConfigured, boolean traceExportConfigured) {}
}
