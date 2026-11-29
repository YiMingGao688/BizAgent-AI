#Requires -Version 7.2
[CmdletBinding()]
param(
    [string] $MySqlHome,
    [ValidateRange(1024, 65535)] [int] $DbPort = 33367
)
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $MySqlHome) {
    $MySqlHome = Join-Path $root 'poc\poc-01-java-baseline\target\poc-tools\mysql-8.4.13-winx64'
}
$MySqlHome = (Resolve-Path -LiteralPath $MySqlHome).Path
$mysqld = Join-Path $MySqlHome 'bin\mysqld.exe'
$mysql = Join-Path $MySqlHome 'bin\mysql.exe'
$version = & $mysqld --no-defaults --version
if ($LASTEXITCODE -ne 0 -or $version -notmatch '\b8\.4\.\d+\b') { throw '需要 MySQL 8.4 便携版。' }

$local = Join-Path $root 'local-data'
$instance = Join-Path $local 'mysql'
$dataDir = Join-Path $instance 'data'
$credentialsFile = Join-Path $instance 'instance-private.json'
$readyFile = Join-Path $instance 'initialized'
foreach ($dir in @($local, $instance, $dataDir)) {
    [void][IO.Directory]::CreateDirectory($dir)
    if ((Get-Item -LiteralPath $dir -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw '数据目录必须直接位于项目 local-data 下。'
    }
}
$initialized = Test-Path -LiteralPath $credentialsFile -PathType Leaf
if ($initialized) {
    $credentials = Get-Content -LiteralPath $credentialsFile -Raw | ConvertFrom-Json
    if ($credentials.port -ne $DbPort) { throw '请使用本实验实例原来的端口。' }
} else {
    if (Get-ChildItem -LiteralPath $dataDir -Force | Select-Object -First 1) { throw '数据目录已有未知内容。' }
    $credentials = @{
        port = $DbPort
        memory = 'BizAgent' + [Guid]::NewGuid().ToString('N')
        rootPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        appPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        testPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
        loginPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(12))
    }
    [IO.File]::WriteAllText($credentialsFile, ($credentials | ConvertTo-Json))
}

function Start-OwnedProcess {
    param([string] $Executable, [string[]] $Arguments, [switch] $Capture, [string] $Password)
    $info = [Diagnostics.ProcessStartInfo]::new($Executable)
    $info.WorkingDirectory = $instance
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    foreach ($argument in $Arguments) { $info.ArgumentList.Add($argument) }
    if ($Capture) {
        $info.RedirectStandardInput = $true
        $info.RedirectStandardOutput = $true
        $info.RedirectStandardError = $true
    }
    [void]$info.Environment.Remove('MYSQL_PWD')
    if ($Password) { $info.Environment['MYSQL_PWD'] = $Password }
    [Diagnostics.Process]::Start($info)
}

function Invoke-LocalSql {
    param([string[]] $Connection, [string] $Sql, [string] $Password)
    $quiet = @('--no-defaults','--batch','--raw','--skip-column-names','--connect-timeout=2')
    $child = Start-OwnedProcess -Executable $mysql -Arguments ($quiet + $Connection) -Capture -Password $Password
    try {
        $output = $child.StandardOutput.ReadToEndAsync()
        $errorOutput = $child.StandardError.ReadToEndAsync()
        $child.StandardInput.WriteLine($Sql)
        $child.StandardInput.Close()
        if (-not $child.WaitForExit(10000)) { $child.Kill(); throw '本地 MySQL 查询超时。' }
        $null = $errorOutput.GetAwaiter().GetResult()
        [pscustomobject]@{ ExitCode = $child.ExitCode; Output = $output.GetAwaiter().GetResult().Trim() }
    } finally { $child.Dispose() }
}

function Wait-ForSql {
    param([Diagnostics.Process] $Server, [string[]] $Connection, [string] $Sql, [string] $Password)
    $end = [DateTime]::UtcNow.AddSeconds(35)
    do {
        if ($Server.HasExited) { throw '实例提前退出，请检查 local-data/mysql/mysql.log。' }
        $result = Invoke-LocalSql -Connection $Connection -Sql $Sql -Password $Password
        if ($result.ExitCode -eq 0) { return $result.Output }
        Start-Sleep -Milliseconds 300
    } while ([DateTime]::UtcNow -lt $end)
    throw '本地实例尚未就绪。'
}

$baseOptions = @('--no-defaults',"--basedir=$MySqlHome","--datadir=$dataDir",
    ('--log-error=' + (Join-Path $instance 'mysql.log')), '--mysqlx=OFF',
    '--innodb-buffer-pool-size=64M','--innodb-redo-log-capacity=32M','--secure-file-priv=NULL')
$memoryOptions = @('--shared-memory',"--shared-memory-base-name=$($credentials.memory)")
$rootConnection = @('--protocol=MEMORY',"--shared-memory-base-name=$($credentials.memory)",'--user=root')
$tcp = @('--protocol=TCP','--host=127.0.0.1',"--port=$DbPort",'--user=bizagent_app','bizagent_local')
$identityQuery = 'SELECT VERSION(), @@port, DATABASE(), @@datadir;'
$usingPort = @(Get-NetTCPConnection -LocalPort $DbPort -State Listen -ErrorAction SilentlyContinue)
if ($usingPort.Count -gt 0) {
    if (-not $initialized -or $usingPort.Count -ne 1 -or $usingPort[0].LocalAddress -ne '127.0.0.1') {
        throw '端口已被其他实例占用。'
    }
    $result = Invoke-LocalSql -Connection $tcp -Sql $identityQuery -Password $credentials.appPassword
    if ($result.ExitCode -ne 0) { throw '占用端口的服务不接受项目账号。' }
    $identity = $result.Output
} else {
    if (-not (Test-Path -LiteralPath $readyFile -PathType Leaf)) {
        if (-not (Test-Path -LiteralPath (Join-Path $dataDir 'mysql.ibd'))) {
            $init = Start-OwnedProcess -Executable $mysqld -Arguments ($baseOptions + '--initialize-insecure')
            try {
                if (-not $init.WaitForExit(75000)) { $init.Kill(); throw 'MySQL 8.4 初始化超时。' }
                if ($init.ExitCode -ne 0) { throw 'MySQL 8.4 初始化失败，请检查项目实例日志。' }
            } finally { $init.Dispose() }
        }
        $bootstrap = Start-OwnedProcess -Executable $mysqld -Arguments ($baseOptions + $memoryOptions + '--skip-networking')
        try {
            if ((Wait-ForSql -Server $bootstrap -Connection $rootConnection -Sql 'SELECT @@skip_networking;') -ne '1') {
                throw '初始化阶段 TCP 必须关闭。'
            }
            $setup = @"
CREATE DATABASE IF NOT EXISTS bizagent_local CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS bizagent_iam_test CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'bizagent_app'@'127.0.0.1' IDENTIFIED BY '$($credentials.appPassword)';
GRANT ALL PRIVILEGES ON bizagent_local.* TO 'bizagent_app'@'127.0.0.1';
CREATE USER 'bizagent_test'@'127.0.0.1' IDENTIFIED BY '$($credentials.testPassword)';
GRANT ALL PRIVILEGES ON bizagent_iam_test.* TO 'bizagent_test'@'127.0.0.1';
ALTER USER 'root'@'localhost' IDENTIFIED BY '$($credentials.rootPassword)';
SHUTDOWN;
"@
            if ((Invoke-LocalSql -Connection $rootConnection -Sql $setup).ExitCode -ne 0 -or -not $bootstrap.WaitForExit(15000)) {
                throw 'BizAgent 独立数据库初始化失败。'
            }
            [IO.File]::WriteAllText($readyFile, 'BizAgent AI')
        } finally {
            if (-not $bootstrap.HasExited) { $bootstrap.Kill(); $null = $bootstrap.WaitForExit(10000) }
            $bootstrap.Dispose()
        }
    }
    $server = Start-OwnedProcess -Executable $mysqld -Arguments (
        $baseOptions + $memoryOptions + @('--bind-address=127.0.0.1',"--port=$DbPort",'--skip-name-resolve'))
    try {
        $identity = Wait-ForSql -Server $server -Connection $tcp -Sql $identityQuery -Password $credentials.appPassword
    } finally { $server.Dispose() }
}

$parts = $identity.Split([char]9)
if ($parts.Count -ne 4 -or $parts[0] -notmatch '^8\.4\.\d+$' -or $parts[1] -ne "$DbPort" -or
        $parts[2] -ne 'bizagent_local' -or $parts[3].TrimEnd('\','/') -ine $dataDir) {
    throw '连接返回的 MySQL 目录或库名与项目隔离实例不一致。'
}
$localYaml = @"
spring:
  datasource:
    url: 'jdbc:mysql://127.0.0.1:$DbPort/bizagent_local?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC'
    username: bizagent_app
    password: '$($credentials.appPassword)'
bizagent:
  iam:
    seed-password: '$($credentials.loginPassword)'
"@
[IO.File]::WriteAllText((Join-Path $local 'application-local.yaml'), $localYaml)
[IO.File]::WriteAllText((Join-Path $local 'login-demo.txt'), "BizAgent AI 本机模拟账号共用口令$([Environment]::NewLine)$($credentials.loginPassword)$([Environment]::NewLine)")
"已验证 MySQL $($parts[0])，地址 127.0.0.1:$DbPort，应用库 bizagent_local。"
'本机配置已写入被 Git 忽略的 local-data 目录。'
