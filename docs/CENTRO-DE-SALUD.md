# Centro de salud

Desde la 1.53.0, el Centro de salud es una pantalla propia. Se abre desde Ajustes › Mantenimiento, desde la insignia
de Inicio, desde un error del panel (`PanelFix.OpenSettings("health")`) o con la voz («abrí los ajustes de salud»).
Las órdenes de voz de `CapabilityHealthCommand` («¿Está funcionando todo?», «Intentá solucionar los problemas»)
responden sin abrirla.

## Qué muestra

1. **Resumen**: «Sin problemas activos», «Falta verificar con el uso» o «N cosas para revisar», más los contadores (verificadas, disponibles, sin
   comprobar, apagadas por vos) y la hora de la última comprobación. Botones: **Arreglar lo que se pueda**,
   **Diagnóstico completo** y **Probar IA**.
2. **Para revisar**: los avisos vigentes agrupados por área (`HealthArea`). Cada uno tiene su botón de arreglo y
   «Comprobar». Si la función tiene una prueba activa (`HealthCheck.verifies`), «Comprobar» corre esa prueba (con
   el aviso de lo que consume) y no el chequeo de solo lectura: un chequeo de clave o de permiso no puede desmentir
   una falla vista al usar la función, así que la dejaba en rojo aunque la función ya anduviera.
   Desde la 1.103.0 siguen, plegados y solo si hay algo: **Empeoró con la versión**, **Fallas aisladas** y **Se
   recuperaron**. Cómo se decide cada estado: [capability-health.md](architecture/capability-health.md).
   Desde la 1.103.1, las fallas de hace más de una semana y las de una versión anterior a la 1.103.0 no son avisos:
   figuran como «Evidencia desactualizada» y cuentan entre lo pendiente de verificar. «Todavía no se usó con un
   resultado observable» sale solo en lo que nunca se usó; lo demás dice que ya se usó y qué falta. El texto es el
   mismo en la pantalla, la voz y el informe (`HealthSafety.pending`).
3. **Desactivadas por vos** (plegado): funciones apagadas en Ajustes. No son avisos.
4. **Funciones** (plegado, por área): todo lo que funciona o todavía no se comprobó. Una fila «con limitaciones» que
   tiene arreglo (por ejemplo, la ubicación todo el tiempo) muestra su botón ahí.
5. **Límites del teléfono** (plegado): lo que este teléfono no ofrece.
6. **Laboratorio** (plegado, 1.59.0): probar una frase sin efectos, casos guardados, reproducción y exportación. Ver
   [LAB.md](LAB.md).
7. **Métricas y registros** (plegado): estabilidad, datos guardados, puntualidad, notificaciones en curso (el estado
   y, si están bloqueadas, el arreglo en una línea), pedidos que no entendió, uso de IA, contadores del router y de
   acuses, latencias, contadores locales, fuentes del clima, llamadas a la IA, historial de incidentes y
   exportación del informe técnico sanitizado. Desde la 1.59.0, los contadores «Acciones: …» de
   [ASSURANCE.md](ASSURANCE.md) y «Laboratorio: …». Desde la 1.80.0, «Responder WhatsApp: …» (servicio, función,
   cantidad de conversaciones, última revisión; nunca nombres) y «Dictado en vivo / por fragmentos: …» (p50/p90).
   Desde la 1.122.0, «Últimos dictados: …» (guardados, partes sin transcribir y perdidas; nunca su texto).

## Áreas

| Área | Ejemplos de comprobaciones |
|---|---|
| Activación y permisos | asistente predeterminado, preferencias del asistente (1.73.0), accesibilidad, notificaciones, No molestar, cámara, ubicación, batería |
| Voz y micrófono | micrófono, reconocimiento de Android, síntesis de voz, modelo de voz local (Vosk) |
| Inteligencia artificial | Gemini, clave de Groq, router local, frases aprendidas |
| WhatsApp y pantalla | WhatsApp instalado, envío automático (mensajes a personas), captura de pantalla para ChatGPT (desde 1.75.0 depende de que la app de ChatGPT esté instalada y acepte imágenes; antes, de Slack) |
| Agente | Slack (token, chat directo, último envío, última lectura, verificación de ida y vuelta desde 1.76.0), cola de envíos, mudanza (1.67.0), canal, buzón firmado, sondeo y su programación, timbre, catálogo, planes y rutinas |
| Reloj, alarmas y temporizadores | temporizadores y alarmas de Insto, reloj de Android, callar la alarma con la voz |
| Calendario | lectura, escritura y cada operación de eventos |
| Ajustes del teléfono | volumen, linterna, silencio, vibración, No molestar, modos temporales |
| Apps, música y servicios | abrir apps y enlaces, accesos directos, YouTube, Spotify, Google Routes, Rainbow Weather |
| Dispositivos de la casa | Omniremote y sus dispositivos |

«Reactivar la accesibilidad después del modo banco» (`system.banking_reactivation`, 1.100.0) es optativa: sin el permiso
`WRITE_SECURE_SETTINGS`, o con el interruptor apagado, figura como desactivada y no cuenta como aviso. Con el permiso pero
sin acceso de uso queda «con limitaciones» (solo funciona con un toque). El botón lleva a Ajustes › Modo banco. Ver
[MODO-BANCARIO.md](MODO-BANCARIO.md#reactivación-automática).

No hay comprobación de «superposición en pantalla»: Insto no declara `SYSTEM_ALERT_WINDOW` (por eso Android no lo
lista en «Mostrar sobre otras apps») y no lo necesita, porque la píldora flotante es una ventana de accesibilidad
(`TYPE_ACCESSIBILITY_OVERLAY`). Hasta la 1.99.2 se pedía igual y el aviso no se podía resolver.

`HealthCatalog` (`phone/HealthCatalog.kt`) decide el área y la etiqueta en castellano de cada capacidad del agente.
`HealthCatalogTest` comprueba que ninguna se muestre con su id interno.

## Arreglos

`HealthFixes.fixFor(id, code)` (`ui/HealthFixes.kt`) elige el botón. Es una función pura y la prueba
`HealthFixesTest`:

| Situación | Botón |
|---|---|
| Permiso de ejecución (micrófono, contactos, calendario, cámara, ubicación, notificaciones en Android 13+) | «Permitir …»: el diálogo de Android ahí mismo. Si Android ya no lo muestra, se abre la página de permisos de Insto |
| Acceso especial | La pantalla exacta: No molestar, alarmas exactas, accesibilidad, acceso a notificaciones, batería, pantalla completa, asistente |
| Clave de proveedor | La de Gemini o la de Groq, según el aviso |
| Sin conexión | Ajustes de red de Android |
| Falla pasajera con reparación registrada | «Reparar» |
| Desactivada por vos o configuración de Insto | La sección de Ajustes donde se activa o se configura |

### Lluvia inminente (1.118.0; una fuente y otra desde 1.119.0)

`NowcastStatus` (`phone/nowcast/NowcastStatus.kt`, puro) arma todo desde lo guardado; lo usan esta pantalla y Ajustes. `rainbow.key` ya no se da por
verificada con la clave: hace falta una respuesta de Rainbow de la última hora, dentro del horario, y poder notificar. Fuera de horario dice «En
pausa por horario» (`HealthCode.PAUSED`), que no es una falla. Lo que se pregunta a mano no cuenta: tiene su renglón (1.119.0).

Rainbow y el radar tienen cada uno su estado: última respuesta automática, próxima consulta, falla y motivo (1.119.0). Con Rainbow caído y el radar
con una respuesta de la última hora, el encabezado dice las dos cosas y aclara que el radar solo avisa con «Avisar también solo con el radar»
encendido. «Avisos sin entregar» cuenta los de las últimas 24 horas, con el motivo; «Descargas del radar», los cuadros y bytes de hoy y de ayer.

Del radar en uso (1.124.0): última imagen publicada y cuánto tardó en aparecer, última descarga, demora habitual, disponibilidad de los últimos días, fallas de hoy por tipo
(todavía no publicada, nunca publicada, sin conexión, sin respuesta a tiempo, error HTTP con su código, ilegible) y descargas omitidas con el motivo. La demora desde la
hora prevista sigue en su propio renglón.

De cada fuente, según lo medido en 7 días (1.125.0, `NowcastMeasure`): último intento y antigüedad del dato, último fallo con su causa y los seguidos, y cuántas veces respondió en 24 horas
y 7 días. «Respondió» y «con datos vigentes» se cuentan aparte. Lo omitido a propósito (horario, cupo, clave, sin cobertura) no es un intento. Lo que se pregunta a mano queda en
su renglón y no cambia los fallos del monitoreo. «Disparo, espera y trabajo» separa lo que tardó Android en entregar la alarma, la cola interna y la ejecución. Con más detalle y sin nombres van en el diagnóstico exportable de **Laboratorio › Lluvia** (`docs/LAB.md`).

El plegado «Lluvia inminente» muestra última y próxima consulta, demora real, ejecuciones e interrumpidas, antigüedad y precisión de la ubicación
(sin coordenadas), Rainbow, radar con su calidad y antigüedad, notificaciones y canal, consultas del día y del mes, último error, ritmo y las reglas
en sombra. Abrirlo no consulta nada. `HealthFixes.nowcast` da un botón a cada problema: clave, permiso, notificaciones de la app, canal, ubicación,
ubicación todo el tiempo y alarmas exactas. Desde la 1.122.0, también la categoría de «Avisar cuando esté por parar», si está encendido: no cambia el
estado de `rainbow.key`, porque los avisos de lluvia siguen funcionando. El informe exportado lleva el código de `rainbow.key` y, desde la 1.125.0, `rain_nowcast`: un resumen en edades y cantidades, sin claves, lugares ni nombres de radares.

Cuando la persona vuelve de otra pantalla, se comprueban otra vez las filas afectadas.

### Arreglar lo que se pueda

`CapabilityHealthRuntime.repairAll()`:

1. Comprueba todo lo que es solo lectura.
2. Devuelve el volumen de la alarma si una detención por voz lo dejó bajo y ya no hay escucha.
3. Corre cada reparación registrada, con el presupuesto del motor: solo para fallas pasajeras, como máximo dos
   intentos, con espera creciente entre uno y otro. Las reparaciones son:
   - `clock.insto`: vuelve a poner la alarma de un temporizador de Insto que Android perdió. Desde 1.54.0, un
     temporizador en marcha cuyo fin ya pasó también cuenta como no armado (Android conserva el `PendingIntent` después
     de disparar la alarma), y la misma reparación corre sola al arrancar la app si hay temporizadores en marcha o
     sonando.
   - `notifications.listener`: vuelve a enlazar el lector de notificaciones.
   - `instinct.poll_job`: rearma el sondeo del buzón.
   - `instinct.catalog`: republica el catálogo. Desde la 1.103.1, el aviso dice la causa de la última falla (red, límite
     de pedidos, servidor, respuesta inválida o credencial), con el mismo criterio que la bitácora.
4. Vuelve a comprobar y dice cuántas cosas reparó y cuántas necesitan a la persona.

Nunca abre pantallas ni concede nada por su cuenta. Tampoco toca los planificadores con efectos laterales:
`InstinctScheduler.rearm` marcaría como inciertas órdenes en curso, así que solo corre al arrancar.

## Pruebas de transcripción con Gemini

«Transcripción · Gemini Transcribe 1» y «Transcripción · Gemini Transcribe Live 1» solo leen la clave; su estado real
sale del uso (cada falla se anota aunque después otro motor transcriba). Para comprobarlos de verdad están
**«Probar Gemini Transcribe 1»** (`ai.transcription_gemini.test`) y **«Probar Gemini Transcribe Live 1»**
(`ai.transcription_gemini_live.test`), pruebas activas (`HealthEffect.RESOURCE`, hasta 30 s) que verifican esos
chequeos (`TranscriptionHealthProbe`):

- Mandan al modelo real, con la clave de Gemini, una frase corta de voz sintética («avisame en diez minutos», PCM
  mono de 16 kHz en `assets/health/transcription-sample.pcm`). Transcribe 1 la recibe codificada en AAC como una
  grabación del panel; Live, en frames de 20 ms con `activityStart`/`activityEnd`, como el micrófono.
- Cuenta que el modelo respondió, no lo que entendió: un texto o una respuesta vacía es «verificada». Solo fallan con
  un problema del proveedor (clave, cuota, modelo no disponible, red, demora). Live tiene 10 s para el texto
  definitivo, más que un pedido: se prueba que responda, no su latencia.
- No tocan los circuitos, los contadores ni los diagnósticos de transcripción; no guardan el audio ni el texto. Con
  Gemini apagado quedan como «desactivadas por vos».

## «Desactivada por vos»

`HealthCode.DISABLED` → `HealthState.OFF`. No es un problema (`isProblem == false`), no cuenta en la insignia de
Inicio ni en los avisos de voz, y en el protocolo de Instinct viaja como estado `OFF` (adición compatible). Lo usa el
helper `optional(enabled)` en las funciones opcionales:

- callar la alarma con la voz;
- el agente (Slack, cola, mudanza, canal, buzón, timbre, relé, catálogo, planes, rutinas);
- Gemini e interpretación con IA;
- captura de pantalla;
- frases y patrones aprendidos;
- ubicación en segundo plano sin lugares guardados;
- Rainbow Weather sin clave (`rainbow.key`, lluvia inminente);
- Google Routes y Spotify sin cuenta (con su reproducción y su sincronización, `spotify.playback` y `spotify.catalog`).

## Ajustes

- Las filas de Ajustes cuya función tiene un aviso muestran «Requiere atención» (`rememberHealthAttention()` y
  `HealthFixes.section`).
- Las palabras de búsqueda de cada sección salen solo de `SettingsIndex`. `SettingsIndexTest` comprueba que la
  pantalla no las repita.

## Preferencias del asistente (1.73.0)

`assistant.preferences` muestra qué sirve `AssistantPreferencesCache`: las preferencias guardadas (verificada), las
predeterminadas porque el archivo no se pudo leer antes de cargar nada, o las últimas válidas mientras una lectura
falla. Una falla no termina la observación: la caché vuelve a leer con espera creciente (0,5 s duplicándose hasta
30 s, solo mientras falla) y avisa aquí el primer fallo de cada racha y la recuperación, no cada reintento. Un
arranque espera las preferencias como mucho 3 s.

## Ids renombrados o quitados

`HealthStore.RENAMED` lee la evidencia guardada con un id viejo bajo el nuevo:

- `voice.vosk_diagnostics` → `voice.local_transcription` (1.35);
- `vosk.installed` → `vosk.files` (1.53).

Si el id nuevo también está guardado, se queda el registro nuevo.

Contadores locales quitados en 1.83.0, con la elección del agente antes de Gemini: `early_instinct.shown`,
`early_instinct.sent`, `early_instinct.replaced` y `early_instinct.local_run`. Los días guardados con esos ids dejan
de mostrarse. En su lugar están los del enrutamiento externo (`route.*` y `chatgpt.*`), descritos en
[`docs/metrics/external-routing.md`](metrics/external-routing.md).
