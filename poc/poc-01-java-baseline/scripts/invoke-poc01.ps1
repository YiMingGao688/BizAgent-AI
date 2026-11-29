#Requires -Version 7.2
[CmdletBinding()]
param(
    [string] $MySqlHome,
    [ValidateRange(1024, 65535)] [int] $DbPort = 13306,
    [ValidateRange(1024, 65535)] [int] $HttpPort = 18080
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
if (-not $MySqlHome) { $MySqlHome = Join-Path $project 'target\poc-tools\mysql-8.4.13-winx64' }
$MySqlHome = (Resolve-Path -LiteralPath $MySqlHome).Path
$mysqld = Join-Path $MySqlHome 'bin\mysqld.exe'
$mysql = Join-Path $MySqlHome 'bin\mysql.exe'
$maven = (Get-Command mvn -ErrorAction Stop).Source
$java = (Get-Command java -ErrorAction Stop).Source
$version = & $mysqld --no-defaults --version
if ($LASTEXITCODE -ne 0 -or $version -notmatch '\b8\.4\.13\b') { throw 'MySQL 8.4.13 is required.' }
if ($DbPort -eq $HttpPort) { throw 'Choose different database and HTTP ports.' }
foreach ($port in @($DbPort, $HttpPort)) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $port)
    try { $listener.Start() } finally { $listener.Stop() }
}

$runId = [Guid]::NewGuid().ToString('N').Substring(0, 12)
$schema = 'bizagent_poc_' + $runId
$memoryName = 'BIZAGENTPOC_' + $runId
$appPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$rootPassword = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
$run = Join-Path $project "target\poc-run-$runId"
$dataDir = Join-Path $run 'data'
$evidence = Join-Path $project 'evidence'
$utf8 = [Text.UTF8Encoding]::new($false)
[void][IO.Directory]::CreateDirectory($dataDir)
[void][IO.Directory]::CreateDirectory($evidence)

function Start-PocChild {
    param([string] $Executable, [string[]] $Arguments, [switch] $Capture, [string] $Password)
    $psi = [Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $Executable
    $psi.WorkingDirectory = $run
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    foreach ($argument in $Arguments) { $psi.ArgumentList.Add($argument) }
    if ($Capture) {
        $psi.RedirectStandardInput = $true
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
    }
    [void]$psi.Environment.Remove('MYSQL_PWD')
    if ($Password) { $psi.Environment['MYSQL_PWD'] = $Password }
    [Diagnostics.Process]::Start($psi)
}

function Stop-PocChild([Diagnostics.Process] $Child) {
    if ($null -eq $Child) { return }
    if (-not $Child.HasExited) {
        $Child.Kill()
        if (-not $Child.WaitForExit(10000)) { throw 'An owned POC process did not exit.' }
    }
    $Child.Dispose()
}

function Invoke-PocSql {
    param([string[]] $Connection, [string] $Sql, [string] $Password)
    $clientArguments = @('--no-defaults','--batch','--raw','--skip-column-names') + $Connection
    $child = Start-PocChild -Executable $mysql -Arguments $clientArguments -Capture -Password $Password
    try {
        $output = $child.StandardOutput.ReadToEndAsync()
        $errorOutput = $child.StandardError.ReadToEndAsync()
        try { $child.StandardInput.WriteLine($Sql) } finally { $child.StandardInput.Close() }
        if (-not $child.WaitForExit(10000)) { throw 'The local MySQL client timed out.' }
        $null = $errorOutput.GetAwaiter().GetResult()
        [pscustomobject]@{ ExitCode = $child.ExitCode; Output = $output.GetAwaiter().GetResult().Trim() }
    } finally { Stop-PocChild $child }
}

function Wait-PocSql {
    param([Diagnostics.Process] $Server, [string[]] $Connection, [string] $Sql, [string] $Password)
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        if ($Server.HasExited) { throw "The scratch MySQL process exited with code $($Server.ExitCode)." }
        $result = Invoke-PocSql -Connection $Connection -Sql $Sql -Password $Password
        if ($result.ExitCode -eq 0) { return $result.Output }
        Start-Sleep -Milliseconds 300
    } while ($timer.Elapsed.TotalSeconds -lt 45)
    throw 'The scratch MySQL instance did not accept the readiness query.'
}

$baseOptions = @('--no-defaults',"--basedir=$MySqlHome","--datadir=$dataDir",
    ('--log-error=' + (Join-Path $run 'mysql.log')), '--mysqlx=OFF',
    '--innodb-buffer-pool-size=64M','--innodb-redo-log-capacity=32M')
$ipc = @('--shared-memory',"--shared-memory-base-name=$memoryName")
$rootConnection = @('--protocol=MEMORY',"--shared-memory-base-name=$memoryName",'--user=root')
$environment = @{
    BIZAGENT_POC_JDBC_URL = "jdbc:mysql://127.0.0.1:$DbPort/$schema" + '?sslMode=DISABLED&allowPublicKeyRetrieval=true'
    BIZAGENT_POC_DB_USER = 'bizagent_poc'
    BIZAGENT_POC_DB_PASSWORD = $appPassword
}
$previous = @{}
$server = $null
$bootstrap = $null
$runtime = $null
$verifyLog = Join-Path $run 'maven-verify.log'
$dependencyLog = Join-Path $run 'maven-dependency.log'
$startupLog = Join-Path $run 'startup.log'
$startupError = Join-Path $run 'startup-stderr.log'

Push-Location -LiteralPath $project
try {
    Write-Output "POC run $runId. Creating a new scratch MySQL data directory."
    $initializer = Start-PocChild -Executable $mysqld -Arguments ($baseOptions + '--initialize-insecure')
    try {
        if (-not $initializer.WaitForExit(60000) -or $initializer.ExitCode -ne 0) {
            throw 'Scratch MySQL initialization failed. See the exported mysql.log.'
        }
    } finally { Stop-PocChild $initializer }

    # 空口令只存在于不监听 TCP 的初始化阶段，SQL 通过唯一的本机共享内存通道提交。
    $bootstrap = Start-PocChild -Executable $mysqld -Arguments ($baseOptions + $ipc + '--skip-networking')
    if ((Wait-PocSql -Server $bootstrap -Connection $rootConnection -Sql 'SELECT @@skip_networking;') -ne '1') {
        throw 'The bootstrap server unexpectedly enabled TCP.'
    }
    $setup = @"
CREATE DATABASE $schema CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER 'bizagent_poc'@'127.0.0.1' IDENTIFIED BY '$appPassword';
GRANT ALL PRIVILEGES ON $schema.* TO 'bizagent_poc'@'127.0.0.1';
ALTER USER 'root'@'localhost' IDENTIFIED BY '$rootPassword';
SHUTDOWN;
"@
    if ((Invoke-PocSql -Connection $rootConnection -Sql $setup).ExitCode -ne 0 -or -not $bootstrap.WaitForExit(15000)) {
        throw 'Creation of the isolated schema or bootstrap shutdown failed.'
    }
    Stop-PocChild $bootstrap
    $bootstrap = $null

    $server = Start-PocChild -Executable $mysqld -Arguments (
        $baseOptions + $ipc + @('--bind-address=127.0.0.1',"--port=$DbPort",'--skip-name-resolve'))
    $tcp = @('--protocol=TCP','--host=127.0.0.1',"--port=$DbPort",'--user=bizagent_poc',$schema)
    $identity = (Wait-PocSql -Server $server -Connection $tcp -Password $appPassword -Sql 'SELECT VERSION(), @@port, DATABASE(), @@datadir;') -split "\t"
    if ($identity.Count -ne 4 -or $identity[0] -ne '8.4.13' -or $identity[1] -ne "$DbPort" -or
            $identity[2] -ne $schema -or $identity[3].TrimEnd('\', '/') -ine $dataDir) {
        throw 'MySQL identity did not match the new scratch instance.'
    }
    $verification = @("MySQL=$($identity[0])", "Bind=127.0.0.1:$DbPort", "Schema=$schema",
        'IsolatedDataDirectory=verified', 'BootstrapTcpDisabled=verified')
    [IO.File]::WriteAllLines((Join-Path $evidence 'mysql-isolation.txt'), $verification, $utf8)
    $verification | Write-Output

    # 凭据仅传给本次脚本和子进程，Maven 参数和日志无此值。
    foreach ($entry in $environment.GetEnumerator()) {
        $previous[$entry.Key] = [Environment]::GetEnvironmentVariable($entry.Key, 'Process')
        [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
    }
    $settings = Join-Path $project 'target\poc-maven-settings.xml'
    [IO.File]::WriteAllText($settings, '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"></settings>', $utf8)
    $repo = Join-Path $project 'target\maven-repository'
    $options = @('-B','-ntp','-s',$settings,'-gs',$settings,"-Dmaven.repo.local=$repo",'-Dstyle.color=never')
    Write-Output 'Recording Maven effective POM and dependency tree.'
    & $maven @options help:effective-pom dependency:tree '-Dverbose' '-Doutput=evidence/effective-pom.xml' '-DoutputFile=evidence/dependency-tree.txt' *> $dependencyLog
    if ($LASTEXITCODE -ne 0) { throw 'Maven dependency evidence failed. See evidence/maven-dependency.log.' }
    Write-Output 'Running the real HTTP and MySQL integration suite.'
    & $maven @options verify *> $verifyLog
    if ($LASTEXITCODE -ne 0) { throw 'Maven verify failed. See evidence/maven-verify.log.' }

    $jar = Join-Path $project 'target\poc-01-java-baseline-0.1.0-SNAPSHOT.jar'
    $launch = @{
        FilePath = $java
        ArgumentList = @('-Xms64m','-Xmx384m','-jar',('"' + $jar + '"'),"--server.port=$HttpPort")
        WorkingDirectory = $run
        RedirectStandardOutput = $startupLog
        RedirectStandardError = $startupError
        PassThru = $true
        WindowStyle = 'Hidden'
    }
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $runtime = Start-Process @launch
    $startupSeconds = $null
    $http = [Net.Http.HttpClient]::new([Net.Http.HttpClientHandler]@{ UseProxy = $false })
    $http.Timeout = [TimeSpan]::FromSeconds(2)
    try {
        do {
            if ($runtime.HasExited) { throw "The packaged application exited with code $($runtime.ExitCode)." }
            $line = Select-String -LiteralPath $startupLog -Pattern 'Started JavaBaselineApplication in ([0-9.]+) seconds' | Select-Object -Last 1
            if ($line) {
                try {
                    $reply = $http.GetAsync("http://127.0.0.1:$HttpPort/api/csrf").GetAwaiter().GetResult()
                    try {
                        if ($reply.IsSuccessStatusCode) {
                            $startupSeconds = [double]::Parse($line.Matches[0].Groups[1].Value,
                                [Globalization.CultureInfo]::InvariantCulture)
                        }
                    } finally { $reply.Dispose() }
                } catch [Net.Http.HttpRequestException] {
                    # 启动日志与监听端口之间的短暂间隔，下一轮继续探测。
                }
            }
            if ($null -eq $startupSeconds) { Start-Sleep -Milliseconds 200 }
        } while ($null -eq $startupSeconds -and $timer.Elapsed.TotalSeconds -lt 45)
    } finally { $http.Dispose() }
    if ($null -eq $startupSeconds) { throw 'The packaged process did not become HTTP-ready.' }
    $runtime.Refresh()
    $metrics = [ordered]@{
        runId = $runId
        timestampAsiaShanghai = [DateTimeOffset]::UtcNow.ToOffset([TimeSpan]::FromHours(8)).ToString('o')
        httpPort = $HttpPort
        databasePort = $DbPort
        applicationPid = $runtime.Id
        jvmFlags = '-Xms64m -Xmx384m'
        springStartupSeconds = $startupSeconds
        processToHttpReadySeconds = [Math]::Round($timer.Elapsed.TotalSeconds, 3)
        workingSetMiB = [Math]::Round($runtime.WorkingSet64 / 1MB, 2)
        peakWorkingSetMiB = [Math]::Round($runtime.PeakWorkingSet64 / 1MB, 2)
        privateMemoryMiB = [Math]::Round($runtime.PrivateMemorySize64 / 1MB, 2)
    } | ConvertTo-Json
    [IO.File]::WriteAllText((Join-Path $evidence 'startup-metrics.json'), $metrics + [Environment]::NewLine, $utf8)
    $metrics | Write-Output
    Select-String -LiteralPath $verifyLog -Pattern 'Tests run:|BUILD SUCCESS' | ForEach-Object { $_.Line }
} finally {
    try {
        Stop-PocChild $runtime
        Stop-PocChild $bootstrap
        if ($null -ne $server) {
            try {
                if (-not $server.HasExited) {
                    $null = Invoke-PocSql -Connection $rootConnection -Sql 'SHUTDOWN;' -Password $rootPassword
                    $null = $server.WaitForExit(10000)
                }
            } finally { Stop-PocChild $server }
        }
    } finally {
        foreach ($entry in $previous.GetEnumerator()) {
            [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
        }
        foreach ($name in @('mysql.log','maven-dependency.log','maven-verify.log','startup.log','startup-stderr.log')) {
            $source = Join-Path $run $name
            if (Test-Path -LiteralPath $source -PathType Leaf) {
                $content = [IO.File]::ReadAllText($source).Replace($appPassword,'[redacted]').Replace($rootPassword,'[redacted]')
                if ($content) {
                    [IO.File]::WriteAllText((Join-Path $evidence $name),
                        [regex]::Replace($content,'\x1B\[[0-?]*[ -/]*[@-~]',''),$utf8)
                }
            }
        }
        Pop-Location
    }
    $resolvedRun = (Resolve-Path -LiteralPath $run).Path
    $resolvedData = (Resolve-Path -LiteralPath $dataDir).Path
    $directory = Get-Item -LiteralPath $resolvedData -Force
    if ($resolvedData -ieq (Join-Path $resolvedRun 'data') -and
            -not ($directory.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        Remove-Item -LiteralPath $resolvedData -Recurse -Force
    }
}
