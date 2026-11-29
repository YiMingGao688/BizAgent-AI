#requires -Version 7.4
$ErrorActionPreference = 'Stop'
$definition = Join-Path $PSScriptRoot '../deploy/knowledge-mq/compose.yaml'
$compose = @('compose', '-f', (Resolve-Path -LiteralPath $definition).Path)

# 镜像默认用户是 UID 3000，初始化只触及本 Compose 专属卷的根目录。
& docker @compose run --rm --no-deps -T --user 0 --entrypoint /bin/sh broker -c 'chown 3000:3000 /home/rocketmq/store'
if ($LASTEXITCODE -ne 0) { throw 'BizAgent Broker 数据卷初始化失败。' }
& docker @compose up -d
if ($LASTEXITCODE -ne 0) { throw 'BizAgent RocketMQ 启动失败。' }

function Invoke-KnowledgeMqAdmin([string[]]$Command) {
    $arguments = @('exec', '-T', '-e', 'JAVA_OPT_EXT=-Xms64m -Xmx128m -XX:ActiveProcessorCount=2',
        'broker', 'sh', 'mqadmin') + $Command + @('-n', 'namesrv:9876')
    & docker @compose @arguments
}

$deadline = [DateTimeOffset]::UtcNow.AddSeconds(55)
do {
    $cluster = Invoke-KnowledgeMqAdmin @('clusterList') 2>$null | Out-String
    if ($LASTEXITCODE -eq 0 -and $cluster -match 'BizAgentKnowledgeCluster\s+bizagent-knowledge-broker.+127\.0\.0\.1:10911') { break }
    Start-Sleep -Milliseconds 900
} while ([DateTimeOffset]::UtcNow -lt $deadline)
if ($cluster -notmatch 'BizAgentKnowledgeCluster\s+bizagent-knowledge-broker.+127\.0\.0\.1:10911') {
    throw 'BizAgent Broker 尚未注册。请检查当前 Compose 的日志。'
}

foreach ($topic in @('BizAgentKnowledgeIngest', 'BizAgentKnowledgeIngestDead')) {
    Invoke-KnowledgeMqAdmin @('updateTopic', '-c', 'BizAgentKnowledgeCluster', '-t', $topic, '-r', '1', '-w', '1')
    if ($LASTEXITCODE -ne 0) { throw "创建 BizAgent topic 失败 $topic" }
}
Invoke-KnowledgeMqAdmin @('updateSubGroup', '-c', 'BizAgentKnowledgeCluster', '-g', 'BizAgentKnowledgeWorker', '-r', '3')
if ($LASTEXITCODE -ne 0) { throw 'BizAgent Consumer Group 初始化失败。' }
Write-Output 'BizAgent RocketMQ Proxy 127.0.0.1:28081'
