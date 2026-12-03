<#
.SYNOPSIS
  Project commands, like "npm run <script>". Run ".\run.ps1" with no command to list them.

.EXAMPLE
  .\run.ps1 dev        # app on in-memory H2
.EXAMPLE
  .\run.ps1 start      # PostgreSQL in Docker + app on it

.NOTES
  Finds a JDK matching <java.version> in pom.xml and uses it for this run only,
  so the JDK on your PATH can stay as it is.
#>
param(
    [Parameter(Position = 0)]
    [string]$Command = 'help',
    # Passed on to the command (e.g. .\run.ps1 test -Dtest=TaskFormTest)
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$Rest
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
Set-Location $root

$commands = [ordered]@{
    'dev'     = 'Run the app on in-memory H2 (data lost on stop)'
    'start'   = 'Start PostgreSQL in Docker, run the app on it (data kept)'
    'test'    = 'Run the tests (H2, no Docker needed)'
    'build'   = 'Build the jar into target/ (runs the tests)'
    'ui'      = 'React UI with hot reload on http://localhost:5173 (the app must run too: dev or start)'
    'stop'    = 'Stop the Docker containers (keeps the data)'
    'reset'   = 'Stop the Docker containers and DELETE all their data (asks first)'
    'help'    = 'List the commands'
}

function Show-Help {
    Write-Host "Usage: .\run.ps1 <command>`n"
    foreach ($c in $commands.Keys) { Write-Host ('  {0,-8} {1}' -f $c, $commands[$c]) }
    Write-Host "`nApp: http://localhost:8080 (anna / nikos / maria, password: demo)"
    Write-Host 'Process modeller and form builder: in the app, as maria (manager)'
}

function Get-JdkMajor([string]$jdkHome) {
    $release = Join-Path $jdkHome 'release'
    if (-not (Test-Path $release)) { return $null }
    $line = Select-String -Path $release -Pattern '^JAVA_VERSION="(\d+)' | Select-Object -First 1
    if ($line) { return [int]$line.Matches[0].Groups[1].Value }
    return $null
}

function Use-ProjectJdk {
    [xml]$pom = Get-Content (Join-Path $root 'pom.xml') -Raw
    $want = [int]$pom.project.properties.'java.version'

    if ($env:JAVA_HOME -and (Get-JdkMajor $env:JAVA_HOME) -eq $want) { return }

    $searchRoots = @(
        "$env:ProgramFiles\Eclipse Adoptium", "$env:ProgramFiles\Microsoft", "$env:ProgramFiles\Java",
        "$env:ProgramFiles\Zulu", "$env:ProgramFiles\Amazon Corretto", "$env:USERPROFILE\.jdks"
    ) | Where-Object { Test-Path $_ }

    $jdk = $searchRoots | ForEach-Object { Get-ChildItem $_ -Directory } |
        Where-Object { (Get-JdkMajor $_.FullName) -eq $want } |
        Sort-Object Name -Descending | Select-Object -First 1

    if (-not $jdk) { throw "No JDK $want found (pom.xml needs it). Install one, or set JAVA_HOME to it." }

    $env:JAVA_HOME = $jdk.FullName
    $env:Path = "$($jdk.FullName)\bin;$env:Path"
    Write-Host "Using JDK $want at $($jdk.FullName)"
}

function Invoke-Native {
    param([string]$Exe, [string[]]$Arguments)
    # Tools write warnings to stderr; in Windows PowerShell 5.1, with output redirected, each such line
    # would count as an error and stop the script. Judge the tool by its exit code instead.
    $ErrorActionPreference = 'Continue'
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe $($Arguments -join ' ') failed (exit code $LASTEXITCODE)" }
}

function Test-Docker {
    # cmd hides docker's error output without PowerShell 5.1 turning it into an exception
    cmd /c 'docker info >nul 2>&1'
    return $LASTEXITCODE -eq 0
}

function Assert-Docker {
    if (Test-Docker) { return }
    # Machine-wide install, per-user install, or next to the docker CLI on the PATH (<install>\resources\bin\docker.exe)
    $candidates = @(
        "$env:ProgramFiles\Docker\Docker\Docker Desktop.exe",
        "$env:LOCALAPPDATA\Programs\DockerDesktop\Docker Desktop.exe"
    )
    $cli = Get-Command docker -ErrorAction SilentlyContinue
    if ($cli) { $candidates += Join-Path (Split-Path (Split-Path (Split-Path $cli.Source))) 'Docker Desktop.exe' }
    $desktop = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (-not $desktop) { throw 'Docker is not running, and Docker Desktop was not found. Start it, then try again.' }
    Write-Host 'Docker is not running: starting Docker Desktop (can take a minute)...'
    Start-Process $desktop
    $deadline = (Get-Date).AddMinutes(3)
    while (-not (Test-Docker)) {
        if ((Get-Date) -gt $deadline) { throw 'Docker Desktop did not become ready within 3 minutes. Check it, then try again.' }
        Start-Sleep -Seconds 3
    }
    Write-Host 'Docker is ready.'
}

function Assert-PortFree([int]$port) {
    $busy = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $busy) { return }
    $proc = Get-Process -Id $busy.OwningProcess -ErrorAction SilentlyContinue
    throw ("Port $port is already in use by $($proc.ProcessName) (PID $($busy.OwningProcess)), " +
        "probably the app from an earlier run. Stop that one first (Ctrl+C in its terminal), " +
        "or: Stop-Process -Id $($busy.OwningProcess)")
}

function Start-App([string]$springProfile) {
    Assert-PortFree 8080
    Use-ProjectJdk
    $mvnArgs = @('spring-boot:run')
    if ($springProfile) { $mvnArgs += "-Dspring-boot.run.profiles=$springProfile" }
    Invoke-Native mvn ($mvnArgs + $Rest)
}

try {
switch ($Command) {
    'dev'    { Start-App $null }
    'start'  { Assert-Docker; Invoke-Native docker @('compose', 'up', '-d', '--wait'); Start-App 'postgres' }
    'test'   { Use-ProjectJdk; Invoke-Native mvn (@('test') + $Rest) }
    'build'  { Use-ProjectJdk; Invoke-Native mvn (@('package') + $Rest) }
    'ui'     {
        # Node.js is downloaded into frontend/node by the first Maven build (frontend-maven-plugin in pom.xml)
        $npm = Join-Path $root 'frontend\node\npm.cmd'
        if (-not (Test-Path $npm)) { Use-ProjectJdk; Invoke-Native mvn @('generate-resources') }
        $env:Path = "$(Join-Path $root 'frontend\node');$env:Path"
        Set-Location (Join-Path $root 'frontend')
        if (-not (Test-Path 'node_modules')) { Invoke-Native $npm @('ci', '--no-audit', '--no-fund') }
        Write-Host 'Sign in at http://localhost:5173/login, then edit frontend/src: the page updates as you save.'
        Invoke-Native $npm (@('run', 'dev') + $Rest)
    }
    'stop'   {
        if (-not (Test-Docker)) { Write-Host 'Docker is not running, so nothing to stop.'; return }
        Invoke-Native docker @('compose', 'down')
    }
    'reset'  {
        Assert-Docker
        $answer = Read-Host 'Delete ALL PostgreSQL data (expenses, processes, saved forms and models)? Type yes'
        if ($answer -ne 'yes') { Write-Host 'Cancelled.'; return }
        Invoke-Native docker @('compose', 'down', '-v')
    }
    'help'   { Show-Help }
    default  { Write-Host "Unknown command '$Command'.`n"; Show-Help; exit 1 }
}
}
catch {
    Write-Host "Error: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
