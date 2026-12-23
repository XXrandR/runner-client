#Requires -Version 5.1
#Requires -RunAsAdministrator
<#
.SYNOPSIS
    Verifica el servicio local. Solo -ProbarControles permite detenerlo y reiniciarlo.
#>
[CmdletBinding()]
param([switch]$ProbarControles)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$serviceName = 'MaximusRunner'
$installRoot = Join-Path $env:ProgramW6432 'Maximus Runner Client'
$dataRoot = Join-Path $env:ProgramData 'MaximusRunner'
$logPath = Join-Path $dataRoot 'logs\runner-0.log'
$definition = Get-CimInstance -ClassName Win32_Service -Filter "Name='MaximusRunner'"
if (-not $definition) { throw 'No se encontro MaximusRunner en Servicios.' }
if ($definition.PathName.Trim('"') -ine (Join-Path $installRoot 'MaximusRunner.exe')) {
    throw 'El ejecutable registrado es diferente. Se cancela la prueba.'
}
[xml]$config = Get-Content -LiteralPath (Join-Path $installRoot 'MaximusRunner.xml') -Raw -Encoding UTF8
if ($config.service.arguments -notlike '*com.maximus.demo.LocalDemo' -or
    -not (Test-Path -LiteralPath (Join-Path $installRoot 'demo.jar'))) {
    throw 'La prueba solo admite la demostracion local. No se modifica el servicio.'
}
if ($definition.StartName -ine 'NT AUTHORITY\LocalService' -or $definition.StartMode -ne 'Auto') {
    throw 'La cuenta o el tipo de inicio no coincide con la instalacion esperada.'
}

function Get-RunnerLogLength {
    if (Test-Path -LiteralPath $logPath) {
        return (Get-Item -LiteralPath $logPath).Length
    }
    return 0
}

function Wait-RunnerPing {
    param([long]$Offset)
    $end = (Get-Date).AddSeconds(45)
    while ((Get-Date) -lt $end) {
        if ((Get-Service -Name $serviceName).Status -eq 'Running' -and (Test-Path -LiteralPath $logPath)) {
            $file = [IO.File]::Open($logPath, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
            try {
                if ($file.Length -lt $Offset) { $Offset = 0 }
                $file.Position = $Offset
                $reader = [IO.StreamReader]::new($file)
                try { $history = $reader.ReadToEnd() } finally { $reader.Dispose() }
            } finally { $file.Dispose() }
            $start = $history.LastIndexOf('Starting Runner;')
            if ($start -ge 0) {
                $lastStart = $history.Substring($start)
                if ($lastStart.Contains('DEMO LOCAL | ACTIVE | runner.ping OK') -and
                    $lastStart.Contains('HEARTBEAT received')) {
                    Write-Host 'OK - sesion de demostracion, ping verificado y heartbeat recibido.' -ForegroundColor Green
                    return
                }
            }
        }
        Start-Sleep -Milliseconds 500
    }
    throw ('Sin confirmacion de ping y heartbeat nuevos. Revisa ' + $logPath)
}

function Wait-RunnerState {
    param([string]$State)
    $service = Get-Service -Name $serviceName
    $service.WaitForStatus([System.ServiceProcess.ServiceControllerStatus]$State, [TimeSpan]::FromSeconds(60))
    Write-Host "OK - $serviceName $State"
}

$definition | Format-List DisplayName, Name, State, StartMode, StartName, ProcessId
if (-not $ProbarControles) {
    Write-Host 'Solo consulta. Las lineas del log pueden corresponder a un arranque anterior.'
    if (Test-Path -LiteralPath $logPath) {
        Get-Content -LiteralPath $logPath -Tail 100 |
            Where-Object { $_ -match 'Starting Runner|DEMO LOCAL|\[STATE\]|HEARTBEAT received' } |
            Select-Object -Last 8
    }
    return
}

# Never accept a previous run's ping as proof of a successful restart.
Stop-Service -Name $serviceName
Wait-RunnerState 'Stopped'
$before = Get-RunnerLogLength
Start-Service -Name $serviceName
Wait-RunnerState 'Running'
Wait-RunnerPing $before

$before = Get-RunnerLogLength
Restart-Service -Name $serviceName
Wait-RunnerState 'Running'
Wait-RunnerPing $before
Write-Host 'OK - detener, iniciar y reiniciar. La demo queda en ejecucion.' -ForegroundColor Green
