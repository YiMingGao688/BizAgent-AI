# POC-01 · Java 基础工程与业务底座

隔离的单模块验证工程。SQL 只有账号状态及模拟台账两张表。Spring MVC 使用回环 HTTP，测试覆盖真实 Session/CSRF、授权读写、MyBatis-Plus 和 XML、Flyway 以及 MySQL 回滚。验证结果见 [POC-01 报告](../../docs/poc/POC-01-REPORT.md)。

## 在 Windows 上复现

准备 PowerShell 7.2+、Java 21、Maven 3.9.x 和官方 MySQL 8.4.13 Windows ZIP。以下命令在本目录运行。若已有校验过的便携目录，可直接运行最后一条并传入 MySqlHome 参数。

```powershell
$tools = New-Item -ItemType Directory -Force -Path '.\target\poc-tools'
$archive = Join-Path $tools.FullName 'mysql-8.4.13-winx64.zip'
$source = 'https://cdn.mysql.com/Downloads/MySQL-8.4/mysql-8.4.13-winx64.zip'
curl.exe -fSL -o $archive $source
if ($LASTEXITCODE -ne 0) { throw 'MySQL 下载失败' }
$checksum = curl.exe -fsSL ($source + '.md5')
if ($LASTEXITCODE -ne 0 -or $checksum -notmatch '\b([a-fA-F0-9]{32})\b') { throw '官方校验和不可用' }
if ((Get-FileHash -LiteralPath $archive -Algorithm MD5).Hash -ine $Matches[1]) { throw '校验和不匹配' }
Expand-Archive -LiteralPath $archive -DestinationPath $tools.FullName
pwsh -NoProfile -File '.\scripts\invoke-poc01.ps1'
```

脚本使用 **127.0.0.1:13306** 和 **127.0.0.1:18080**，占用时可用 DbPort 与 HttpPort 参数指定空闲端口。每次运行生成独立数据目录、测试库和临时凭据，先以无 TCP 的共享内存通道完成初始化。Maven 使用项目内的临时缓存及设置。数据库和 Java 进程在结束后停止，本次数据库数据清理。

evidence 目录保留有效 POM、依赖树、实际测试及启动证据。target 包含编译产物、可替换的工具缓存和工作日志，供本机复现。启动与内存数据来自单次独立 JVM，性能验收在相应里程碑另测。
