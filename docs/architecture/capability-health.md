# Salud operativa

Insto usa `CapabilityHealthEngine` para reunir evidencia de preparación, pruebas y operaciones reales. Los identificadores de operaciones remotas provienen de `InstinctCapabilities`. El reconocimiento determinista se registra en `LocalIntentRegistry`, con las operaciones de diagnóstico excluidas de las decisiones remotas. `InstinctReadiness`, los adaptadores Android, el diario, `GeminiDiagnostics` y los circuit breakers conservan sus responsabilidades.

## Evidencia y alcance

| Fuente | Qué establece |
| --- | --- |
| Permisos, servicios, configuración local | Preparación y restricciones visibles del sistema. |
| Resultados y verificadores de ejecución | Resultado observado, entrega a otra aplicación, fallo documentado o efecto incierto. |
| Gemini, Groq y transcripción | Disponibilidad observada. HTTP 429 es límite de frecuencia. La cuota se informa cuando el código del proveedor la identifica. |
| Buzón, push y diario de Instinct | Recepción, validación, entrega y estados del registro. La latencia hasta el despacho proviene del diario existente. |
| Omniremote | El catálogo establece acceso al contrato local. Leer estado confirma que un destino respondió. Aplicar un cambio requiere la ruta normal y su verificador. |
| WhatsApp y captura de pantalla | Paquete de WhatsApp instalado para la variante elegida, contacto de Instinct configurado, Accesibilidad habilitada y conectada para el envío automático y, desde Android 11, la captura de la pill con su ajuste y su permiso. Sólo un envío real confirma que WhatsApp aceptó el mensaje. |
| Vosk y micrófono | Archivos requeridos, carga nativa y captura de señal se comprueban por separado. El marcador de Vosk corresponde al hash del ZIP original. La lista de archivos y la carga nativa detectan un modelo descomprimido incompleto o ilegible. La prueba de carga usa la instancia compartida (`LocalSpeechModel`), nunca una segunda copia. |
| Transcripción local de respaldo | `voice.local_transcription` (antes `voice.vosk_diagnostics`; la evidencia guardada con el id viejo se lee con el nuevo) registra cada transcripción de Vosk y sus fallas (modelo, carga, sin texto, plazo). `ai.transcription` sigue registrando la falla de Groq aunque Vosk salve el pedido; si Groq no se llamó (sin red, circuito abierto) no se registra falla de proveedor. Ver [transcripción de respaldo](../TRANSCRIPCION-RESPALDO.md). |

Los códigos distinguen hechos observados de causas probables. Por ejemplo, una llamada que agota su plazo informa el timeout y deja sin confirmar la causa. Una entrega mediante `Intent` queda con limitaciones hasta que haya evidencia de su efecto. Los fallos del asistente conservan una referencia opaca derivada de la sesión existente. El último fallo local muestra la etapa observada. Para una orden de Instinct, la consulta reutiliza su registro y distingue fallos previos al despacho de resultados que quedaron inciertos.

## Ejecución y recuperación

- El diagnóstico general ejecuta hasta cuatro comprobaciones simultáneas durante 30 segundos. Cada sonda tiene su propio plazo. Solicitudes coincidentes comparten el trabajo y el último consumidor puede cancelarlo.
- Las sondas generales leen estado, configuración o catálogos. La captura breve del micrófono, la carga nativa de Vosk y la lectura bajo demanda de un destino requieren un toque de autorización. Las capacidades con efectos externos se verifican mediante sus ejecuciones normales.
- La recuperación de Omniremote descarta el catálogo local y vuelve a negociar una sesión temporal. La recuperación de Instinct rearma el trabajo autorizado del buzón o vuelve a intentar publicar su catálogo. Dos intentos por incidente y un intervalo mínimo persistente limitan los reintentos. La recuperación se verifica mediante evidencia nueva. Las órdenes cuyo efecto quedó incierto siguen el flujo de reconciliación existente.
- Las observaciones se escriben atómicamente en `noBackupFilesDir`. Se conservan hasta 64 eventos, 40 incidentes correlacionados y 32 muestras de latencia por capacidad, además del historial por ventanas. La vigencia se evalúa al leer y se invalida por arranque, cambios de red, paquetes, micrófono y configuración observada. No se agrega trabajo periódico. Los fallos repetidos pueden consolidar comprobaciones relacionadas.
- El informe contiene identificadores del catálogo, tiempos, métricas y códigos. `summary.issues` agrupa los avisos vigentes de permisos de calendario y `summary.device_limits` enumera las capacidades sin soporte. `capabilities` conserva el detalle por capacidad. Los permisos detectados en comprobaciones previas aparecen como avisos vigentes. El historial conserva los fallos de órdenes y los resultados de recuperación. Los nombres de dispositivos, destinos, claves, transcripciones, líneas de órdenes y resultados privados quedan fuera del informe.

## De la evidencia a la conclusión (1.103.0)

`HealthState` y `HealthCode` siguen siendo el motivo de la última observación y el vocabulario del protocolo (`wire()`, sin
cambios). La conclusión es `HealthAssessment.of`, una función pura que usan la pantalla, la insignia, Ajustes, la voz y el
informe. Orden de decisión:

1. Desactivada por la persona o no compatible.
2. Bloqueada por un permiso, una configuración o una credencial.
3. Sus ejecuciones: 3 fallos seguidos es `FAILING`, 2 es `DEGRADED`, 1 queda como aislado (salvo credencial rechazada, cuota
   agotada, modelo o versión inexistente, que no se arreglan repitiendo). Vale 7 días; después es `STALE`, aunque la
   comprobación previa esté vigente y bien (1.103.1). Solo un problema actual encontrado después por una comprobación
   se informa en su lugar.
4. Más de la mitad de fallos en 24 horas, con 6 usos o más: `DEGRADED`.
5. Recién ahí, la comprobación previa: `VERIFIED`, `AVAILABLE`, `STALE` (hubo evidencia y venció) o `UNKNOWN` (nunca hubo).

Una racha **heredada** (1.103.1) viene entera de antes de 1.103.0: no tiene `streakSince` ni ejecuciones en el historial
por versión. Es `STALE`, nunca `FAILING` ni `DEGRADED`, y el primer uso con resultado empieza de cero. Los totales
históricos no cambian. Si 1.103.0 siguió contando sobre una racha heredada, al leer el archivo quedan solo los fallos que
registró el historial por versión.

Una comprobación previa se guarda aparte (`preflight`) y no reemplaza una racha de fallos ni cierra el incidente que abrió
una ejecución. Una entrega (`HANDOFF`) tampoco desmiente un efecto que faltó (`NO_RESULT`).

| Pieza | Responsabilidad |
| --- | --- |
| `HealthOutcome` (`HealthMetrics.kt`) | Cómo cuenta cada código. Un rechazo por contenido es una respuesta; bloqueadas, omitidas, canceladas y reemplazadas no se ejecutaron. Solo los fallos entran en `failures`. |
| `HealthHistory` | Cubos de 15 minutos (2 h), 1 hora (25 h) y 1 día (7 días), hasta 48 por capacidad, y las últimas 4 versiones. Se actualiza al registrar; no hay trabajo periódico. |
| `HealthStats` | Conteos e histograma de latencia (pasos de 20 %, solo respuestas). Tasas desde 5 casos, p50 desde 5, p95 desde 20, p99 desde 100. |
| `HealthChange` | Cambio entre dos versiones: 10 casos por lado, 10 puntos de diferencia y z ≥ 1,96; o p95 1,5 veces mayor y 200 ms más. |
| `HealthEpisode` (`HealthEpisodes.kt`) | Un incidente por causa: misma referencia de pedido, o misma causa dentro de 5 minutos. Se cierra cuando se recuperan sus componentes. Hasta 40. Un timeout queda «sin determinar». |
| `HealthCalls` | Llamadas HTTP reales a la IA por función, proveedor y modelo, desde `GeminiTransport` y la cadena de transcripción. Hasta 48 series. |
| `HealthJourneys` | Recorrido de los últimos 30 pedidos, en memoria: transcripción, lecturas, router, ejecución y verificación, con la referencia que comparten con `AiCallLedger`. |

`capability-health.json` pasa a `schema: 2`. Un archivo anterior se lee igual: conserva sus totales y su racha de fallos, y
los campos nuevos empiezan vacíos. Si se acerca a los 512.000 bytes que admite la lectura, se guardan las versiones y se
omiten las ventanas.

### Informe, esquema 2

`version: 1` y todos sus campos siguen igual. Se agregan `schema_version`, `app`, `windows_ms`, `correlated_incidents`, `ai` y,
en `summary`, estado, texto, gravedad, fallas aisladas, recuperadas, pendientes, regresiones, mejoras y recomendaciones. Cada
capacidad suma `assessment` (estado, motivo, fuente, fecha, dimensiones y por qué no se verificó) y `metrics`. Los totales
históricos anteriores a 1.103.0 incluyen omisiones y bloqueos como fallos (`historical_scope`).

### Qué no se prueba solo

`HealthSafety.reason` da el motivo: reproducir, enviar un mensaje, cambiar un dispositivo, el calendario, las alarmas, la
accesibilidad o consumir cuota. Esas funciones se verifican con el próximo uso o con una prueba activa autorizada.
`HealthSafety.pending` arma el texto completo de lo pendiente (nunca usada, usada sin confirmar, funcionó y venció, o falló)
para la pantalla, la voz y `not_verified_because`.

## Instinct y proveedores

El protocolo v8 agrega `salud` y `salud_destinos` en las capacidades del catálogo vivo y `salud_operativa` para el canal y los servicios autorizados. Los campos tradicionales mantienen su significado. Se publica por el trabajo existente, agrupando transiciones. Desde 1.103.1, `HealthDiagnostic.publicationKey` define qué cuenta como cambio, para el disparo (`HealthCatalogUpdates`) y para el hash del catálogo: permiso o configuración perdidos o recuperados, y el problema, la limitación o el apagado de una función. No cuentan las fechas, el vencimiento, el paso entre verificada y disponible ni un corte pasajero del canal con el agente. Perder algo se publica sin esperar la ventana de agrupación. El JSON lleva `comprobada_en` y `vigente_hasta` del momento de publicar. El cliente calcula la antigüedad a partir de `comprobada_en` y deja de usar una prueba después de `vigente_hasta`. La consulta `#insto ver salud operativa` requiere el buzón firmado y usa los acuses configurados.

Un proveedor integra sus comprobaciones implementando `CapabilityHealthContributor`. Sus sondas devuelven códigos y fuentes tipadas y registran el efecto requerido. En Omniremote, la identidad del paquete y la autorización de Insto corresponden al servicio Binder explícito. La autorización observada proviene del proveedor. Insto observa que el paquete está instalado y qué contrato responde. La comprobación no busca una huella independiente del certificado de Omniremote. La identidad de un televisor o computadora se vincula al destino ya autorizado de ese catálogo.

## Verificación física

En Android 15 y 16 queda por comprobar el micrófono durante grabaciones concurrentes, Vosk con audio real, voces TTS offline, alarmas y temporizadores reales, activaciones de hardware, comportamiento con bloqueo y Doze, accesos directos de apps instaladas, push de Instinct y Omniremote firmado contra televisores y computadoras. El pipeline sin red requiere el modelo Vosk de español instalado y el interruptor de la transcripción de respaldo; su protocolo de pruebas está en [`TRANSCRIPCION-RESPALDO.md`](../TRANSCRIPCION-RESPALDO.md). Shizuku sólo corresponde si se integra un proveedor que lo requiera.

[Rendimiento del Centro de salud y Omniremote](health-omniremote-performance.md)
