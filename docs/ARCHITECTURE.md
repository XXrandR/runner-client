# Arquitectura del Runner y del servicio

## Responsabilidad del producto

El editor web y su backend definen y coordinan el flujo. Externos API mantiene el canal de comunicación y entrega acciones al Runner. Cada acción de un nodo puede convertirse en un comando. El Runner ejecuta la operación con los recursos y los permisos locales que tenga asignados y devuelve sus resultados por gRPC. La adquisición de una licencia no otorga por sí sola permisos del sistema operativo ni accesos a bases de datos.

En modo de conexión real, el Runner inicia la comunicación hacia el servidor. En la presentación se levanta además una API de prueba dentro del mismo proceso, limitada a la dirección de loopback y a un puerto asignado por el sistema.

## Recorrido de una sesión

1. Windows inicia el servicio `MaximusRunner`. WinSW lee `MaximusRunner.xml` y abre el proceso Java desde la carpeta privada del producto.
2. En modo conectado, `RunnerApplication` detecta `--service` y utiliza `RunnerServiceConfigLoader`. La opción `--check-config` termina tras validar archivos, sin pedir datos ni abrir la red. El modo manual sigue utilizando `RunnerConfigLoader` y su almacén del sistema.
3. `RunnerService` construye una instancia de `SessionManager` y otra de `RunnerLifecycle`. El transporte concreto se crea por intento en una fábrica de `GrpcSession`. El contrato Java para el transporte es `RunnerConnection`.
4. `RunnerLifecycle` transita de PROVISIONED a DISCONNECTED, luego a AUTHENTICATING, AUTHENTICATED y HANDSHAKING. Envía la credencial, solicita el handshake y responde al desafío con la prueba HMAC. Una respuesta aceptada habilita ACTIVE.
5. `SessionManager` envía READY, heartbeat y métricas de salud. Delega las órdenes a `CommandEngine`. El motor puede ejecutar cuatro trabajos en paralelo con la configuración inicial y admite una cola de 32. La cola y el historial pertenecen a la sesión.
6. `ConnectorRegistry` identifica el ejecutor según el tipo de operación y el mensaje Protobuf. Los resultados regresan por la conexión de esa sesión. Un resultado final de otra sesión no se reenvía automáticamente.
7. Al caer el canal, el ciclo de vida cancela la sesión y programa un nuevo intento. Al detener el proceso, el hook de la JVM solicita el cierre. WinSW tiene un tiempo límite de 30 segundos para la parada. Una interrupción puede dejar trabajo externo parcial. Antes de reiniciar en un cliente real hay que considerar las operaciones en curso y su idempotencia.

## Tres conceptos distintos

| Componente | Ubicación | Responsabilidad |
|---|---|---|
| Servicio de Windows | Configuración de Windows y WinSW | Inicio automático, parada y supervisión del proceso |
| Clase Java `RunnerService` | `application` | Componer la sesión Java y ofrecer `start()` y `shutdown()` |
| Servicio gRPC `RunnerService.Connect` | `runner.proto` | Intercambio bidireccional entre el Runner y Externos API |

Un servicio puede estar en ejecución mientras el Runner se reconecta. ACTIVE indica que la API aceptó la sesión. Un comando de prueba con resultado SUCCEEDED permite verificar un paso adicional.

## Separación de la demo

El instalador elige uno de dos descriptores generados desde `packaging/windows/MaximusRunner.xml.in`. Ambos comparten la cuenta, el directorio de datos, el runtime y las reglas de supervisión.

- En demostración, `demo.jar` aporta la clase `LocalDemo`. Genera identificador, credencial y clave efímeros. El servidor de prueba inicia un stream real, comprueba la respuesta al desafío y pide exclusivamente `runner.ping`. La confirmación requiere un resultado final correcto con `alive=true`. El cliente usa `RunnerApplication.start` y los componentes normales.
- En conexión real, el instalador únicamente copia el JAR del Runner y los componentes de operación. El ejecutable de Java recibe `--service` y la ruta del archivo de configuración. No recibe la clave ni la credencial en la línea de comandos.

El servidor de demostración comparte el código de firma con el cliente. La prueba confirma el circuito local. La interoperabilidad final requiere el servidor real del equipo.

## Carpetas y cuenta de servicio

| Ruta | Uso |
|---|---|
| `%ProgramFiles%\Maximus Runner Client` | Binarios, runtime privado, configuración de WinSW, desinstalador y diagnóstico |
| `%ProgramData%\MaximusRunner\config` | Configuración y perfiles de conexión en lectura para el servicio |
| `%ProgramData%\MaximusRunner\work` | Espacio de trabajo de los conectores |
| `%ProgramData%\MaximusRunner\logs` | Registros del Runner y de WinSW |
| `%ProgramData%\MaximusRunner\tmp` | Temporales de Java |

El instalador pide elevación y configura la ejecución bajo `NT AUTHORITY\LocalService`. Habilita el SID propio de `NT SERVICE\MaximusRunner` y lo usa para dar lectura a los datos y modificación en logs, work y tmp. SYSTEM y Administradores conservan control total. No se solicita una cuenta de administrador para ejecutar el trabajo del Runner.

El servicio no comparte automáticamente los recursos del escritorio del instalador. Debe planificarse el acceso a carpetas compartidas, autenticación integrada, redes y permisos SQL con TI. No se configura un usuario de dominio, una unidad de red o un firewall durante la instalación.

## Configuración de laboratorio

Una configuración posible para una API sin TLS en el mismo equipo tiene esta forma. El ID es ilustrativo. Debe sustituirse por uno registrado en la API.

```properties
host=127.0.0.1
port=9090
runner-id=00000000-0000-4000-8000-000000000001
tls=false
credential-file=credential.txt
key-file=hmac.key
```

Cada archivo de secreto contiene una línea. La clave HMAC utiliza Base64 y debe representar al menos 32 bytes. Se admite UTF-8 y el UTF-16LE con BOM que escribe el instalador. Las rutas relativas se resuelven a partir de `runner.properties`. La contraseña de una base de datos y la clave de autenticación del Runner son datos separados.

El modo de servicio utiliza TLS por defecto y admite desactivarlo únicamente para 127.0.0.1 o ::1. El certificado debe ser válido para el servidor y reconocido por el runtime Java incluido. El modo manual conserva el transporte sin TLS de la versión anterior. Resérvalo para entornos controlados.

La carpeta de perfiles se indica mediante `RUNNER_CONNECTORS_FILE`. El instalador proporciona `connectors.json` con un espacio de trabajo relativo y un mapa vacío de conexiones. Algunos ejecutores, como archivos y HTTP con URL directa, pueden operar sin perfiles. Un mapa vacío no es una lista de denegación de comandos.

## Límites para un piloto

- Acordar con el cliente los tipos de comando permitidos, destinos de red, permisos mínimos y aislamiento por instalación antes de conectarlo a una red de negocio.
- Revisar la custodia y rotación de los secretos. Los archivos locales de esta versión tienen ACL y carecen de cifrado adicional. Los respaldos incluyen los secretos. El mismo identificador de servicio puede volver a obtener permisos sobre respaldos anteriores. Guardarlos en un lugar administrado por TI.
- No hay actualización automática ni migración de conexiones durante la reinstalación. El asistente evita sobrescrituras y conserva los datos cuando se desinstala.
- La verificación de salud de bases de datos en `DatabaseHealthCollector` sigue pendiente. Es distinta de la ejecución de consultas por el conector de bases de datos.

## Diferencias respecto de main_2

| Pieza | Cambio y propósito |
|---|---|
| `pom.xml` | Dependencias de conectores y pruebas. Se unifica la generación Protobuf en un plugin que también resuelve los imports de Google. Siguen presentes los perfiles por sistema. |
| `RunnerApplication` | Selección de configuración y entrada común para el ciclo de vida. |
| `RunnerServiceConfigLoader` | Clase de configuración adaptada de la propuesta de septiembre. Valida el modo desatendido, las rutas, los secretos y TLS. |
| `RunnerConfig` y `GrpcSession` | Selección de TLS en la conexión sin cambiar el protocolo. El constructor anterior se conserva. La representación de texto del registro omite los secretos. |
| `RunnerService` y `SessionManager` | Recuperan la composición de octubre que permite inyectar la configuración de los conectores. |
| `CommandEngine` | Recupera el control de cupos de octubre. Un trabajo cancelado que sigue ejecutándose conserva su cupo hasta salir, incluso si el controlador tarda en responder a la interrupción. |
| `packaging` | Contiene la instalación, la supervisión y la prueba de presentación, fuera del dominio de negocio. |

Los cuatro archivos Protobuf se mantienen intactos. Se excluyen los artefactos antiguos de `target` y `dependency-reduced-pom.xml`. Se mantiene el código de los conectores del RAR. Las pruebas recuperadas cubren los componentes que pueden ejercitarse localmente.

## Fuentes técnicas de referencia

- [WinSW 2.12.0](https://github.com/winsw/winsw/releases/tag/v2.12.0) y [esquema de configuración](https://github.com/winsw/winsw/blob/v2.12.0/doc/xmlConfigFile.md).
- [Cuenta LocalService](https://learn.microsoft.com/en-us/windows/win32/services/localservice-account) e [identificador de seguridad del servicio](https://learn.microsoft.com/en-us/windows/win32/api/winsvc/ns-winsvc-service_sid_info).
- [NSIS, instrucciones de instalación](https://nsis.sourceforge.io/Docs/Chapter4.html).
