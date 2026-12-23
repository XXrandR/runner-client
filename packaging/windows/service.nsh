; Each checked operation runs without a command shell. No secret is an argument.
!macro Checked label command
  StrCpy $Stage "${label}"
  DetailPrint "$Stage"
  nsExec::ExecToStack /TIMEOUT=60000 '${command}'
  Pop $ReturnCode
  Pop $Detail
  ${If} $ReturnCode != 0
    Goto failed
  ${EndIf}
  StrCpy $Detail ""
!macroend

!macro Writable subdir
  !insertmacro Checked "Habilitar escritura en ${subdir}" '"$SYSDIR\icacls.exe" "$DataDir\${subdir}" /grant:r "NT SERVICE\MaximusRunner:(OI)(CI)M"'
!macroend

!macro SaveConfig
  StrCpy $Stage "Guardar los datos de conexión"
  ClearErrors
  FileOpen $0 "$DataDir\config\runner.properties" w
  IfErrors failed
  FileWriteUTF16LE /BOM $0 "host=$ApiHost$\r$\nport=$ApiPort$\r$\nrunner-id=$RunnerId$\r$\ntls=$Tls$\r$\n"
  FileWriteUTF16LE $0 "credential-file=credential.txt$\r$\nkey-file=hmac.key$\r$\n"
  FileClose $0
  IfErrors failed
  FileOpen $0 "$DataDir\config\credential.txt" w
  IfErrors failed
  FileWriteUTF16LE /BOM $0 "$Token"
  FileClose $0
  StrCpy $Token ""
  IfErrors failed
  FileOpen $0 "$DataDir\config\hmac.key" w
  IfErrors failed
  FileWriteUTF16LE /BOM $0 "$KeyBase64"
  FileClose $0
  StrCpy $KeyBase64 ""
  IfErrors failed
!macroend

Function StartAndCheck
  StrCpy $ResultText "El servicio se registró pero no se pudo validar el arranque. Revisa Servicios y ejecuta Diagnóstico como administrador. Los registros están en $DataDir\logs."
  DetailPrint "Iniciando Maximus Runner Client..."
  nsExec::ExecToLog /TIMEOUT=45000 '"$INSTDIR\MaximusRunner.exe" start'
  Pop $0
  ${If} $0 != 0
    Goto warning
  ${EndIf}
  StrCpy $1 30
  StrCpy $2 "runner.ping OK"
  ${If} $Mode == "api"
    StrCpy $2 "Starting Runner"
  ${EndIf}
  ; The data folder is new. The log must therefore come from this installation.
  nextTry:
    Sleep 1000
    IfFileExists "$DataDir\logs\runner-0.log" 0 waitMore
    nsExec::ExecToStack '"$SYSDIR\findstr.exe" /L /C:"$2" "$DataDir\logs\runner-0.log"'
    Pop $0
    Pop $3
    StrCmp $0 0 confirm
  waitMore:
    IntOp $1 $1 - 1
    IntCmp $1 0 warning warning nextTry
  confirm:
    nsExec::ExecToStack /TIMEOUT=15000 '"$INSTDIR\MaximusRunner.exe" status'
    Pop $0
    Pop $3
    StrCmp $0 0 +2
      Goto warning
    StrCpy $3 $3 7
    StrCmp $3 "Started" +2
      Goto warning
    ${If} $Mode == "demo"
      StrCpy $ResultText "Demostración local verificada.$\r$\n$\r$\nEl Runner alcanzó ACTIVE y la API simulada recibió la respuesta correcta a runner.ping.$\r$\n$\r$\nAbre Servicios y busca Maximus Runner Client para iniciarlo, detenerlo o reiniciarlo."
    ${Else}
      StrCpy $ResultText "Windows inició el servicio Maximus Runner Client.$\r$\n$\r$\nLa conexión a Externos API se comprueba por separado. Busca ACTIVE en los registros. Si la API está desconectada, el Runner seguirá intentando reconectarse."
    ${EndIf}
    DetailPrint "$ResultText"
    Return
  warning:
    SetErrorLevel 2
    DetailPrint "$ResultText"
    MessageBox MB_ICONEXCLAMATION "$ResultText"
FunctionEnd

!macro RemoveProgram
  ; Only the private runtime is recursively removed. Never remove user data here.
  RMDir /r "$INSTDIR\runtime"
  Delete "$INSTDIR\MaximusRunner.exe"
  Delete "$INSTDIR\MaximusRunner.xml"
  Delete "$INSTDIR\runner.jar"
  Delete "$INSTDIR\demo.jar"
  Delete "$INSTDIR\WinSW-LICENSE.txt"
  Delete "$INSTDIR\TERCEROS.txt"
  Delete "$INSTDIR\AVISOS.zip"
  Delete "$INSTDIR\Diagnostico.cmd"
  Delete "$INSTDIR\Desinstalar.exe"
  RMDir "$INSTDIR"
!macroend

Function Rollback
  ReadRegStr $0 HKLM "${SVCREG}" "ImagePath"
  ${If} $OwnApp == "yes"
  ${AndIf} $0 == '"$INSTDIR\MaximusRunner.exe"'
    nsExec::ExecToLog /TIMEOUT=45000 '"$INSTDIR\MaximusRunner.exe" uninstall'
    Pop $1
    ${If} $1 != 0
      DetailPrint "Se conservaron los archivos. No se pudo retirar el registro del servicio."
      Return
    ${EndIf}
  ${EndIf}
  ${If} $Registered == "yes"
    DeleteRegKey HKLM "${UNINSTALL}"
  ${EndIf}
  SetOutPath "$TEMP"
  ${If} $OwnApp == "yes"
    !insertmacro RemoveProgram
  ${EndIf}
  ${If} $OwnData == "yes"
    ; Called only before first start, on the newly created folder.
    Delete "$DataDir\config\credential.txt"
    Delete "$DataDir\config\hmac.key"
    Delete "$DataDir\config\runner.properties"
    Delete "$DataDir\config\connectors.json"
    Delete "$DataDir\logs\MaximusRunner.wrapper.log"
    RMDir "$DataDir\config"
    RMDir "$DataDir\work"
    RMDir "$DataDir\tmp"
    RMDir "$DataDir\logs"
    RMDir "$DataDir"
  ${EndIf}
FunctionEnd

Function un.ArchiveData
  IfFileExists "$DataDir\*.*" 0 finish
  StrCpy $0 0
  next:
    IntOp $0 $0 + 1
    StrCpy $1 "$DataDir-respaldo-$0"
    IfFileExists "$1\*.*" next
    ClearErrors
    Rename "$DataDir" "$1"
    IfErrors kept
    DetailPrint "Datos y registros conservados en $1"
    Goto finish
  kept:
    MessageBox MB_ICONINFORMATION "Los datos se conservaron en $DataDir. Antes de reinstalar, cierra los registros y cambia el nombre de la carpeta."
  finish:
FunctionEnd
