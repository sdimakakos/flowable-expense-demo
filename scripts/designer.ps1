<#
.SYNOPSIS
  Move the expense process between this project and the Flowable Modeler (docker compose --profile designer).

.EXAMPLE
  .\scripts\designer.ps1 import   # project BPMN file -> Modeler (first time only)
.EXAMPLE
  .\scripts\designer.ps1 export   # Modeler -> project BPMN file (then restart the app to deploy)

.NOTES
  Uses the local demo Modeler account from docker-compose.yml (admin / test).
#>
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('import', 'export')]
    [string]$Action,
    [string]$ModelKey = 'expenseApproval',
    [string]$BaseUrl = 'http://localhost:8081/flowable-ui',
    [string]$User = 'admin',
    [string]$Password = 'test',
    # Where export writes; defaults to the project's process file
    [string]$OutFile
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$bpmn = Join-Path $root 'src\main\resources\processes\expense-approval.bpmn20.xml'
$target = if ($OutFile) { $OutFile } else { $bpmn }
$jar = [System.IO.Path]::GetTempFileName()

function Invoke-Curl([string[]]$CurlArgs) {
    $out = & curl.exe -s -S -b $jar -c $jar -w "`n%{http_code}" @CurlArgs
    if ($LASTEXITCODE -ne 0) { throw "Cannot reach the Modeler at $BaseUrl. Is it running? (docker compose --profile designer up -d)" }
    $lines = @($out)
    $status = [int]$lines[-1]
    $body = ($lines[0..($lines.Count - 2)] -join "`n")
    if ($status -ge 400) { throw "HTTP $status from Modeler: $body" }
    return $body
}

function Find-Model {
    $json = Invoke-Curl @("$BaseUrl/modeler-app/rest/models?filter=processes&modelType=0&sort=modifiedDesc") | ConvertFrom-Json
    return @($json.data | Where-Object { $_.key -eq $ModelKey }) | Select-Object -First 1
}

try {
    $null = Invoke-Curl @('-X', 'POST', "$BaseUrl/app/authentication",
        '--data-urlencode', "j_username=$User", '--data-urlencode', "j_password=$Password",
        '--data-urlencode', 'submit=Login')

    $model = Find-Model

    if ($Action -eq 'import') {
        if ($model) {
            Write-Host "Model '$ModelKey' already exists in the Modeler (id $($model.id)). Edit it there, then run: .\scripts\designer.ps1 export"
            return
        }
        $created = Invoke-Curl @('-F', "file=@$bpmn;type=text/xml", "$BaseUrl/modeler-app/rest/import-process-model") | ConvertFrom-Json
        Write-Host "Imported '$($created.name)' -> $BaseUrl/modeler/#/editor/$($created.id)"
    }
    else {
        if (-not $model) { throw "No model with key '$ModelKey' in the Modeler. Run: .\scripts\designer.ps1 import" }
        $tmp = [System.IO.Path]::GetTempFileName()
        $null = Invoke-Curl @('-o', $tmp, "$BaseUrl/modeler-app/rest/models/$($model.id)/bpmn20")
        [xml]$check = Get-Content $tmp -Raw   # fail before overwriting if it isn't valid XML
        if (-not $check.definitions.process) { throw 'Export did not contain a <process> element; project file left unchanged.' }
        Move-Item $tmp $target -Force
        Write-Host "Exported '$($model.name)' (last changed $([DateTimeOffset]::FromUnixTimeMilliseconds($model.lastUpdated).LocalDateTime)) to:"
        Write-Host "  $target"
        Write-Host 'Restart the app to deploy it as a new process version.'
    }
}
finally {
    Remove-Item $jar -ErrorAction SilentlyContinue
}
