@echo off
setlocal
title Maximus Runner Client
echo.
echo  MAXIMUS RUNNER CLIENT
echo  =====================
echo.
if exist "%~dp0demo.jar" (echo  Modo: DEMOSTRACION LOCAL - API simulada) else (echo  Modo: EXTERNOS API)
echo.
"%SystemRoot%\System32\sc.exe" query MaximusRunner
echo.
echo  Ultimos eventos. Un resultado de una sesion anterior solo es historico.
echo  Registros: %ProgramData%\MaximusRunner\logs
echo.
if not exist "%ProgramData%\MaximusRunner\logs\runner-0.log" (
  echo  Abre este diagnostico como administrador para leer los registros.
  echo  Si el archivo falta, revisa MaximusRunner.err.log y MaximusRunner.wrapper.log.
) else (
  "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -Command "Get-Content -LiteralPath (Join-Path $env:ProgramData 'MaximusRunner\logs\runner-0.log') -Tail 160 | Where-Object {$_ -match 'DEMO LOCAL|Starting Runner|\[STATE\]|COMMAND_RESULT|HEARTBEAT received|gRPC stream error|SEVERE|GRAVE'} | Select-Object -Last 15"
)
echo.
pause
endlocal
