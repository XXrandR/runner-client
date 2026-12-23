Unicode true
RequestExecutionLevel admin
ManifestDPIAware true
Name "Maximus Runner Client"
OutFile "MaximusRunner-Setup-x64.exe"
InstallDir "$PROGRAMFILES64\Maximus Runner Client"
BrandingText "Maximus Runner Client   •   1.0.0"
VIProductVersion "1.0.0.0"
VIAddVersionKey "ProductName" "Maximus Runner Client"
VIAddVersionKey "FileVersion" "1.0.0"
VIAddVersionKey "FileDescription" "Instalador de Maximus Runner Client para Windows x64"
VIAddVersionKey "LegalCopyright" "Maximus Runner Client"
SetCompressor zlib
ShowInstDetails show
ShowUninstDetails show

!include "MUI2.nsh"
!include "nsDialogs.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"
!include "WinVer.nsh"
!define SERVICE "MaximusRunner"
!define APP "Maximus Runner Client"
!define UNINSTALL "Software\Microsoft\Windows\CurrentVersion\Uninstall\MaximusRunner"
!define SVCREG "SYSTEM\CurrentControlSet\Services\MaximusRunner"

Var DataDir
Var ResultText
Var Stage
Var OwnData
Var OwnApp
Var Registered
Var ReturnCode
Var Detail

!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "Instalar Maximus Runner Client"
!define MUI_WELCOMEPAGE_TEXT "El asistente instalará un servicio de Windows con Java 25 incluido.$\r$\n$\r$\nPuedes iniciar, detener y reiniciar el Runner desde Servicios. No necesitas mantener una consola abierta.$\r$\n$\r$\nPara una presentación, elige Demostración local. Podrás verificar el funcionamiento sin conectar equipos externos."
!insertmacro MUI_PAGE_WELCOME
Page custom ChooseMode SaveMode
Page custom ApiSettings ReadApiSettings
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TITLE "Maximus Runner Client"
!define MUI_FINISHPAGE_TEXT "$ResultText"
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_TEXT "Abrir Servicios de Windows"
!define MUI_FINISHPAGE_RUN_FUNCTION OpenServices
!insertmacro MUI_PAGE_FINISH
!define MUI_UNCONFIRMPAGE_TEXT_TOP "Se detendrá y eliminará el servicio Maximus Runner Client. Los datos, las credenciales y los registros se conservarán en una carpeta de respaldo en ProgramData."
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Spanish"
!include "wizard.nsh"
!include "service.nsh"

Function .onInit
  ${IfNot} ${IsNativeAMD64}
  ${OrIfNot} ${AtLeastWin10}
    MessageBox MB_ICONSTOP "Este paquete requiere Windows x64 para procesadores Intel o AMD. Usa Windows 10/11 o Windows Server 2016 o posterior."
    Abort
  ${EndIf}
  SetRegView 64
  SetShellVarContext all
  StrCpy $INSTDIR "$PROGRAMFILES64\${APP}"
  StrCpy $DataDir "$APPDATA\${SERVICE}"
  StrCpy $Mode "demo"
  StrCpy $ApiHost "127.0.0.1"
  StrCpy $ApiPort "9090"
  StrCpy $Tls "true"
  ReadRegStr $0 HKLM "${SVCREG}" "ImagePath"
  ${If} $0 != ""
    MessageBox MB_ICONSTOP "Ya hay un servicio MaximusRunner. Para cambiar de modo, desinstálalo primero desde Aplicaciones instaladas."
    Abort
  ${EndIf}
FunctionEnd

Function OpenServices
  ExecShell "open" "$SYSDIR\mmc.exe" '"$SYSDIR\services.msc"'
FunctionEnd

Section "Runner"
  SetRegView 64
  SetShellVarContext all
  ; Fixed destinations. Never overwrite an existing application or data folder.
  StrCpy $INSTDIR "$PROGRAMFILES64\${APP}"
  StrCpy $Stage "Reservar $INSTDIR"
  System::Call 'kernel32::CreateDirectoryW(w "$INSTDIR", p 0) i .r0'
  StrCmp $0 0 failed
  StrCpy $OwnApp "yes"
  StrCpy $Stage "Reservar $DataDir"
  System::Call 'kernel32::CreateDirectoryW(w "$DataDir", p 0) i .r0'
  StrCmp $0 0 failed
  StrCpy $OwnData "yes"
  !insertmacro Checked "Proteger los datos" '"$SYSDIR\icacls.exe" "$DataDir" /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F"'
  ClearErrors
  CreateDirectory "$DataDir\config"
  CreateDirectory "$DataDir\logs"
  CreateDirectory "$DataDir\work"
  CreateDirectory "$DataDir\tmp"
  SetOutPath "$DataDir\config"
  File "connectors.json"
  StrCpy $Stage "Extraer Java 25 y el Runner"
  SetOutPath "$INSTDIR"
  File "payload\MaximusRunner.exe"
  File "payload\runner.jar"
  File "payload\WinSW-LICENSE.txt"
  File "payload\TERCEROS.txt"
  File "payload\AVISOS.zip"
  File "Diagnostico.cmd"
  SetOutPath "$INSTDIR\runtime"
  File /r "payload\runtime\*.*"
  SetOutPath "$INSTDIR"
  IfErrors failed
  ${If} $Mode == "demo"
    File "payload\demo.jar"
    File /oname=MaximusRunner.xml "payload\demo.xml"
  ${Else}
    File /oname=MaximusRunner.xml "payload\api.xml"
    !insertmacro SaveConfig
    !insertmacro Checked "Validar UUID, TLS y credenciales locales" '"$INSTDIR\runtime\bin\java.exe" --enable-native-access=ALL-UNNAMED -jar "$INSTDIR\runner.jar" --service "--config=$DataDir\config\runner.properties" --check-config'
  ${EndIf}
  IfErrors failed
  !insertmacro Checked "Registrar MaximusRunner" '"$INSTDIR\MaximusRunner.exe" install'
  StrCpy $Registered "yes"
  ReadRegStr $0 HKLM "${SVCREG}" "ObjectName"
  StrCpy $Stage "Validar cuenta LocalService"
  StrCmp $0 "NT AUTHORITY\LocalService" +2
    Goto failed
  !insertmacro Checked "Habilitar identidad del servicio" '"$SYSDIR\sc.exe" sidtype MaximusRunner unrestricted'
  !insertmacro Checked "Dar acceso de lectura a la configuración" '"$SYSDIR\icacls.exe" "$DataDir" /grant:r "NT SERVICE\MaximusRunner:(OI)(CI)RX"'
  !insertmacro Writable "logs"
  !insertmacro Writable "work"
  !insertmacro Writable "tmp"

  StrCpy $Stage "Registrar el desinstalador"
  ClearErrors
  WriteUninstaller "$INSTDIR\Desinstalar.exe"
  WriteRegStr HKLM "${UNINSTALL}" "DisplayName" "${APP}"
  WriteRegStr HKLM "${UNINSTALL}" "DisplayVersion" "1.0.0"
  WriteRegStr HKLM "${UNINSTALL}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${UNINSTALL}" "UninstallString" '"$INSTDIR\Desinstalar.exe"'
  WriteRegDWORD HKLM "${UNINSTALL}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINSTALL}" "NoRepair" 1
  IfErrors failed
  CreateDirectory "$SMPROGRAMS\${APP}"
  CreateShortcut "$SMPROGRAMS\${APP}\Servicios de Windows.lnk" "$SYSDIR\mmc.exe" '"$SYSDIR\services.msc"'
  CreateShortcut "$SMPROGRAMS\${APP}\Diagnóstico.lnk" "$INSTDIR\Diagnostico.cmd"
  Call StartAndCheck
  Goto done

  failed:
    DetailPrint "No se completó la instalación. Paso fallido - $Stage"
    DetailPrint "$Detail"
    Call Rollback
    MessageBox MB_ICONSTOP "No se completó la instalación.$\r$\n$Stage$\r$\n$\r$\nRevisa los detalles. Si la carpeta ya existía, consérvala y cambia su nombre antes de volver a instalar."
    SetErrorLevel 1
    Abort
  done:
SectionEnd

Section "Uninstall"
  SetRegView 64
  SetShellVarContext all
  StrCpy $INSTDIR "$PROGRAMFILES64\${APP}"
  StrCpy $DataDir "$APPDATA\${SERVICE}"
  ReadRegStr $0 HKLM "${UNINSTALL}" "InstallLocation"
  StrCmp $0 $INSTDIR +2
    Abort "La ruta registrada no corresponde a este producto."
  ReadRegStr $0 HKLM "${SVCREG}" "ImagePath"
  ${If} $0 != ""
    StrCmp $0 '"$INSTDIR\MaximusRunner.exe"' +2
      Abort "El servicio apunta a otro ejecutable. Se conserva la instalación."
    nsExec::ExecToLog /TIMEOUT=60000 '"$INSTDIR\MaximusRunner.exe" stopwait'
    Pop $0
    StrCmp $0 0 +2
      Abort "No se pudo detener el servicio. Cierra aplicaciones que lo estén usando y vuelve a intentarlo."
    nsExec::ExecToLog /TIMEOUT=60000 '"$INSTDIR\MaximusRunner.exe" uninstall'
    Pop $0
    StrCmp $0 0 +2
      Abort "No se pudo eliminar el servicio. Se conservan los archivos."
  ${EndIf}
  Call un.ArchiveData
  Delete "$SMPROGRAMS\${APP}\Servicios de Windows.lnk"
  Delete "$SMPROGRAMS\${APP}\Diagnóstico.lnk"
  RMDir "$SMPROGRAMS\${APP}"
  DeleteRegKey HKLM "${UNINSTALL}"
  SetOutPath "$TEMP"
  !insertmacro RemoveProgram
SectionEnd
