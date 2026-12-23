; The dialog owns the credentials only until they are written to the protected
; configuration folder. Never pass them to command lines or DetailPrint.
Var DemoButton
Var ApiButton
Var Mode
Var HostInput
Var PortInput
Var IdInput
Var TokenInput
Var KeyInput
Var TlsInput
Var ApiHost
Var ApiPort
Var RunnerId
Var Token
Var KeyBase64
Var Tls

Function ChooseMode
  !insertmacro MUI_HEADER_TEXT "Modo de instalación" "Elige cómo se conectará el servicio."
  nsDialogs::Create 1018
  Pop $0
  ${If} $0 == error
    Abort
  ${EndIf}
  ${NSD_CreateFirstRadioButton} 2u 5u 290u 15u "Demostración local"
  Pop $DemoButton
  ${NSD_CreateLabel} 15u 23u 277u 33u "Inicia el Runner real con una API simulada en este equipo. Comprueba la sesión y ejecuta runner.ping sin pedir claves del cliente."
  Pop $0
  ${NSD_CreateAdditionalRadioButton} 2u 60u 290u 15u "Conectar a Externos API"
  Pop $ApiButton
  ${NSD_CreateLabel} 15u 78u 277u 32u "Requiere un servidor gRPC, un UUID y credenciales de prueba. Para servidores remotos se necesita TLS con un certificado válido."
  Pop $0
  ${NSD_CreateLabel} 2u 121u 292u 17u "El servicio se iniciará automáticamente con Windows."
  Pop $0
  ${If} $Mode == "api"
    ${NSD_Check} $ApiButton
  ${Else}
    ${NSD_Check} $DemoButton
  ${EndIf}
  nsDialogs::Show
FunctionEnd

Function SaveMode
  ${NSD_GetState} $ApiButton $0
  ${If} $0 == ${BST_CHECKED}
    StrCpy $Mode "api"
  ${Else}
    StrCpy $Mode "demo"
    StrCpy $Token ""
    StrCpy $KeyBase64 ""
  ${EndIf}
FunctionEnd

Function ApiSettings
  ${If} $Mode != "api"
    Abort
  ${EndIf}
  !insertmacro MUI_HEADER_TEXT "Conexión del Runner" "Usa los datos registrados en Externos API."
  nsDialogs::Create 1018
  Pop $0
  ${If} $0 == error
    Abort
  ${EndIf}
  ${NSD_CreateLabel} 0 3u 168u 10u "Servidor gRPC (sin https://)"
  Pop $0
  ${NSD_CreateLabel} 200u 3u 80u 10u "Puerto"
  Pop $0
  ${NSD_CreateText} 0 15u 192u 13u "$ApiHost"
  Pop $HostInput
  ${NSD_CreateText} 200u 15u 90u 13u "$ApiPort"
  Pop $PortInput
  ${NSD_CreateCheckbox} 0 32u 296u 13u "Usar TLS (obligatorio fuera de 127.0.0.1 y ::1)"
  Pop $TlsInput
  ${If} $Tls == "true"
    ${NSD_Check} $TlsInput
  ${EndIf}
  ${NSD_CreateLabel} 0 49u 87u 12u "UUID del Runner"
  Pop $0
  ${NSD_CreateText} 88u 47u 202u 13u "$RunnerId"
  Pop $IdInput
  ${NSD_CreateLabel} 0 68u 87u 12u "Credencial"
  Pop $0
  ${NSD_CreatePassword} 88u 66u 202u 13u ""
  Pop $TokenInput
  ${NSD_CreateLabel} 0 87u 87u 12u "HMAC (Base64)"
  Pop $0
  ${NSD_CreatePassword} 88u 85u 202u 13u ""
  Pop $KeyInput
  ${NSD_CreateLabel} 0 105u 296u 33u "El instalador guarda los secretos en archivos locales con permisos restringidos, sin cifrado adicional. Usa datos de laboratorio durante la evaluación."
  Pop $0
  nsDialogs::Show
FunctionEnd

Function ReadApiSettings
  ${NSD_GetText} $HostInput $ApiHost
  ${NSD_GetText} $PortInput $ApiPort
  ${NSD_GetText} $IdInput $RunnerId
  ${NSD_GetText} $TokenInput $Token
  ${NSD_GetText} $KeyInput $KeyBase64
  ${NSD_GetState} $TlsInput $0
  StrCpy $Tls "true"
  ${If} $0 != ${BST_CHECKED}
    StrCpy $Tls "false"
    ${If} $ApiHost != "127.0.0.1"
    ${AndIf} $ApiHost != "::1"
      MessageBox MB_ICONEXCLAMATION "Activa TLS para conectar a un servidor remoto."
      Abort
    ${EndIf}
  ${EndIf}
  StrLen $0 $RunnerId
  StrLen $1 $ApiHost
  StrLen $2 $ApiPort
  StrLen $3 $Token
  StrLen $4 $KeyBase64
  ${If} $0 != 36
  ${OrIf} $1 < 1
  ${OrIf} $1 > 253
  ${OrIf} $2 < 1
  ${OrIf} $2 > 5
  ${OrIf} $3 < 1
  ${OrIf} $3 > 1000
  ${OrIf} $4 < 43
  ${OrIf} $4 > 1000
    MessageBox MB_ICONEXCLAMATION "Revisa los datos. El UUID lleva 36 caracteres. La clave HMAC debe contener al menos 32 bytes codificados en Base64. Se admiten hasta 1000 caracteres por secreto."
    Abort
  ${EndIf}
FunctionEnd
