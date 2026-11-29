#requires -Version 7.4
param([ValidateRange(1024, 65535)][int]$Port = 18787)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$artifact = Join-Path $root 'backend/bizagent-bootstrap/target/bizagent-bootstrap-0.1.0-SNAPSHOT.jar'
if (!(Test-Path -LiteralPath $artifact)) { throw '请先打包 BizAgent 后端。' }
if ($env:BIZAGENT_MCP_SUPPLIER_TOKEN -cnotmatch '^[A-Za-z0-9_-]{32,128}$') {
    throw '需要通过当前进程注入独立的 BIZAGENT_MCP_SUPPLIER_TOKEN。'
}
if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) { throw 'MCP 端口已被占用。' }
$run = Join-Path $root "backend/target/supplier-mcp/$Port"
$null = New-Item -ItemType Directory -Force -Path $run
$runtimeCopy = Join-Path $run 'supplier-runtime.jar'
Copy-Item -LiteralPath $artifact -Destination $runtimeCopy -Force

# MCP 独立进程只接收 JVM 运行所需变量和专用令牌，清空业务应用继承的环境。
$info = [Diagnostics.ProcessStartInfo]::new((Get-Command java.exe).Source)
$info.UseShellExecute = $false
$info.CreateNoWindow = $true
$info.WorkingDirectory = $run
$info.Environment.Clear()
foreach ($name in @('SystemRoot','TEMP','TMP','USERPROFILE')) {
    $value = [Environment]::GetEnvironmentVariable($name)
    if ($value) { $info.Environment[$name] = $value }
}
$info.Environment['BIZAGENT_MCP_SUPPLIER_TOKEN'] = $env:BIZAGENT_MCP_SUPPLIER_TOKEN
foreach ($entry in @('-Xms32m','-Xmx160m','-XX:ActiveProcessorCount=2', '-Dloader.main=com.bizagent.bootstrap.mcp.SupplierMcpServer',
        '-cp', $runtimeCopy, 'org.springframework.boot.loader.launch.PropertiesLauncher', "$Port")) {
    $info.ArgumentList.Add($entry)
}
$child = [Diagnostics.Process]::Start($info)
$origin = "http://127.0.0.1:$Port"
try {
    $until = [DateTimeOffset]::UtcNow.AddSeconds(22)
    do {
        if ($child.HasExited) { throw 'MCP 独立进程提前退出。' }
        try {
            $health = Invoke-WebRequest -Uri "$origin/health" -TimeoutSec 2
            if ($health.StatusCode -eq 204) {
                [pscustomobject]@{ Endpoint = "$origin/mcp"; PID = $child.Id; Transport = 'streamable-http'; Source = 'SIMULATED_SUPPLIER_V1' }
                return
            }
        } catch [System.Net.Http.HttpRequestException] { }
        Start-Sleep -Milliseconds 250
    } while ([DateTimeOffset]::UtcNow -lt $until)
    throw 'MCP 独立进程未在验证窗口内就绪。'
} catch {
    if (!$child.HasExited) { Stop-Process -Id $child.Id }
    throw
}
