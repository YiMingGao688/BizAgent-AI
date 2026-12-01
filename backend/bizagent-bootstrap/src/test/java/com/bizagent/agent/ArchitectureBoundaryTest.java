package com.bizagent.agent;

import com.bizagent.agent.service.AgentTasks;
import com.bizagent.business.api.command.ReplenishmentOperations;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.common.error.ApiError;
import com.bizagent.execution.api.ReplenishmentViews;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.knowledge.api.KnowledgeQueries;
import com.bizagent.knowledge.service.KnowledgeService;
import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.spi.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Maven Reactor 拦截循环依赖，JDK 字节码分析补充业务模块的包级限制。 */
class ArchitectureBoundaryTest {
    private static final String ROOT = "com.bizagent.";
    private static final Pattern DEPENDENCY = Pattern.compile("(?m)^\\s+(com\\.bizagent\\.[\\w.$]+)\\s+->\\s+([\\w.$]+)");
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "common", Set.of(),
            "iam", Set.of("common"),
            "business", Set.of("common", "iam"),
            "knowledge", Set.of("common", "iam"),
            "agent", Set.of("common", "iam", "business", "knowledge"),
            "execution", Set.of("common", "iam", "business", "knowledge"));

    @Test
    void businessModulesUseOnlyAllowedPublicPackages() throws Exception {
        var violations = violations(List.of(classesOf(ApiError.class), classesOf(IamAuthority.class),
                classesOf(BusinessQueries.class), classesOf(KnowledgeQueries.class), classesOf(AgentTasks.class),
                classesOf(ReplenishmentViews.class)));
        assertTrue(violations.isEmpty(), () -> String.join(System.lineSeparator(), violations));
    }

    @Test
    void gateRejectsAnAgentBinaryThatReferencesCommandAndInternalPackages() throws Exception {
        var fixture = classesOf(InvalidAgent.class).resolve(InvalidAgent.class.getName().replace('.', '/') + ".class");
        var violations = violations(List.of(fixture));
        assertEquals(Set.of(InvalidAgent.class.getName() + " -> " + ReplenishmentOperations.class.getName(),
                InvalidAgent.class.getName() + " -> " + KnowledgeService.class.getName()), Set.copyOf(violations));
    }

    private Path classesOf(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    /** 缺失外部依赖不影响记录二进制引用，解析失败本身让构建失败。 */
    private List<String> violations(List<Path> inputs) {
        var jdeps = ToolProvider.findFirst("jdeps").orElseThrow();
        var options = new ArrayList<>(List.of("--ignore-missing-deps", "-verbose:class", "-filter:none"));
        inputs.stream().map(Path::toString).forEach(options::add);
        var stdout = new StringWriter();
        var stderr = new StringWriter();
        int result = jdeps.run(new PrintWriter(stdout), new PrintWriter(stderr), options.toArray(String[]::new));
        assertEquals(0, result, stderr.toString() + stdout);
        return DEPENDENCY.matcher(stdout.toString()).results()
                .filter(match -> !allows(match.group(1), match.group(2)))
                .map(match -> match.group(1) + " -> " + match.group(2))
                .distinct().sorted().toList();
    }

    private boolean allows(String source, String target) {
        String owner = module(source);
        if (target.startsWith("io.agentscope.")) return "agent".equals(owner);
        if (!target.startsWith(ROOT)) return true;
        String dependency = module(target);
        if (owner.equals(dependency)) return true;
        if (!ALLOWED.getOrDefault(owner, Set.of()).contains(dependency)) return false;
        if ("common".equals(dependency)) return true;
        if ("agent".equals(owner) && "business".equals(dependency)) return target.startsWith(ROOT + "business.api.query.");
        return target.startsWith(ROOT + dependency + ".api.");
    }

    private String module(String name) {
        return name.substring(ROOT.length(), name.indexOf('.', ROOT.length()));
    }

    /** 反例只进入测试产物，由上方测试验证扫描器确实拦截这两类引用。 */
    private static final class InvalidAgent {
        ReplenishmentOperations command;
        KnowledgeService internal;
    }
}
