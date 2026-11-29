[CmdletBinding()]
param([switch]$Offline)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$target = Join-Path $project 'target'
$evidence = Join-Path $project 'evidence'
$run = Join-Path $target ('verify-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$settings = Join-Path $target 'poc-maven-settings.xml'
$repository = Join-Path $target 'maven-repository'
$maven = (Get-Command mvn -ErrorAction Stop).Source

New-Item -ItemType Directory -Path $run, $repository, $evidence -Force | Out-Null
# 两级 Maven 设置均为该实验独立文件，避免调用用户级镜像或服务器配置。
[IO.File]::WriteAllText($settings, '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"></settings>')
$options = @('-B', '-ntp', '-e', '-gs', $settings, '-s', $settings,
    "-Dmaven.repo.local=$repository", '-Dstyle.color=never')
if ($Offline) { $options += '-o' }

Push-Location -LiteralPath $project
try {
    & $maven @options verify "-Dpoc.evidenceDirectory=$run" *> (Join-Path $run 'maven-verify.log')
    $verifyExit = $LASTEXITCODE
    Get-Content -LiteralPath (Join-Path $run 'maven-verify.log') -Tail 25
    if ($verifyExit -ne 0) { throw "Maven verify failed. Evidence directory: $run" }

    $pomLog = Join-Path $run 'effective-pom.log'
    & $maven @options help:effective-pom "-Doutput=$(Join-Path $run 'effective-pom.xml')" *> $pomLog
    if ($LASTEXITCODE -ne 0) { throw "Effective POM failed. Evidence directory: $run" }

    $treeLog = Join-Path $run 'dependency-tree.log'
    & $maven @options dependency:tree -Dverbose "-DoutputFile=$(Join-Path $run 'dependency-tree.txt')" *> $treeLog
    if ($LASTEXITCODE -ne 0) { throw "Dependency tree failed. Evidence directory: $run" }

    foreach ($file in @('effective-pom.xml', 'dependency-tree.txt',
            'tool-and-event-observation.json', 'maven-verify.log')) {
        if (-not (Test-Path -LiteralPath (Join-Path $run $file) -PathType Leaf)) {
            throw "Missing evidence $file in $run"
        }
    }
    foreach ($file in @('effective-pom.xml', 'dependency-tree.txt',
            'tool-and-event-observation.json', 'maven-verify.log')) {
        Copy-Item -LiteralPath (Join-Path $run $file) -Destination $evidence -Force
    }
    Write-Output "POC-02 evidence saved to $evidence"
} finally {
    Pop-Location
}
