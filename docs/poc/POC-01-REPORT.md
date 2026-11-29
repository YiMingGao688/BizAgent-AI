# POC-01 验证报告 · Java 基础工程与业务底座

**执行日期** 2026-11-27 · **时区** Asia/Shanghai · **证据批次** fe1b3b2d5a5e

## 1. 验证目标与结论

在 Windows 上验证 Java 21、Spring Boot 4.1.3 和 MySQL 8.4 的最小组合，包括会话认证、数据范围、迁移与回滚。工程为单 Maven 模块，只有两张测试表和合成记录。**本次列出的 15 项检查全部 PASS，8 个 JUnit 集成测试通过，无失败、错误或跳过。** POC-01 结果提交外部评审。

| 状态 | 含义 |
| --- | --- |
| PASS | 实际执行并通过 |
| FAIL | 实际执行但失败 |
| BLOCKED | 环境或前置条件不足 |
| NOT_TESTED | 尚未执行 |

## 2. 本地环境与数据库隔离

| 项目 | 实际观测与处理 |
| --- | --- |
| Windows / PowerShell | Windows 11 家庭版 64 位，10.0.26200.9711。PowerShell 7.6.9 |
| Java 与 JAVA_HOME | Eclipse Temurin 21.0.12.1+1 LTS，javac 21.0.12.1。JAVA_HOME 指向 C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot，Maven 使用同一 JDK |
| Maven / Git | Maven 3.9.12，Git 2.54.0.windows.1。项目根目录无 Git 元数据 |
| Docker Desktop / CLI / Compose | Desktop 4.78.0.229452，CLI 29.5.3，Compose v5.1.4 |
| Docker Engine / WSL 2 | Engine 服务端 **BLOCKED**，本地命名管道不可用，Docker 服务为 Stopped。WSL 2.7.8.0，默认 WSL 版本 2，docker-desktop 发行版 Stopped。使用原生便携 MySQL 完成本 POC |
| 主机资源 | 开始时 15.69 GiB 可见物理内存，4.37 GiB 可用。C 盘 46.22 GiB、D 盘 224.49 GiB 可用。收尾时可用内存 4.17 GiB，C 盘 44.61 GiB、D 盘 224.39 GiB |
| 现有 MySQL | PATH 指向 D:\soft\mysql 的 8.0.35 二进制。现有 Windows MySQL 服务为 Stopped，起始无可确认的隔离测试实例 |
| 执行使用的 MySQL | 官方 8.4.13 Win64 ZIP，281,154,912 字节，MD5 与厂商值 7B94489D5524DEA9B27097068BEA25A8 一致，SHA-256 为 E9CD98B1D23F122987B1AFCA26AD942EFEC5891481103D48AE3CDE237FA3EA54。压缩包及已解压工具位于 POC 的 target 缓存。[MySQL 8.4.13 发布说明](https://dev.mysql.com/doc/relnotes/mysql/8.4/en/news-8-4-13.html) · [Windows ZIP 安装文档](https://dev.mysql.com/doc/refman/8.4/en/windows-install-archive.html) |
| 端口与退出 | 起止检查的 3306、3307、33060、13306、8080、18080 均无监听。执行中以独立数据目录、回环 13306 及专用测试库运行 MySQL，以随机端口运行 JUnit HTTP，独立 JAR 使用回环 18080。退出后 mysqld 数量为 0、测试数据目录残留为 0 |

临时实例先以禁用 TCP 的共享内存通道初始化，再使用随机凭据并在单一隔离库上授权测试账号。运行前核对了 MySQL 版本、端口、数据库名和数据目录。运行凭据仅在脚本进程及其子进程中传递，原生实例关闭后清理测试数据。[隔离核验记录](../../poc/poc-01-java-baseline/evidence/mysql-isolation.txt) · [MySQL 运行日志](../../poc/poc-01-java-baseline/evidence/mysql.log)

## 3. 实际解析坐标与生效版本

| 组件 | 实际版本及证据 |
| --- | --- |
| Spring Boot | org.springframework.boot:spring-boot-starter-parent:4.1.3。webmvc、security、flyway、test Starter 及打包插件均为 4.1.3 |
| Spring MVC / Spring Security | org.springframework:spring-webmvc:7.0.11。org.springframework.security:spring-security-web、spring-security-core 与 spring-security-config 均为 7.1.3 |
| MyBatis-Plus | com.baomidou:mybatis-plus-spring-boot4-starter:3.5.18，org.mybatis:mybatis:3.5.19，org.mybatis:mybatis-spring:4.1.0 |
| JDBC / 迁移 | org.flywaydb:flyway-core:12.4.0，org.flywaydb:flyway-mysql:12.4.0，com.mysql:mysql-connector-j:26.10.0，com.zaxxer:HikariCP:7.0.2 |
| Jackson | tools.jackson.core:jackson-databind 与 jackson-core 为 3.1.8，com.fasterxml.jackson.core:jackson-annotations 为 2.21。Jackson 2 BOM 2.21.8 仅列于管理版本，本次依赖树没有 Jackson 2 的 core 或 databind |
| Jakarta / 容器 | jakarta.annotation:jakarta.annotation-api:3.0.0，org.apache.tomcat.embed:tomcat-embed-core:11.0.27。实际 ServletContext 为 6.1，测试类路径另含 jakarta.xml.bind-api 4.0.5 和 jakarta.activation-api 2.1.4 |
| 自动化测试 | org.junit.jupiter:junit-jupiter:6.0.3。Maven 的 compiler 3.15.0 按 release 21 编译，应用类 major version 为 65 |

[Effective POM](../../poc/poc-01-java-baseline/evidence/effective-pom.xml) · [详细依赖树](../../poc/poc-01-java-baseline/evidence/dependency-tree.txt) · [依赖解析日志](../../poc/poc-01-java-baseline/evidence/maven-dependency.log)

## 4. 执行步骤与命令

1. 检查上述本机工具及端口。按项目 README 下载并校验官方 ZIP。使用脚本创建独立的 MySQL 数据目录并验证回环连接。
2. 执行 Java 21 编译预检、有效 POM 和详细依赖树输出，随后运行真实 HTTP 与数据库的 Maven 验证。
3. 对同一隔离库再启动打包 JAR，以 HTTP 200 确认就绪，记录启动计时和进程内存。最后停止本次进程并检查端口及数据目录。

在 POC 工程根目录可复现。Windows PowerShell 7 命令如下，依赖缓存和 Maven 设置由脚本在 target 目录中创建。

```powershell
pwsh -NoProfile -File '.\scripts\invoke-poc01.ps1'
```

脚本使用的 Maven 目标及打包进程参数如下。集成测试和独立进程均由脚本注入当次隔离库连接。

```powershell
mvn -B -ntp compile
mvn -B -ntp help:effective-pom dependency:tree -Dverbose '-Doutput=evidence/effective-pom.xml' '-DoutputFile=evidence/dependency-tree.txt'
mvn -B -ntp verify
java -Xms64m -Xmx384m -jar '.\target\poc-01-java-baseline-0.1.0-SNAPSHOT.jar' --server.port=18080
```

[复现说明](../../poc/poc-01-java-baseline/README.md) · [PowerShell 验证脚本](../../poc/poc-01-java-baseline/scripts/invoke-poc01.ps1)

## 5. 验证用例与结果

| 序号 | 检查 | 状态 | 实测证据 |
| --- | --- | --- | --- |
| 1 | Maven 依赖解析 | PASS | Maven 3.9.12 解析、测试、打包成功 |
| 2 | Java 21 编译 | PASS | javac release 21，应用类 major version 65 |
| 3 | Spring Boot 4.1.3 启动 | PASS | 集成测试启动真实 Tomcat，独立 JAR 启动且回环 HTTP 就绪 |
| 4 | Spring MVC REST JSON | PASS | 已登录返回 HTTP 200 和 application/json，核对店铺、SKU 数量和汇总 |
| 5 | Session 登录与登出 | PASS | 登录返回 204、旋转 JSESSIONID，登出返回 204，原 Cookie 重放返回 401 |
| 6 | 未认证访问 | PASS | 无 Session 访问受保护台账返回 401 |
| 7 | 写请求 CSRF | PASS | 缺失和错误 Token 均返回 403 且零写入，有效 Token 写入返回 201 |
| 8 | Flyway 最小迁移 | PASS | 首次应用 V1，一条迁移记录。重复迁移执行数为 0，重启复核无待迁移，改动 SQL 后的 checksum 负例被拒 |
| 9 | MyBatis-Plus 查询及写入 | PASS | BaseMapper 读写、XML 联查聚合均通过。用实际库检查写入归属和数量 |
| 10 | 租户及店铺条件 | PASS | 三组同号 SKU 的样例隔离。两租户分别返回 11、47，跨店读写返回 403，客户端租户参数及头不能改变范围 |
| 11 | 账号禁用后的旧会话 | PASS | 禁用提交后，原 Session 的 GET 与带有效 CSRF 的 POST 均返回 403，零额外写入 |
| 12 | MySQL 基础回滚 | PASS | 同事务内实测插入可见，抛异常后查为零，其他样例记录保留 |
| 13 | Effective POM / dependency tree | PASS | 两份输出实际生成，含 Maven 详细版本管理痕迹 |
| 14 | Jackson、Spring、Jakarta 生效版本 | PASS | 依赖树和进程内断言核对 Jackson databind 3.1.8、Spring 7.0.11、Security 7.1.3 和 Servlet 6.1 |
| 15 | 启动和进程内存 | PASS | 7.732 秒 Spring 启动，9.484 秒进程至 HTTP 就绪。就绪工作集 281.74 MiB，启动峰值工作集 311.31 MiB，就绪私有内存 351.52 MiB |

集成测试共 8 个，涵盖迁移重复性及运行版本、迁移校验和、匿名访问、HTTP JSON 与会话登出、CSRF 与写入、租户店铺、账号禁用和回滚。最后一轮测试耗时 9.341 秒。资源数据对应独立 JVM 的单次启动，JVM 启动参数为 -Xms64m -Xmx384m。[测试代码](../../poc/poc-01-java-baseline/src/test/java/com/bizagent/poc/baseline/JavaBaselineIntegrationTest.java) · [JUnit/Maven 运行日志](../../poc/poc-01-java-baseline/evidence/maven-verify.log) · [启动指标](../../poc/poc-01-java-baseline/evidence/startup-metrics.json)

## 6. 关键日志

```text
Compiling 9 source files with javac [debug parameters release 21] to target\classes
POC runtime versions: Java 21.0.12.1+1-LTS, Spring 7.0.11, Security 7.1.3, Jackson databind 3.1.8, Servlet 6.1
Successfully applied 1 migration to schema ...
Tests run: 8, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
Schema ... is up to date. No migration necessary.
Tomcat started on port 18080 (http) with context path '/'
Started JavaBaselineApplication in 7.732 seconds (process running for 8.665)
```

首行为编译预检的节录，其余来自最终执行批次。启动日志和测试日志分别保存。[独立 JAR 启动日志](../../poc/poc-01-java-baseline/evidence/startup.log) · [测试日志](../../poc/poc-01-java-baseline/evidence/maven-verify.log)

## 7. 依赖冲突、失败和阻塞

- 本次运行未出现导致构建、启动或测试失败的版本冲突。MyBatis-Plus Starter 传递声明 Boot 4.1.0 的 autoconfigure 和 starter-jdbc，由 Boot 4.1.3 父 POM 管理为 4.1.3。Flyway 路径声明的 Jackson databind 3.1.1 管理为 3.1.8。使用候选版本和 BOM 的原有管理策略完成测试。
- Maven 测试依赖中的 Mockito/Byte Buddy 在 Java 21 动态挂载测试代理时产生警告，测试正常完成。MySQL 有自签 CA 启动提示。测量仅涉及回环连接和临时实例，部署 TLS 留待相应环境验证。
- Docker Engine 服务端为 **BLOCKED**，无法验证容器路径。现有 8.0.35 也不符合 8.4.13 候选。官方便携包和独立测试数据目录解决了本次数据库前置问题。十五项检查无剩余 BLOCKED 或 FAIL。

## 8. 未验证项与下一阶段建议

**NOT_TESTED** 包括正式七模块架构测试、完整 RBAC 与业务验收集、AgentScope 2.0.5、Harness 工具权限、Jackson 2/3 共存和 SDK 序列化、SSE 与撤权、GenUI、S3 兼容存储及 MinIO、补货跨记录事务及重试幂等、P1 中间件和观测。时间窗口样例、负载 P95 和 Docker/WSL 服务端兼容性分别在对应里程碑验证。

待外部确认 POC-01 后，建议以本次实际依赖树为基线进入获准的 POC-02。先验证 Harness 实际工具白名单、Jackson 2/3 隔离和框架事件边界。发生解析或运行冲突时提交复现及备选方案。
