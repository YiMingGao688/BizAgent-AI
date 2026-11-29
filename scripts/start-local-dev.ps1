#requires -Version 7.4
param(
    [ValidateSet('real', 'controlled')][string]$Mode = 'real',
    [ValidateSet('deepseek','qwen')][string]$ChatProvider = 'deepseek',
    [ValidateSet('', 'test', 'off', 'qwen')][string]$EmbeddingMode = '',
    [ValidateRange(0, 100000)][int]$DeepSeekBudget = 0,
    [ValidateRange(0, 100000)][int]$QwenBudget = 0,
    [ValidateSet('', 'cn-beijing', 'ap-southeast-1')][string]$QwenRegion = '',
    [ValidateRange(0, 100000)][int]$EmbeddingBudget = 0,
    [ValidateRange(0, 100000)][int]$RewriteBudget = 0,
    [ValidateRange(0, 100000)][int]$RerankBudget = 0,
    [ValidateSet('DENSE','KEYWORD','HYBRID','HYBRID_RERANK','REWRITE_HYBRID_RERANK')][string]$SearchStrategy = 'DENSE',
    [ValidateRange(1024, 65535)][int]$BackendPort = 8083,
    [ValidateRange(1024, 65535)][int]$FrontendPort = 5173,
    [ValidateSet('database','rocketmq')][string]$KnowledgeQueue = 'database',
    [switch]$Preview,
    [switch]$ParallelPreview,
    [switch]$Offline,
    [switch]$LocalContextRewrite,
    [switch]$RoutingFixtures,
    [switch]$PauseKnowledgeConsumer
)
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$frontend = Join-Path $project 'frontend'
$artifact = Join-Path $project 'backend/bizagent-bootstrap/target/bizagent-bootstrap-0.1.0-SNAPSHOT.jar'
if (!(Test-Path -LiteralPath $artifact) -or !(Test-Path -LiteralPath (Join-Path $frontend 'node_modules/vite/bin/vite.js'))) {
    throw '缺少本项目已打包的后端或前端依赖。'
}
if ($Preview -and !(Test-Path -LiteralPath (Join-Path $frontend 'dist/index.html'))) {
    throw '预览需要当前前端生产构建。'
}
if ($ParallelPreview -and !$Preview) { throw '并行预览只用于已构建的前端。' }
if ($BackendPort -eq $FrontendPort -or (Get-NetTCPConnection -State Listen -LocalPort $BackendPort,$FrontendPort -ErrorAction SilentlyContinue)) {
    throw '指定端口已被占用或重复。请核对现有进程及构建，或选择空闲端口。'
}

$vectorMode = if ($Offline) { 'off' } elseif ($EmbeddingMode) { $EmbeddingMode } elseif ($Mode -eq 'real') { 'qwen' } else { 'test' }
if ($Offline -and $EmbeddingMode -and $EmbeddingMode -ne 'off') { throw '离线选项只支持停用 Embedding。' }
$assistantMode = 'controlled'
$rewriteMode = 'off'
$rerankMode = 'off'
if ($LocalContextRewrite) {
    if ($Mode -ne 'controlled') { throw '本地上下文重写仅允许在可控模式使用。' }
    $rewriteMode = 'context'
}
if ($Mode -eq 'controlled' -and ($DeepSeekBudget -or $QwenBudget -or $RewriteBudget -or $RerankBudget)) {
    throw '可控对话模式不接收付费对话、重写或重排额度。'
}
if ($Mode -eq 'real') {
    if ($RoutingFixtures) { throw '模型路由测试目录仅在可控模式启用。' }
    if ($ChatProvider -eq 'deepseek' -and $DeepSeekBudget -lt 1 -or $ChatProvider -eq 'qwen' -and $QwenBudget -lt 1) {
        throw '真实对话需要所选供应商本次明确授权的额度。'
    }
    if (($DeepSeekBudget -gt 0 -or $RewriteBudget -gt 0) -and [string]::IsNullOrWhiteSpace($env:DEEPSEEK_API_KEY)) {
        throw 'DeepSeek 调用需要本机进程凭据。'
    }
    $assistantMode = if ($ChatProvider -eq 'qwen') { 'dashscope' } else { 'deepseek' }
    if ($RewriteBudget -gt 0) { $rewriteMode = 'deepseek' }
    if ($RerankBudget -gt 0) {
        if ($env:BIZAGENT_KNOWLEDGE_EMBEDDING_REGION -notin @('cn-beijing', 'ap-southeast-1')) {
            throw '当前工作空间地域未配置为受支持的重排模型地域。'
        }
        $rerankMode = 'qwen'
    }
}
if ($QwenBudget -gt 0 -and (!$QwenRegion -or [string]::IsNullOrWhiteSpace($env:DASHSCOPE_API_KEY))) {
    throw 'Qwen 对话模式要求明确地域、单独授权额度及百炼进程凭据。'
}
if ($vectorMode -eq 'qwen' -or $RerankBudget -gt 0) {
    if ([string]::IsNullOrWhiteSpace($env:DASHSCOPE_API_KEY) -or
        $env:BIZAGENT_KNOWLEDGE_EMBEDDING_WORKSPACE -notmatch '^[a-z0-9][a-z0-9-]{2,63}$' -or
        $env:BIZAGENT_KNOWLEDGE_EMBEDDING_REGION -notin @('cn-beijing', 'cn-hongkong', 'ap-southeast-1')) {
        throw '百炼知识调用需要明确地域、工作空间和进程凭据。'
    }
}
if (($vectorMode -eq 'qwen') -ne ($EmbeddingBudget -gt 0)) {
    throw '真实 Embedding 模式与本次单独授权的请求上限必须同时配置。'
}

$archive = [IO.Compression.ZipFile]::OpenRead($artifact)
try {
    $manifest = $archive.GetEntry('META-INF/build-info.properties') ?? $archive.GetEntry('BOOT-INF/classes/META-INF/build-info.properties')
    if ($null -eq $manifest) { throw '后端构件没有版本握手信息，请重新打包本项目。' }
    $reader = [IO.StreamReader]::new($manifest.Open())
    try { $buildInfo = $reader.ReadToEnd() } finally { $reader.Dispose() }
} finally { $archive.Dispose() }
$buildVersion = [regex]::Match($buildInfo, '(?m)^build\.version=(.+)$').Groups[1].Value.Trim()
$buildTime = [regex]::Match($buildInfo, '(?m)^build\.time=(.+)$').Groups[1].Value.Trim().Replace('\:', ':')
if (!$buildVersion -or !$buildTime) { throw '后端构建身份不完整。' }

$logs = Join-Path $project "backend/target/local-dev/$BackendPort"
$null = New-Item -ItemType Directory -Force -Path $logs
$runningArtifact = Join-Path $logs 'bizagent-local.jar'
# Windows 下运行副本，Maven 可继续覆盖原构件，不影响这次启动所核对的版本。
Copy-Item -LiteralPath $artifact -Destination $runningArtifact -Force
$bootOrigin = "http://127.0.0.1:$BackendPort"
$browserOrigin = "http://127.0.0.1:$FrontendPort"
$bootArguments = @('-Xms128m', '-Xmx512m', '-jar', ('"' + $runningArtifact + '"'),
    '--spring.profiles.active=local', '--spring.config.additional-location=optional:file:./local-data/',
    "--server.port=$BackendPort", "--bizagent.ai.mode=$assistantMode",
    "--bizagent.ai.model-id=$(if ($assistantMode -eq 'dashscope') { 'qwen-plus' } else { 'deepseek-flash' })",
    "--bizagent.ai.models.deepseek.request-limit=$DeepSeekBudget", "--bizagent.ai.models.qwen.request-limit=$QwenBudget",
    "--bizagent.ai.fixtures.large=$($RoutingFixtures.IsPresent.ToString().ToLowerInvariant())",
    "--bizagent.knowledge.ingest.transport=$KnowledgeQueue",
    "--bizagent.knowledge.ingest.consume=$((!$PauseKnowledgeConsumer.IsPresent).ToString().ToLowerInvariant())",
    "--bizagent.knowledge.embedding.mode=$vectorMode",
    "--bizagent.knowledge.embedding.request-limit=$EmbeddingBudget",
    "--bizagent.knowledge.search.strategy=$SearchStrategy", "--bizagent.knowledge.rewrite.mode=$rewriteMode",
    "--bizagent.knowledge.rewrite.request-limit=$RewriteBudget", "--bizagent.knowledge.rerank.mode=$rerankMode",
    "--bizagent.knowledge.rerank.request-limit=$RerankBudget")
if ($QwenRegion) { $bootArguments += "--bizagent.ai.region=$QwenRegion" }
$javaEnvironment = @{}
# 显式进程变量优先于被加载的本地 YAML，便于数据库隔离验证。
if ($env:BIZAGENT_DB_URL) { $javaEnvironment.SPRING_DATASOURCE_URL = $env:BIZAGENT_DB_URL }
if ($env:BIZAGENT_DB_USER) { $javaEnvironment.SPRING_DATASOURCE_USERNAME = $env:BIZAGENT_DB_USER }
if ($env:BIZAGENT_DB_PASSWORD) { $javaEnvironment.SPRING_DATASOURCE_PASSWORD = $env:BIZAGENT_DB_PASSWORD }
if ($env:BIZAGENT_SEED_PASSWORD) { $javaEnvironment.BIZAGENT_IAM_SEED_PASSWORD = $env:BIZAGENT_SEED_PASSWORD }
if (!$Offline) {
    if (!$env:BIZAGENT_KNOWLEDGE_MINIO_URL) { $javaEnvironment.BIZAGENT_KNOWLEDGE_MINIO_URL = 'http://127.0.0.1:19000' }
    if (!$env:BIZAGENT_KNOWLEDGE_MILVUS_URL) { $javaEnvironment.BIZAGENT_KNOWLEDGE_MILVUS_URL = 'http://127.0.0.1:29530' }
    $credentialPath = Join-Path $project 'local-data/knowledge/private.json'
    if (!$env:BIZAGENT_MINIO_USER -and !$env:BIZAGENT_MINIO_PASSWORD -and (Test-Path -LiteralPath $credentialPath)) {
        $objects = Get-Content -Raw -LiteralPath $credentialPath | ConvertFrom-Json
        $javaEnvironment.BIZAGENT_MINIO_USER = $objects.username
        $javaEnvironment.BIZAGENT_MINIO_PASSWORD = $objects.password
    }
}

function Read-Runtime([string]$origin, [Diagnostics.Process]$child) {
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds(40)
    do {
        if ($child.HasExited) { throw '启动进程提前退出，请检查 backend/target/local-dev 的日志。' }
        try { return Invoke-RestMethod -Uri "$origin/api/runtime" -TimeoutSec 2 } catch { Start-Sleep -Milliseconds 400 }
    } while ([DateTimeOffset]::UtcNow -lt $deadline)
    throw "运行身份接口未就绪 $origin"
}

function Assert-Runtime($runtime) {
    $expectedModel = switch ($assistantMode) { 'dashscope' { 'DASHSCOPE' } 'deepseek' { 'DEEPSEEK' } default { 'CONTROLLED' } }
    $expectedEmbedding = switch ($vectorMode) { 'qwen' { 'text-embedding-v4' } 'test' { 'TEST_128' } default { 'OFF' } }
    if ($runtime.application -ne 'bizagent-ai' -or $runtime.protocol -ne 1 -or
        $runtime.profile -ne 'local' -or $runtime.port -ne $BackendPort -or
        $runtime.version -ne $buildVersion -or !$runtime.buildTime -or
        [DateTimeOffset]$runtime.buildTime -ne [DateTimeOffset]$buildTime -or
        $runtime.model.mode -ne $expectedModel -or $runtime.embedding -ne $expectedEmbedding -or
        $runtime.knowledgeQueue -ne $KnowledgeQueue -or $runtime.knowledgeConsumer -ne (-not $PauseKnowledgeConsumer.IsPresent)) {
        throw '运行身份与本次构件、端口或模型配置不符。'
    }
}

$backend = $null
$web = $null
try {
    $bootProcess = @{
        FilePath = (Get-Command java.exe).Source; ArgumentList = $bootArguments
        Environment = $javaEnvironment; WorkingDirectory = $project; WindowStyle = 'Hidden'; PassThru = $true
        RedirectStandardOutput = (Join-Path $logs 'backend.log'); RedirectStandardError = (Join-Path $logs 'backend-errors.log')
    }
    $backend = Start-Process @bootProcess
    $direct = Read-Runtime $bootOrigin $backend
    Assert-Runtime $direct

    $viteArguments = @('node_modules/vite/bin/vite.js')
    if ($Preview) { $viteArguments += 'preview' }
    if ($ParallelPreview) { $viteArguments += '--bypass-lock' }
    $viteArguments += @('--host', '127.0.0.1', '--port', "$FrontendPort", '--strictPort')
    $webProcess = @{
        FilePath = (Get-Command node.exe).Source; ArgumentList = $viteArguments
        Environment = @{ BIZAGENT_API_PROXY_TARGET = $bootOrigin; BIZAGENT_API_BUILD_TIME = $buildTime }; WorkingDirectory = $frontend
        WindowStyle = 'Hidden'; PassThru = $true
        RedirectStandardOutput = (Join-Path $logs 'frontend.log'); RedirectStandardError = (Join-Path $logs 'frontend-errors.log')
    }
    $web = Start-Process @webProcess
    Assert-Runtime (Read-Runtime $browserOrigin $web)
    [pscustomobject]@{ URL = "$browserOrigin/ai"; BackEnd = $bootOrigin; BackendPID = $backend.Id;
        FrontendPID = $web.Id; Version = $direct.version; BuildTime = $direct.buildTime;
        Model = $direct.model.name; Embedding = $direct.embedding;
        DeepSeekBudget = $DeepSeekBudget; QwenBudget = $QwenBudget; EmbeddingBudget = $EmbeddingBudget; RewriteBudget = $RewriteBudget;
        RerankBudget = $RerankBudget; SearchStrategy = $SearchStrategy; KnowledgeQueue = $direct.knowledgeQueue;
        KnowledgeConsumer = $direct.knowledgeConsumer }
} catch {
    foreach ($process in @($web, $backend)) {
        if ($process -and !$process.HasExited) { Stop-Process -Id $process.Id }
    }
    throw
}
