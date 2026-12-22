# Auditoría y saneamiento de Insto (2026-12)

La auditoría de `d054bea` (PR #259 a #263) propuso cinco etapas. El seguimiento iniciado con el PR #273
reorganiza el trabajo en siete PR independientes y secuenciales, cada uno desde `main` actualizado.
Cada etapa verifica la baseline, las pruebas, la compilación y lint antes de integrarse.

**Histórica.** Esta tabla es el plan original de cinco etapas, con el estado que tenía al abrirse el primer PR. Quedó
reemplazada por la secuencia de siete etapas de [Continuación desde el PR #273](#continuación-desde-el-pr-273); sus
«este PR» y «pendiente» ya no describen el estado actual.

| Etapa (plan original) | Tema | Estado al abrir el primer PR |
| --- | --- | --- |
| 1 | Prevención de regresiones: baseline del nivel informativo, triage, pruebas de la pill, benchmarks, promociones | antecedente |
| 2 | Robustez de la ejecución: `dispatchBackgroundAction()`, `ActionExecutionLedger`, `PanelHistory`, `ActionResources` | pendiente |
| 3 | Segundo plano: `BackgroundScope.kt`, `BackgroundWork.kt` y consumidores | pendiente |
| 4 | Persistencia: `DurableFiles.kt` y consumidores | pendiente |
| 5 | `MainViewModel` → `RequestRoutingCoordinator` | pendiente |

## Etapa 1

Detalle de la auditoría, la baseline y las pruebas nuevas: [`TESTING.md`](TESTING.md), «Baseline del nivel
informativo».

Medición de referencia (`PillPipelineBenchmarkTest`, una corrida en la nube de Claude Code, JVM 21 con Robolectric,
SDK 36; 5 de calentamiento y 30 medidas). Sirve para comparar commits en la misma máquina, no son latencias del
teléfono:

| Etapa medida | Mediana | p90 | Notas |
| --- | --- | --- | --- |
| `apertura` (ViewModel nuevo hasta grabar) | 6,8 ms | 9,9 ms | captura simulada |
| `interpretacion` (131 textos del corpus) | 30,6 ms | 38,1 ms | 66 locales; ~234 µs por texto |
| `ejecucion` (temporizador: iniciar y cancelar) | 2,3 ms | 3,6 ms | incluye la escritura del almacén |

### Riesgos y observaciones para las etapas siguientes

- **Etapa 2.** `dismissFloatingAssistant()` deja `mode = RECORDING` cuando se cierra grabando (solo `SENDING` vuelve a
  `IDLE`); la pill termina su ventana y no se ve, e Inicio usa `dismissHomeRequest()`, que sí lo limpia. Con la
  sesión compartida entre la pill e Inicio (1.63.0) conviene confirmar que ningún camino reabre ese estado.
- **Etapa 2.** El gancho de pruebas de `InstinctPlanEngine` ahora recibe la reserva; los demás ejecutores que reservan
  (`InstinctProposalCenter`, `ChainExecution`, `PanelUndo`) se revisan con el mismo criterio.
- **Etapa 3.** `ProactiveReceiver` corre su trabajo en un `Thread` propio por broadcast (fuera de `BackgroundWork`).
- **Baseline.** 39 fallas conocidas: 23 esperan el WhatsApp anterior a `AgentTransport` (1.67.0) y se convierten de a
  una; 10 por investigar; 2 de UI cambiada (a confirmar); 2 de entorno; 1 obsoleta (un alias nuevo de compartir);
  1 intermitente (`FloatingContextTest.replacingContextInvalidatesAnUnconfirmedCalendar`).

## Continuación desde el PR #273

El [PR #273](https://github.com/ravacholin/Insto/pull/273) completó la regularización inicial de CI. La secuencia
vigente tiene siete etapas. Cada una se verifica en un PR propio sobre el último `main`.

| Etapa | Trabajo |
| --- | --- |
| 1 | Integridad de CI, inventario de pruebas y medición de referencia |
| 2 | Migración de contratos de prueba a Slack, AgentTransport y Spotify |
| 3 | Fallas de seguridad, permisos, reinicio y avisos de la pill |
| 4 | Modelos de interfaz y ciclo de vida compartido |
| 5 | Ejecución, reservas, resultados, recuperación y persistencia |
| 6 | Enrutamiento, interpretación y derivación |
| 7 | Entregas, permisos y consolidación |

### Contratos actualizados en la etapa 2

- La pill del agente deja `autoSendHealth` vacío. Los casos de apertura manual comprueban que el texto se prepara,
  el borrador permanece en el panel y se producen cero entregas automáticas, incluso con evidencia incierta de un
  envío personal de WhatsApp. La salud del envío personal sigue cubierta en `AutoSendMetricsTest`.
- Los accesos al agente verifican el envío literal y la apertura del DM con `RecordingAgentTransport`. El selector
  de Android ofrece también «Entender con Insto» en texto e imágenes. El enlace compartido se entrega una vez y
  excluye su miniatura.
- El catálogo pasa por `DotOutbox` a `FakeSlack`. Los ejemplos están marcados y el parser puede validar sus acciones
  tras retirar la marca. Los acuses se envían al hilo correspondiente. El catálogo y los acuses excluyen las
  credenciales. La copia para el prompt conserva la dirección y el token de bitácora.
- El buzón se activa a partir del paquete de la notificación de Slack sin leer su contenido. Los casos v12
  cubren la repetición de un mensaje, una operación repetida en mensajes distintos y el reintento firmado por el
  buzón de una operación ya ejecutada por Slack.
- La continuación de música comprueba el comando resuelto para Spotify, su tarjeta en el panel y la ausencia de
  llamadas a Gemini y Groq. Se conserva el contexto entre aperturas hasta que el usuario lo cancela.

Las 107 pruebas seleccionadas pasaron en Cloud. Se retiraron 14 de las 20 entradas de la baseline. Siete clases
que comprueban privacidad, acceso al agente y ejecución única pasaron a `test`. El inventario espera 2.324 casos
en `test` y 430 en `advisory`. Los seis casos pendientes corresponden a avisos de la pill (2), reactivación
del respaldo (2), prohibiciones (1) y simulación de reinicio de un modo temporal (1).

Al revisar la reactivación se encontró que `InstinctReactivation.run` registra los permisos faltantes y continúa,
pero para activar «Recibir órdenes» consulta `fingerprint`, que devuelve `null` mientras la recepción está apagada.
La etapa 3 debe separar la comprobación de la identidad configurada de la autorización para recibir órdenes y
verificar los permisos especiales con un doble.

### Seguridad, recuperación y avisos en la etapa 3

| Recorrido | Casos de la baseline | Causa y cobertura de regresión |
| --- | ---: | --- |
| Avisos de la pill | 2 | A 320 × 360 dp el encabezado, el compositor y las sugerencias dejaban el contenido desplazable con altura cero. El estado y las sugerencias pasan al área desplazable con altura reducida y avisos activos. Las pruebas comprueban el control accesible de expansión y el toque real sobre el envío manual después de desplazar. |
| Prohibiciones | 1 | «No me molestes» podía llegar a interpretación y un alias del agente podía saltarse la revisión. La política local resuelve las prohibiciones, incluidas las que llegan por voz. Se comprueba que no cambie el volumen ni «No molestar» y que no salga ningún envío. Se conservan la orden afirmativa y la temporal. |
| Reactivación de respaldo | 2 | La recepción apagada impedía consultar su identidad. La reactivación explícita exige la configuración y el token de Slack, y registra la identidad local sin reasignar órdenes heredadas. Una prueba con el diagnóstico de permisos sustituido comprueba la nueva alta en UnifiedPush y la recurrencia única. También se verifican los pendientes al faltar el distribuidor o el token. |
| Reinicio de modo temporal | 1 | La prueba conservaba el indicador de arranque del proceso inicial. Dos estados de proceso sobre el mismo archivo simulan un reinicio y comprueban la restauración del volumen cuando corresponde y la conservación de un cambio manual. |

Al actualizar el PR #275 sobre `main` en `bfb828e` se incorporó el aislamiento de reservas del PR #277.
Esa corrección cubre el `REJECTED` intermitente de `PlatformActionExecutorTest` al ejecutar el ajuste de volumen
después de otras clases. La resolución del merge conserva el enrutamiento local de cálculos después del control
de prohibiciones.

Para la comprobación en dispositivo quedan el recorrido de TalkBack y el teclado con altura reducida, la restauración
en otro teléfono con permisos especiales y un distribuidor UnifiedPush instalado, y la expiración de un modo temporal
tras matar y volver a iniciar el proceso o reiniciar el teléfono. El benchmark de JVM/Robolectric no mide esos casos.

### Modelos y ciclo de vida compartido en la etapa 4

La etapa parte del merge `bbe7821` del PR #275. `MainViewModel.kt` pasa de 4.174 a 3.944 líneas. Los modelos de
grabación, integración, Inicio y pill conservan sus tipos y valores iniciales en `AssistantUiState.kt` y
`FloatingAssistantState.kt`.

- `FloatingSessionController` invalida la generación antes de cancelar la espera de la interfaz. El cierre de la pill y
  de Inicio limpia el modo, la transcripción y el nivel del micrófono. Al descartar audio se limpia también la opción
  de enviarlo al agente.
- Al pausar una grabación, la finalización retiene el audio para reintentar. La vuelta al panel durante ese intervalo
  sigue ofreciendo la grabación. El plazo de cinco segundos libera la interfaz. El archivo que llega tarde se elimina y
  un plazo vencido solo puede cancelar su propia generación.
- La captura reclama su sesión de micrófono antes de pasar al codificador. La finalización anterior puede terminar
  mientras ya existe otra captura. Cada una conserva su audio y su estado de captura. El dictado usa la misma operación.
- El botón del agente usa la espera de la sesión y el cierre común de entregas. Tras un cierre, la cola conserva el envío
  guardado y termina su intento. La respuesta tardía no cierra ni altera el siguiente pedido.
- Las pruebas cubren el traspaso y la recreación entre pill e Inicio, el cierre del dictado activo y la continuidad de
  acciones durables. La comprobación física pendiente incluye interrumpir el micrófono desde otra aplicación, volver
  mientras el codificador termina y repetir estos recorridos durante un cambio de superficie.

### Ejecución, reservas y persistencia en la etapa 5

La etapa parte de `c10d470`, el merge del #284. `ActionExecutionCoordinator` admite y completa un ticket por despacho.
Conecta el ejecutor y `ActionResources` con `PanelHistory`, `WorkflowRunner` y el verificador. `MainViewModel` abre la
ejecución de la sesión y presenta los resultados. `ActionResultFlow` lleva la atribución del resultado al pedido y
las decisiones de historial y corrección posteriores. El vínculo de una corrección usa el identificador del resultado
presentado o de su admisión durable.

- El registro previo al despacho conserva la identidad y la traza de la acción. Si el panel se cierra durante el
  intento, el proceso completa ese ticket y su fila sin llevar el resultado a otra sesión.
- Una excepción durante un intento o una lectura de verificación deja el efecto como incierto. La reserva se libera y
  un paso incierto requiere revisión antes de repetirlo o continuar la secuencia.
- `WorkflowStore` comparte el bloqueo por archivo y el commit atómico de `DurableFiles`. Un archivo dañado exige
  revisión. Restaurar un estado previo de la secuencia podría volver a habilitar un paso que ya se despachó. Abrir el
  panel sin un plan evita abrir un archivo inexistente y conserva la recuperación de los commits atómicos heredados.
- Un paso admitido por `WorkflowRunner.next()` reutiliza esa escritura cuando se despacha el mismo comando. Una
  sustitución sigue escribiéndose antes de ejecutar.
- `ProactiveReceiver` usa el fondo compartido para los broadcasts. Conserva el plazo de finalización de `goAsync()`.

### Enrutamiento e interpretación en la etapa 6

La etapa parte de `8231630`, el merge del #285. `MainViewModel.kt` pasa de 3.810 a 3.398 líneas. El inventario
determinista pasa de 2.806 a 2.811 casos y la baseline de `advisory` se mantiene vacía.

- `RequestRoutingCoordinator` reúne la revisión de seguridad, la rectificación, la clasificación local y la precedencia
  entre opciones, búsqueda, clima y contexto. Devuelve decisiones tipadas para la presentación, la interpretación
  o la consulta al agente. Texto y voz usan la misma clasificación de la invocación explícita del agente.
- `RequestContinuation` conserva el borrador y su aclaración en la sesión. Reutiliza el parser, la conversación
  local y la revisión semántica para contestar un turno sobre el mismo pedido.
- `PanelInterpreter` reutiliza `GeminiCoordinator`, las preferencias y el catálogo de accesos directos. Concentra
  las métricas y el aprendizaje que dependen de una interpretación, su revisión y el resultado posterior.
- `ContextPanel` resuelve y presenta las referencias. Las acciones obtenidas de una referencia pasan por la
  confirmación habitual. La sugerencia de acción local que acompaña la elección del agente sigue ligada a la
  generación de la sesión.
- Las respuestas internas, la enseñanza de frases y las repeticiones habladas conservan sus recorridos locales.
  El ViewModel coordina los cambios de interfaz y las confirmaciones y usa el ejecutor existente.

## Arreglos posteriores a la etapa 6

Sobre `2a03da1` (merge del #286), en 1.79.0:

- **A1. Léxico único de sí/no.** `phone/ReplyLexicon.kt` clasifica un turno normalizado como sí, no o ninguno.
  Acepta combinaciones cortas («sí, dale», «dale sí», «sí, mandalo», «no, dejalo») y devuelve null ante una mezcla o
  contenido nuevo («sí, pero a las 9»). Las respuestas a consultas, recordatorios, acciones y secuencias lo usan
  con sus particularidades: «guardalo» solo vale para recordatorios y «listo» nunca confirma una secuencia, solo la
  continúa. `cancelsWorkflow` usa el mismo «no» con algo pendiente. «Cancelar», «dejalo» y «olvidalo» solos siguen
  cancelando siempre.
- **A2. Pedidos nuevos con opciones abiertas.** `freshLead` ya no incluye «instinct». Suma «dot», el nombre visible
  del agente (leído de memoria, sin I/O) y los imperativos rioplatenses comunes, con y sin enclíticos. Un número o
  un ordinal sigue eligiendo una opción. «Para» solo cuenta como «pará» («pará la música»), no como preposición.
  `correctionLead` toma «a la/a las» solo con una hora o una franja del día. Una frase como «a la casa de mamá
  cómo llego» ya no edita un borrador abierto.
- **A3. Fin del turno en un solo lugar.** `correction()` es pura. `RequestRoutingCoordinator.closingTurn` envuelve
  cada turno del panel (texto y voz) y, en un `finally`, termina la última acción corregible salvo que el turno
  haya sido su corrección. Una acción ejecutada durante el turno queda como la nueva corregible. Un «mejor a las 9»
  posterior a una salida temprana ya no corrige una acción vieja. La ventana de tiempo y el vínculo con
  `historyId`, `leaseId` y `timerId` no cambian.

### Entregas, permisos y consolidación en la etapa 7

La etapa parte del merge del #286 y se actualizó sobre `40b81e6` para incorporar los PR #288 y #289. El ViewModel pasó de 4.059 líneas en la referencia `2f5b967`
a 2.192 en esta etapa. El inventario final es de 2.884 casos JVM y Robolectric. La baseline de `advisory` permanece vacía.

- `PanelDeliveryInput` usa las mismas decisiones para un texto escrito y un texto proveniente de voz.
  `VoiceRequestProcessor` prepara y finaliza su captura. `PanelCapture` coordina el micrófono, su forma de onda,
  las pausas y las pistas locales de Gemini Live con `FloatingSessionController`.
- `InstinctChatPanel` entrega texto, transcripciones, audio y archivos mediante `AgentTransport`. El outbox conserva
  sus entregas una vez recibidas. `ScreenshotAttachments` cede las capturas directamente a ChatGPT, valida la sesión
  antes de abrir el destino y elimina sus archivos temporales si el usuario interrumpe la preparación.
- `PanelActionPrompts` liga a una generación la acción pendiente de permisos y la elección de contacto o aplicación.
  `PanelConfirmations` conserva el borrador de consulta y la validación de su fuente. Una respuesta tardía queda
  invalidada al cerrar el pedido. La edición y captura explícitas pueden continuar una elección pendiente.
- `PendingRequestsPanel` permite reclamar un pedido guardado una vez. Si la sesión se invalida al copiar el audio,
  conserva el pedido. Si el cierre ocurre después de reclamarlo y antes de iniciarlo, restaura su identidad y contenido.
- `PanelWorkflows` presenta el estado del registro durable y conserva la revisión de un paso incierto.
  `PanelTranscription` configura Gemini Live, Gemini Transcribe 1, Groq y Vosk para la pill y el orb sin duplicar la cadena.
  `HomePanel` conserva el ciclo de vida del orb y el estado de Inicio.
- `PanelDictationDelivery` conserva los destinos del dictado de los PR #288 y #289. El texto y el destinatario
  pendientes pasan por la confirmación de WhatsApp personal. El dictado al agente reutiliza `InstinctChatPanel`.

La instrumentación de Android y la medición del recorrido con micrófono, permisos del sistema, ChatGPT y Slack
requieren un dispositivo. Las instrucciones administrativas para exigir los tres resultados en GitHub están
documentadas en [protección de main](ANDROID-CI.md#protección-de-main).

## Consolidación desde el PR #300 (`c957ae4`)

Pedido: auditoría de punta a punta en siete etapas, sobre `c957ae4`. `main` no cambió desde esa referencia. Trabajo en
el PR #301. Este apartado distingue lo **implementado y comprobado**, lo **auditado sin cambios** y lo **pendiente**.

### Diagnóstico inicial y causa raíz de las regresiones (etapa 1)

| PR | `test` | `advisory` | Fallas nuevas |
| --- | --- | --- | --- |
| #298 (`1ce9fbb`) | verde | rojo | 11 |
| #299 (`ab8ed80`) | verde | rojo | 8 |
| #300 (`255c63f`) | verde | rojo | 18 |

Las clases: `FloatingEverydayRoutingTest`, `FloatingHybridRoutingTest`, `FloatingPhoneRoutingTest`,
`FloatingScreenshotFlowTest` y `NativePhoneActionLifecycleTest` (cronómetro, volumen, contactos, permisos, linterna,
navegación, audio conservado, captura descartada, entrega de reloj). El conjunto varía entre corridas y en local
fallaron 12 de 37 con otro subconjunto: es una carrera, no contratos obsoletos.

**Causa común.** Cada `store.data.first()` de `LearnedPhraseStore` pasa por el scope de IO propio de DataStore (un
salto de hilo real, también con el valor ya cargado). #298 agregó `lookupCorrection` al camino de todo pedido; #300
lo adelantó con `hasCorrection()` a antes de cuentas, catálogo, notas, recordatorios y clima, y la misma corrección se
volvía a buscar en `corrected()`. En producción el panel esperaba otro hilo en cada pedido; en las pruebas con
`StandardTestDispatcher`, `advanceUntilIdle()` volvía antes de esa continuación y el pedido quedaba en `SENDING`, sin
completar la acción ni consumir el resultado. Es un defecto de producción (dependencia de un hilo de IO en el camino
crítico), no de la infraestructura de pruebas: se corrigió el código y ninguna prueba cambió su expectativa.

**CI.** `main` no tiene reglas (`gh api repos/ravacholin/Insto/rules/branches/main` → `[]`); los tres PR se fusionaron
y se publicaron como release firmado con `advisory` en rojo. Un APK que compila no es una versión validada.

### Cambios implementados y comprobados

| Etapa | Cambio | Comprobación |
| --- | --- | --- |
| 1 | `LearnedPhraseStore` lee el último valor conocido de su DataStore, compartido por todas sus instancias y reemplazado al terminar cada escritura (`commit`), con tickets ordenados para que una escritura vieja no pise una nueva ni una lectura pise una escritura. Solo un arranque en frío lee DataStore. | Las 5 clases (37 casos): 12 fallas antes, 0 después, en dos corridas locales y en CI. `LearnedPhraseStoreTest` cubre dos instancias, respaldo restaurado, fusionado y borrado. |
| 1 | Job `gate` en **Android release firmado** (`scripts/release-gate.sh`): exige checks, test y advisory en `success` para el PR que produjo el commit o una corrida manual sobre él. | Contra el repo real: bloquea `c957ae4`, deja pasar `0ee76fb`. `scripts/test-release-gate.sh` (8 casos) en `checks`. |
| 1 | Las 5 clases que se rompieron pasan de `advisory` a `test` (`test-tiers.txt`). | Verdes en el PR #301 antes de promoverlas. |
| 2 | Una búsqueda de corrección por turno: `routeTurn` la resuelve (`GeminiCoordinator.correctionFor`) y la interpretación aplica esa respuesta (`InterpretationRequest.resolvedCorrection`, atada al texto). | `CorrectionPrecedenceTest`: una búsqueda, la misma respuesta, otro texto busca la suya. |
| 4 | `NowStripSources.reading` lee solo las fuentes pedidas: el seguimiento de Slack solo para «¿qué tengo puesto?», las notificaciones en curso solo reloj, modos y escenas (antes leían también pendientes, recordatorios, outbox y Slack en cada pasada), los ejemplos de la pill solo el reloj. | `NowStripSourcesScopeTest`, `NowStripSlackHiddenTest`, `LiveUpdate*Test`. |
| 6 | `OmniremoteAliases.save`: un alias bajo un id que Omniremote ya no lista (dispositivo borrado y agregado de nuevo, el caso de la iMac) ya no bloquea; el rechazo nombra al dispositivo que lo tiene; con el archivo ilegible, guardar falla en vez de borrar los alias de los demás. | `OmniremoteAliasesTest` (4 casos), `OmniremoteLocalProviderTest`. |

### Medición (`PillPipelineBenchmarkTest`)

Nube de Claude Code, JVM 21 con Robolectric (SDK 36), 5 de calentamiento y 30 medidas; `correccion` mide 1.200
búsquedas sobre un DataStore real en archivo con 40 correcciones (etapa nueva del benchmark). Dos corridas por
commit, en secuencia, en la misma máquina:

| Etapa | `c957ae4` mediana / p90 | este PR mediana / p90 |
| --- | --- | --- |
| `apertura` | 8,2–8,9 / 11,1–14,2 ms | 8,3 / 12,4–13,2 ms |
| `interpretacion` (parser, sin cambios) | 28,5–38,5 / 40,7–56,3 ms | 32,7–40,0 / 48,0–62,0 ms |
| `ejecucion` | 3,9–4,4 / 4,8–6,2 ms | 3,6–4,3 / 4,8–5,8 ms |
| `correccion` | 0,11–0,20 / 0,20–0,39 ms | 0,11–0,12 / 0,25–0,28 ms |

Lectura honesta: el parser no cambió y varió ±30 % entre corridas, así que estas cifras no muestran una diferencia de
latencia. En una JVM ociosa el salto de hilo cuesta décimas de milisegundo; lo que se eliminó es la dependencia del
hilo de IO de DataStore en el camino crítico (relevante con el teléfono cargado) y el no determinismo. Los objetivos
del pedido (apertura caliente < 150 ms, interpretación local < 50 ms, corrección < 30 ms) **no se midieron en un
teléfono**: las cifras de arriba son JVM y no se comparan con dispositivos.

### Auditado sin cambios

- `dismissFloatingAssistant()` ya no deja `RECORDING` al cerrar (`afterClose`): el riesgo anotado en la etapa 1
  original está resuelto.
- Omniremote, ejecución de órdenes: distingue `SENT`, `VERIFIED` y `UNCERTAIN`, no repite órdenes, verifica el estado
  después con `GET_STATE` y recupera por id de ejecución. «El primer comando no responde y el segundo sí» depende del
  canal de control y del dispositivo dormido: sin hardware no se pudo atribuir a Insto, y no se cambió nada a ciegas.

### Pendiente (no implementado en este PR)

Las etapas 3 (contrato único de estados y proyección de Actividad), 4.1–4.3 y 4.5 (reducción de `MainViewModel`,
recomposiciones, apertura de la pill, Carbon), 5 (audio y desgrabador), 6.1–6.5 y 6.7 (contrato común de resultados,
ChatGPT, Dot/Slack, WhatsApp, Spotify, capacidades locales) y 7 (arranque, persistencia, código muerto, laboratorio,
Centro de salud) **no se auditaron a fondo ni se modificaron**. Cada una pide su PR sobre el `main` que resulte de
este. Riesgos que quedan:

- Un pedido en el primer instante de un arranque en frío todavía lee DataStore una vez (correcto, pero espera IO).
- La puerta del release no impide fusionar: sigue faltando la regla de `main` (ver
  [protección de main](ANDROID-CI.md#protección-de-main)), que solo puede configurar el dueño.

### Validación manual en un teléfono

1. **Corrección inmediata.** En Ajustes › Aprendizaje, enseñá «¿cuánto falta para que suene?» → Temporizador; sin cerrar
   nada, decilo en la pill: tiene que responder el temporizador, sin IA. Borrala y repetilo: ya no se aplica.
2. **Respaldo.** Restaurá un respaldo con frases enseñadas y probá una en la pill enseguida.
3. **Alias de la iMac.** En Omniremote borrá y volvé a agregar la iMac; en Ajustes › Omniremote tocá «Comprobar
   conexión» y guardá su alias anterior: se tiene que guardar. Con otro dispositivo que ya lo tenga, el aviso lo nombra.
4. **Primer comando de Omniremote.** Con la TV o la iMac dormidas, «encendé la tele»: anotá si la pill dice «enviada»
   o «incierta», si la TV enciende y cuánto tarda, y si un segundo intento era necesario. Con eso se puede atribuir la
   causa al canal de control o a Wake-on-LAN.
5. **Notificaciones en curso.** Con un temporizador, un modo y un pedido pendiente: la notificación muestra el
   temporizador y «+N en curso» cuenta solo lo temporal, como antes.

## Etapa 3 de la consolidación: una lectura fallida no borra lo guardado

**Diagnóstico.** `DurableFiles.readOrSetAside` distingue dos fallas: un archivo **dañado** se aparta (`.ilegible-…`) y
se recupera de `.anterior`; un archivo que **no se pudo leer** (error de E/S, no de contenido) devuelve «vacío» sin
apartar nada. Para mostrar, eso es correcto. Pero varios almacenes usaban esa misma lectura antes de escribir
(leer-modificar-escribir): con una lectura fallida, la escritura guardaba solo el cambio y perdía el resto. En el outbox
de Dot y en los pedidos en espera, además, el barrido de archivos borraba los adjuntos y audios de los demás envíos.
`RoutedRequests` (Actividad) ni siquiera validaba el JSON al leer: un archivo dañado no se apartaba ni se recuperaba.

**Cambio.** Una sola primitiva nueva, `DurableFiles.readForUpdate`: igual que `readOrSetAside` para un archivo ausente o
dañado, pero un error de lectura **lanza**, como ya lanzaba una escritura fallida. La usan solo las lecturas que se
escriben a continuación. Los llamadores ya manejaban la excepción de la escritura; donde no (archivar un pedido de Dot,
tocar una lista), ahora se informa el error en vez de cerrar la app.

| Almacén | Antes, con una lectura fallida | Ahora |
| --- | --- | --- |
| `RoutedRequests` (Actividad) | guardaba solo el cambio; un archivo dañado no se apartaba | el cambio no se escribe (`SwallowedFailures`); el dañado se aparta y vuelve de `.anterior` |
| `DotOutbox` | guardaba solo el envío nuevo y borraba los adjuntos de los demás | el envío nuevo se rechaza (`null`, como con la cola llena); los demás y sus archivos quedan |
| `PendingRequestStore` | `list()` barría todos los audios; `add`/`keepSend`/`restoreForRun` dejaban solo el nuevo | `list()` no escribe ni barre; las altas devuelven `null`/`false` |
| `InstinctScheduleStore.add` | guardaba solo la orden nueva | la alta falla (`InstinctScheduler` ya la trataba como no programada) |
| Notas, contactos, alias y catálogo de música, seguimiento de Dot, reglas activadas y rechazos | guardaban solo el cambio | el cambio falla; lo guardado queda |

Las lecturas que solo muestran (y las bajas, que con «vacío» no hacían nada) no cambian.

**Comprobado** (`scripts/test.sh`, local): `RoutedRequestsDurabilityTest` (nueva, JVM), un caso nuevo en
`PendingRequestStoreTest`, `DotSlackPersistenceFlowTest` y `DurableFilesTest` (dos), más las clases vecinas
(`RoutedRequestIntegrityTest`, `RouteContinuityTest`, `DotOutboxSenderTest`, `DotRecoveryTest`, `InstinctScheduleTest`,
`DotRequestTrackingTest`, `MusicMemoryTest`, `AiLearnPolicyTest`, `ContactMemoryTest`, `NotesUndoTest`, `DotSlackTest`) y
`changed`: todas pasan. La falla de lectura se simula con un directorio en lugar del archivo (existe, pero no se puede
leer); en un teléfono es un error de E/S poco frecuente, que no se pudo provocar en un dispositivo real.

**Auditado sin cambios en esta etapa:** `ActionExecutionLedger` y `SessionLifecycle` (ejecución única y cancelación)
ya cubren resultados tardíos con generación y reserva; `CrashLog`, `Punctuality` y `SwallowedFailures` siguen con
`readOrSetAside` antes de escribir: son registros de diagnóstico, y perder su historia ante un error de E/S no pierde
datos del usuario.

## Etapas 5 y 6 de la consolidación: micrófono, transcripción y Omniremote

Hechas juntas, a pedido del dueño. Cada cambio corrige una falla comprobada; ninguno cambia proveedores, orden de la
cadena ni interfaz.

| # | Diagnóstico | Cambio | Comprobado |
| --- | --- | --- | --- |
| 5.1 | El orbe de Inicio (`MainRecording`, `MediaRecorder`) y el dictado (`DictationController`) no se consultaban: con el dictado escuchando, el orbe abría una segunda captura, y al revés. | Un solo dueño del micrófono: el orbe no graba mientras el dictado o el panel escuchan (`PanelDictationDelivery.homeMayRecord`, aviso «El micrófono ya está en uso»), y el dictado no arranca mientras el orbe graba. | `DictationHandoffTest` (nuevo caso), `PanelDictationDeliveryTest`, `DictationControllerTest`. |
| 5.3 | Groq trataba un `text` vacío (no oyó habla) como respuesta inválida: contaba para su circuito y mandaba el mismo audio al reconocedor local. Gemini Transcribe 1 ya lo trataba como dudoso. | Vacío = dudoso en los dos (el proveedor funcionó; el audio se conserva; no se pasa a otro). Una respuesta **sin** campo `text` sigue siendo falla técnica. `docs/TRANSCRIPCION-RESPALDO.md` actualizado. | `GroqTranscriberTest`, `FallbackAudioTranscriberTest`, `TranscriptionChainTest`, flujos de transcripción dudosa, local y Gemini. |
| 5.3 | Las copias de trabajo de los pedidos en espera (`pendiente-*` en `voice_notes`) no entraban en ningún barrido: una app cerrada a mitad del pedido las dejaba en la caché. | Entran en el barrido de 24 h de las grabaciones (`FloatingVoiceCapture.stale`). | `FloatingVoiceCaptureTest` (nuevo caso). |
| 6.6 | «El primer comando no responde y el segundo sí»: con la conexión fría, `OmniremoteBinding` daba **un** plazo de 4 s al bind, al handshake y a la orden juntos. Si Android tenía que arrancar el proceso de Omniremote, el handshake agotaba el plazo, la conexión se descartaba y la orden no se despachaba («inaccesible»); el segundo intento encontraba el proceso vivo. | La conexión tiene su propio plazo (`connectTimeoutMillis`, el doble del de una llamada) y la orden recibe el suyo completo una vez lista, siempre dentro del plazo de quien llama. | `OmniremoteLocalProviderTest.aSlowColdConnectionLeavesTheFirstOrderItsWholeBudget`: **falla con el código anterior** («temporalmente inaccesible») y pasa con el nuevo. |

**Auditado sin cambios:** `DictationHandoff` (una orden por vez, nunca reemplaza un dictado en curso ni un texto por
leer; cerrar Main detiene la escucha y conserva el texto); barrido de grabaciones del orbe (1 h) y de la pill (24 h);
`TranscriptionFallbackPolicy` (presupuesto global, nunca dos proveedores en paralelo); Dot/Slack (`Retry-After` del
envío y de la lectura, la de lectura persistida); Spotify (solo «Reproduciendo» con la reproducción verificada; una
escritura dudosa se lee, nunca se reenvía; si no se confirma, `NOT_OBSERVABLE`).

**No auditado a fondo (pendiente):** ChatGPT (6.2: detección de conversación, imágenes, doble pulsación), WhatsApp
(6.4: grupos, Business, perfiles), contrato común de resultados (6.1) y capacidades locales (6.7). La
segmentación y las reconexiones de Gemini Live (5.3) no se midieron: necesitan audio real. Nada de eso se cambió.

**Validación en un teléfono:** (1) con la TV dormida y Omniremote cerrado (forzá su detención), «encendé la tele»
debería responder al primer intento; (2) con el desgrabador escuchando en Main, el orbe no graba y avisa; (3) con Groq
como único proveedor, un audio de silencio muestra «No te entendí bien» sin pasar a «Reconocimiento local».

## Cierre de la consolidación: lo que quedaba de las etapas 4, 6 y 7

| # | Diagnóstico | Cambio | Comprobado |
| --- | --- | --- | --- |
| 6.2 | **Reportado desde un teléfono:** ChatGPT recibía la consulta escrita, la persona la enviaba y Actividad decía «No se entregó · No se pudo escribir la consulta en ChatGPT». `ChatGptHandoffDriver` daba `NOT_WRITTEN` al vencer los 12 s si nunca había leído una caja única (pantalla de ChatGPT con otra estructura) y también si la lectura de 80 ms después de escribir aún veía la caja vacía. | `NOT_WRITTEN` solo con la caja **vista** vacía y, después de escribir, solo pasado 1,5 s (`writeSettled`). No haber podido leer la caja es `UNSEEN`: incierto, «no pude comprobar si quedó escrita». Nada se escribe ni se toca dos veces. | `ChatGptSendVerificationTest` (dos casos nuevos), `ChatGptComposerTest`. Falta comprobar en el teléfono cuál de los dos caminos lo causaba: el mensaje nuevo lo distingue. |
| 7 | Código muerto: un barrido de funciones sin referencias en `main` (ni en pruebas) encontró 14 y dos variantes de resultado de WhatsApp sin uso desde que otras rutas las reemplazaron: `PanelErrors.leavesPanel`, `rememberInstinctSummary`, `WhatsAppDispatcher.openWhatsAppTextDraft`/`openWhatsAppChat`/`launchNativeWhatsAppPtt` (y `DispatchResult.OpenedChat`/`NativePttArmed`), `RemoteOperation.validId`, `InterpretationTimings.providerStarted`, `SpotifyPlayerHost.localSession`, `DotSlackSetup.testMessage`, `MusicNameResolver.bestOf`, `RoutedRequests.replaceShared`, `TemporaryModeManager.loseOwnership`, `ContactMemory.Book.forgetContact`, `SmnWeatherService.clearCache`. | Borradas (−130 líneas). Las demás funciones sin uso en producción las usan las pruebas y quedan. | Compila; `changed` y las clases vecinas (`ContactMemoryTest`, `MusicNameResolverTest`, `RemoteOperationTest`, `SpotifyPlaybackReliabilityTest`, `TemporaryModeManagerTest`). |

**Auditado sin cambios:** arranque (`InstoApplication.onCreate`: nada lee el disco en el hilo principal; el trabajo en
segundo plano va en un orden explícito y lo diferible, después de la primera pantalla); `ChatGptDelivery` (abre sin
portapapeles y termina el traspaso si el lanzamiento falla); `ChatGptHandoff` (un traspaso por vez, Enviar nunca dos
veces).

**No hecho, a propósito:** reducir `MainViewModel` y las recomposiciones (4.1–4.3), el contrato común de resultados
(6.1), WhatsApp (6.4) y las capacidades locales (6.7). No se encontró una falla comprobable que los justificara. El pedido
excluye refactorizaciones sin defecto demostrado y la medición de apertura de la pill pide un teléfono. Quedan para
cuando haya un caso concreto, como el de ChatGPT.

**Validación en un teléfono:** hacé una consulta a ChatGPT con el envío automático apagado y mandala vos. Actividad tiene
que quedar en «preparada» o, si Insto no pudo leer la caja, en «sin confirmar», nunca en «No se entregó». Si vuelve a
aparecer, la notificación dice cuál de los dos casos fue.

## Programa de consolidación (15-12-2026): etapa 1, saturación del fondo

Pedido: programa integral en seis fases, sobre `166ffda` (merge del #304). `main` no cambió desde esa referencia.
Se trabaja por etapas, cada una en su PR. Esta es la primera: **Fase 1.2, saturación de hilos**.

### Defecto comprobado y corregido

| Diagnóstico | Cambio | Comprobado |
| --- | --- | --- |
| `BackgroundScope.submit` iniciaba un hilo `insto-fondo-extra` por **cada** tarea urgente (`IMMEDIATE`/`CRITICAL`) que encontraba su cola llena (64), sin límite. Con 300 tareas urgentes bloqueadas (p. ej., disco lento con alarmas, envíos y broadcasts juntos) había **236 hilos a la vez**. | La tarea urgente que desborda ya no sale de la cola: espera en orden (`WorkQueue.offer` devuelve `Overflow`, igual que antes no se pierde ni se rechaza). Mientras una cola urgente supera su capacidad, `WorkPlan.emergencyWorkers` (2) hilos más toman **solo** trabajo urgente. Tope: `PARALLELISM + EMERGENCY_WORKERS` = 6 hilos. El contador `background.overflow` sigue midiendo la saturación. | `BackgroundScopeSaturationTest` (hilos reales, nueva): **falla con el código anterior** («running 236») y pasa con el nuevo (pico ≤ 6, las 300 corren una vez). `WorkQueueTest`: dos casos nuevos (orden y tope bajo ráfaga; los hilos de emergencia no toman trabajo de baja prioridad y se retiran cuando baja la cola). |

Una ráfaga se sostiene con memoria (la cola), no con hilos. Una tarea urgente puede esperar más que antes bajo
saturación extrema; ninguna se pierde. Las alarmas y los temporizadores no dependen de esta cola (ver abajo).

### Auditado sin cambios

- **Receptores con hilo por broadcast** (`LocalClockReceiver`, `InstinctClockReceiver`, `LiveUpdateReceiver`,
  `InstinctProposalReceiver`, `TimerRingingService`): el ritmo lo fija el sistema o una persona, y cada uno termina
  `goAsync()`. Se mantienen fuera de la cola compartida a propósito: una saturación del fondo no puede demorar una
  alarma ni un temporizador.
- **Executors propios** de un hilo (`insto-proactivas`, `insto-planes`, `insto-estado`, `insto-buzon`,
  `insto-counters`, `insto-voice-latency`, `insto-autosend-metrics`): acotados por construcción.
  `InstinctPushService` usa un pool de tamaño y cola fijos. `OmniremoteBinding` usa pools de 6 y 2 hilos.
- **`RoutedRequests.update()` sin `attempt`**: solo las tres bajas de la tarjeta de destino
  (`dropDestinationCard`, «Editar», «Cancelar»). La tarjeta es una sola, y `reattempt` ocurre únicamente después de
  `take()`, que la retira. Por eso esas bajas siempre se refieren al intento vigente. Todos los informes de entrega
  (agente, ChatGPT) ya llevan su `attempt`. No hay una falla comprobable. Agregar el intento a `Pending` obligaría
  a actualizarlo en `retain()` tras cada `reattempt`. Si eso se olvida, una baja legítima quedaría ignorada.
- **Protección de `main`:** `gh api repos/ravacholin/Insto/rules/branches/main` sigue devolviendo `[]`. La protección
  clásica no se puede leer desde la integración (403). La puerta del release firmado (`scripts/release-gate.sh`)
  sigue vigente. Configurar la regla corresponde al dueño:
  [protección de main](ANDROID-CI.md#protección-de-main).

### Pendiente del programa (no hecho en esta etapa)

Fase 1.1 (contrato común de evidencia), 1.3 (identidad de intento en el resto de las integraciones), toda la Fase 2
(Macrobenchmark y Baseline Profiles requieren un módulo nuevo y un emulador o un teléfono para medir), Fases 3 a 5 y
Fase 6.24–6.25 (pruebas instrumentadas y de resistencia en Android). Cada una pide su PR sobre el `main` que resulte
de este.

### Validación en un teléfono

No hay un recorrido visible que cambie. Para comprobar que no hay regresión: con varios temporizadores, un pedido al
agente sin red y Omniremote, abrí el Centro de salud › contadores locales. «Fondo: tareas urgentes por encima de la
capacidad de la cola» debería seguir en 0 en el uso normal. Si sube, la cola se saturó y ninguna tarea se perdió.

## Programa de consolidación: etapa 2, contrato común de resultados (Fase 1.1)

Sobre `d7a7681` (merge del #305, con `checks`, `test` y `advisory` en verde).

### Inventario

Las capas no comparten una máquina de estados y no deben compartirla: `PhoneActionOutcome` (lo que dijo el
ejecutor), `OutcomeVerdict` (lo que se observó), `ExecutionState` (el diario durable), `RouteState` (pedidos a ChatGPT
y al agente), `StepStatus` (secuencias) y `RecentActions.Status` (Actividad). Se revisó cada proyección contra los
ocho significados del pedido. El contrato quedó escrito en una tabla única:
[ASSURANCE.md › Contrato común de evidencia](ASSURANCE.md#contrato-común-de-evidencia).

### Defecto comprobado y corregido

| Diagnóstico | Cambio | Comprobado |
| --- | --- | --- |
| Actividad no tenía un estado «ejecutando»: `PanelHistoryPolicy.verdict` convertía todo estado no terminal en `INDETERMINATE`, y `PanelActionResults` escribía la fila provisoria como `UNCERTAIN` mientras esperaba la verificación (hasta varios segundos con Spotify). Mientras la pill decía «Comprobando…», la Bitácora mostraba «SIN VERIFICAR» con «Revisar», e Inicio la contaba entre las acciones sin confirmar. Lo mismo ocurría con alarmas, temporizadores y eventos durante su despacho (`DISPATCHING`). | La fila provisoria se escribe como `VERIFYING` (`PanelHistory.recordVerifying`; `recordEnded` admite solo ese estado no terminal y solo para el panel). `PanelHistoryPolicy.running` decide «en curso»: fila no terminal, de este proceso y de hace menos de 2 min. `RecentActions.Status.RUNNING` («En curso», «EN CURSO», «…») tiene como acción principal «Revisar», nunca «Repetir». El veredicto (`Entry.verdict`) no cambia, así que «otra vez», sugerencias y rutinas leen lo mismo que antes. | `PanelHistoryFlowTest` (dos aserciones y un caso nuevo: con la muerte del proceso deja de estar en curso y la recuperación la deja `UNCERTAIN`), `PanelHistoryPolicyTest` (caso nuevo), `RecentActionsModelTest` (caso nuevo), `InicioTextTest`. `RecentActionsFlowTest` cambió una expectativa a propósito: la fila recién escrita es `VERIFYING`, ya no `UNCERTAIN`. |

La garantía ante la muerte del proceso no cambia: una fila del panel que quedó sin terminar en otro proceso pasa a
`UNCERTAIN` en la recuperación (`InstinctExecutionRecoveryManager`). Antes de esa recuperación tampoco se muestra
«en curso», porque su dueño es otro proceso. Si la verificación nunca se asienta (por ejemplo, por un error de
escritura), la fila deja de mostrarse «en curso» a los 2 min.

### Auditado sin cambios

- `ActionOutcomeRules.ack` (respuesta al agente): un `HANDOFF` sigue siendo `ok` con el texto «Entregado; Insto no
  puede comprobar el resultado final», e `INDETERMINATE` sigue siendo `UNCERTAIN` con «No se repite». Es coherente
  con la tabla.
- `RouteState.canMoveTo` ya impide que una evidencia tardía vuelva atrás y separa `PREPARED`, `SENT`, `DELIVERED` y
  `UNCERTAIN`. Para ChatGPT, «No se entregó» exige la caja vista vacía (#304).
- El panel nunca registra `CANCELLED` ni `EXPIRED` (`settlePanel` recibe solo estados derivados de una observación).
  La proyección «cancelada → No se pudo» de `PanelHistoryPolicy.verdict` no se alcanza desde el panel y quedó igual.

### Validación en un teléfono

Pedí «poné algo de Spotify» (o «pausá la música») y abrí enseguida Insto Main › Inicio › Bitácora. Mientras la pill
dice «Comprobando…», la fila tiene que decir «EN CURSO». Después tiene que cambiar a OK, ENVIADO o SIN VERIFICAR,
y no tiene que aparecer en «sin confirmar» mientras está en curso.

## Programa de consolidación: etapa 3, identidad de intento (Fase 1.3)

Sobre `74d0e72` (merge del #306). Se revisó cada camino con efectos externos para responder una pregunta: ¿puede
una respuesta asíncrona de un intento anterior modificar el estado de uno nuevo?

### Auditado: la identidad ya está implementada

| Integración | Identidad | Respuesta tardía o duplicada |
| --- | --- | --- |
| Pedidos externos (`RoutedRequests`) | `RouteRef(id, attempt)`; `reattempt` incrementa el intento y borra `dotRequestId` | `update(..., attempt)` ignora informes de otro intento; `canMoveTo` impide retroceder. Las tres bajas sin `attempt` son del intento vigente (etapa 1). |
| ChatGPT (`ChatGptHandoff`) | `Pending.id` por traspaso, más `requestId` y `attempt` | `end(id)` solo termina el traspaso propio; el informe lleva su intento |
| WhatsApp (`AutoSendCoordinator`) | `requestId` incremental por armado | cada callback diferido del servicio de accesibilidad compara su `request` con el vigente; un `Report` por pedido, `finish()` una sola vez |
| Agente (`DotOutbox`) | id de envío persistido antes de salir, correlación por `dotRequestId` | cubierto por los casos v12 (repetición, reintento firmado) |
| Acciones del panel | ticket de `ActionExecutionLedger` y de `PanelHistory` (+ `epoch`) | el resultado se acepta una vez; la fila se asienta solo con su ticket |
| Temporizadores locales | id del temporizador en el `PendingIntent` | `fire` exige el temporizador `RUNNING` y su fin real; un aviso adelantado se vuelve a armar |
| Omniremote, Spotify | id de ejecución y de despacho | auditados en las etapas 5 y 6 anteriores |

### Defecto comprobado y corregido

| Diagnóstico | Cambio | Comprobado |
| --- | --- | --- |
| Cuando la persona tocaba ChatGPT mientras Insto esperaba para enviar (`ChatGptHandoffDriver.tookOver`), el traspaso terminaba **sin informar nada**, aunque Insto ya hubiera visto la consulta escrita en la caja. Actividad quedaba para siempre en «Se abrió ChatGPT; no se verificó el envío». | `ChatGptHandoff.takenOver`: con la consulta vista en la caja informa `PREPARED` a su propio intento, sin aviso en pantalla. Sin esa evidencia no informa nada y queda `OPENED`, que ya se proyecta como incierto. Nunca escribe ni toca Enviar. | `ChatGptSendVerificationTest` (caso nuevo: el resultado y el informe con su `requestId` y `attempt`). |

### No hecho

- **Observadores de ChatGPT:** los registra cada `MainViewModel` al crearse (`ChatGptHandoff.routeObserver`) y
  capturan solo la aplicación. Un traspaso siempre empieza desde un panel, así que el observador existe. Moverlo a
  `InstoApplication` no corrige ninguna falla comprobable.
- **Traspaso reemplazado:** si un traspaso nuevo de ChatGPT reemplaza a uno anterior que no terminó, el anterior
  queda `OPENED`, que se proyecta como incierto. Es correcto: no hay evidencia de lo que pasó.

### Validación en un teléfono

Con el envío automático a ChatGPT activado, mandá una consulta y, apenas aparezca escrita en la caja, tocá ChatGPT
antes de que Insto envíe. Actividad tiene que decir «Preparado, sin enviar», no «ChatGPT abierto».

## Programa de consolidación: etapa 4, infraestructura de medición (Fase 2.4 y 2.5)

Sobre `c6b3036` (merge del #307). En esta nube no hay KVM ni dispositivo: no se puede medir en Android. Esta etapa
agrega la infraestructura y no informa ninguna cifra de teléfono.

| Hecho | Comprobado |
| --- | --- |
| Tipo de build `benchmark` en `app`: R8 como release, `profileable` en su propio manifiesto, firmado con la clave debug, con su propio id (`….benchmark`, «Insto medición») para instalarse al lado del Insto del dueño. | `:app:assembleBenchmark` compila y pasa `lintVitalBenchmark`; el APK lleva `assets/dexopt/baseline.prof` (11,7 KB). |
| Módulo `:benchmark` (`com.android.test`, Macrobenchmark 1.5.0): `StartupBenchmarks` (Main y pill, frío sin perfil y con perfil, caliente) y `BaselineProfileGenerator`. | `:benchmark:assembleBenchmark` compila. No se ejecutó: requiere un dispositivo. |
| Guía de medición, separación de entornos y presupuestos: [RENDIMIENTO.md](RENDIMIENTO.md). | — |

No se tocaron la firma de release, el R8 de release, `assembleRelease` ni las tareas de CI (todas usan `:app:`).
Con el cambio de build, `scripts/test.sh` compiló, pasó `lintDebug` y corrió las 2.454 pruebas JVM sin fallas.

**Hallazgo sin corregir:** el perfil escrito a mano (`baseline-prof.txt`, #248) no incluye Main (`MainActivity`,
Inicio). No se completó a mano porque el beneficio no se puede comprobar acá. El reemplazo es el perfil generado
por `BaselineProfileGenerator`, una vez que la comparación en el teléfono muestre la mejora.

**Pendiente:** medir en el teléfono del dueño y llenar la tabla de presupuestos. Los recorridos de texto, micrófono,
órdenes locales, Actividad y desgrabador en `:benchmark` también quedan pendientes. La optimización de Compose y
del arranque (Fases 2.6 y 2.7) espera esas mediciones, salvo que aparezca un defecto comprobable antes.

## Programa de consolidación: etapa 5, perfil de arranque de Main (Fase 2.7)

Sobre `55a4203` (merge del #308). El dueño no va a correr Macrobenchmark en una computadora, así que el hallazgo de
la etapa 4 se corrige a mano y se mide en el teléfono con «Apertura de Inicio» (Centro de salud).

| Hecho | Comprobado |
| --- | --- |
| `baseline-prof.txt` suma Main: `MainActivity`, `AssistSurface`, `AssistantSession`, las pantallas `Inicio*` (y sus `ComposableSingletons`), `Pill*`, `PanelMotion` y todo `ui/theme` (Carbon). | `:app:assembleBenchmark` compila. El perfil expandido por AGP pasa de unos 2.450 a 5.417 métodos de `com/example` (`MainActivity` 135, `AssistSurface` 296, `Inicio*` 1.789, `ui/theme` 574). El `baseline.prof` del APK pasa de 11.672 a 12.365 bytes. |

Revisado sin cambios: `InstoApplication.onCreate` ya no lee ni escribe el disco en el hilo principal (1.58.0). El
reporte del compilador de Compose (generado en local, sin cambios en el build) muestra *strong skipping* activo y
ninguna función reiniciable que no se pueda saltear.

**No medido:** el efecto en el tiempo de apertura. Un perfil solo cambia qué se compila antes de tiempo. No cambia
qué hace la app. Lo que falta es comparar la p50 de «Apertura de Inicio» antes y después, en el mismo teléfono.


## Programa de consolidación: etapa 6, enrutamiento con una sola fuente de verdad (Fase 3)

Sobre `457b3ff` (merge del #309). Se auditó `MainViewModel.routeTurn` contra `RequestRoutingCoordinator`, buscando
decisiones de enrutamiento que todavía tomara la interfaz.

| Hallazgo | Cambio | Comprobado |
| --- | --- | --- |
| Con «Insto» elegido en el selector, la búsqueda web de ChatGPT se frenaba en `MainViewModel`, fuera del coordinador y sin prueba JVM. | `RequestRoutingCoordinator.next` recibe el destino elegido y devuelve `Next.Leaves` (externo, ChatGPT, regla local). `MainViewModel` solo lo entrega. El resultado es el mismo: el cierre del turno responde «Elegiste Insto y no es una acción del teléfono». | `RequestRoutingCoordinatorTest.aSearchChosenForInstoLeavesInsteadOfOpeningChatGpt`. |
| Una repregunta («¿y mañana?», «¿y el viernes?») se volvía a enrutar con `AUTO` en vez del destino elegido. Hoy no tenía efecto visible: las frases que arma `FollowUpResolver` son de agenda y clima, no búsquedas. Era una puerta abierta para la próxima repregunta. | La llamada recursiva pasa `chosen`. | Compila. La rama no tiene prueba propia: `routeTurn` vive en `MainViewModel` y sus flujos son Robolectric (nivel informativo). |

Sin cambios: el resto de la precedencia (revisión de seguridad, destino elegido, corrección enseñada, rectificación,
repetición, opciones) ya pasa por `RequestRoutingCoordinator` y tiene pruebas en `RequestRoutingCoordinatorTest` y
`ChosenDestinationTest`.

**Pendiente de la Fase 3:** `routeTurn` todavía encadena en la interfaz los paneles locales (notas, rutinas, catálogo,
dictado). Moverlos es una refactorización grande. Pide su propia etapa, con `PillPipelineBenchmarkTest` antes y
después.

## Programa de consolidación: etapa 7, la reformulación conserva el destino elegido (Fase 3)

Mismo defecto que la repregunta de la etapa 6, pero con efecto visible. Con «Insto» elegido en el selector, «No,
mejor buscá Córdoba» abría la búsqueda web de ChatGPT. La reformulación volvía a enrutar el turno como `AUTO`, y
`openChatGptSearch` sale del teléfono antes del control del cierre del turno.

- `routeTurn` ya no tiene valor por defecto para `chosen`: cada reentrada (repregunta, reformulación) tiene que
  pasarlo, y el compilador lo exige.
- Prueba: `FloatingAvailabilityRegressionTest.aRectifiedSearchChosenForInstoStaysOnThePhone` (Robolectric, nivel
  informativo). Con la llamada anterior (`AUTO`) falla, porque se abre `https://chatgpt.com/…`. Con el arreglo pasa.

## Programa de consolidación: etapa 8, claves guardadas con escritura durable (Fase 5)

Se buscaron escrituras persistentes fuera de `DurableFiles` (`writeText`, `writeBytes`, `FileOutputStream`).

| Archivo | Hallazgo | Decisión |
| --- | --- | --- |
| `GroqKeyStore` (claves de Groq, Gemini, rutas, Spotify y Slack) | Escribía `<nombre>.tmp` y lo renombraba sin `fsync`. Un corte de energía podía dejar la clave vacía («ilegible»), y un guardado cortado dejaba el `.tmp` con un cifrado viejo, que `clear()` no borraba. Duplicaba `DurableFiles`. | Usa `DurableFiles.commit` (`AtomicFile`: `.new`, `fsync`, renombrado), sin copia `.anterior`, porque una clave reemplazada o borrada no tiene que quedar en el teléfono. Borra el `.tmp` heredado al guardar y al borrar. El nombre del archivo y los bytes no cambian. |
| `InstinctLog`, `InstinctSchedule`, `InstinctAutonomy` | `.tmp` con `fd.sync()` y renombrado. | Correcto. Sin cambios. |
| `DotOutbox` (texto largo como adjunto) | `writeText` del cuerpo antes de anotar el ítem. Si se corta, el ítem no se guarda y el archivo se borra. | Correcto. Sin cambios. |
| `AlarmVoiceModel` (marca del modelo) | La marca se escribe al final, después de verificar el SHA-256 y descomprimir. Si falta, el modelo se vuelve a bajar. | Correcto. Sin cambios. |

Pruebas: `GroqKeyStoreTest.aCutSaveKeepsThePreviousKeyAndLeavesNoCopy` y
`aTemporaryLeftByAnOlderSaveGoesWithTheNextSaveOrClear` fallan con el código anterior y pasan con el nuevo.
`GroqKeyStoreTest`, `KeySettingsUnreadableTest` y `DurableFilesTest`: 17 pruebas, todas pasan.

## Programa de consolidación: Fase 4 auditada, sin cambios

Regla revisada: ninguna integración repite por su cuenta una operación con efecto externo incierto.

- **HTTP:** Gemini, Groq, Spotify y Slack usan `ProviderHttp` (`retryOnConnectionFailure(false)`). Gemini Live y
  Slack lo fijan explícitamente. La bitácora y el buzón de Instinct conservan el reintento de conexión de OkHttp a
  propósito: cada evento lleva un id, y el script confirma los nuevos y los repetidos.
- **Spotify:** `SpotifyRetryMemory` solo guarda un reintento cuando la escritura no quedó incierta (`!uncertainWrite`).
- **Dot/Slack:** un intento dudoso se comprueba antes de repetir nada (`DotOutbox`, etapa 3).
- **WhatsApp, ChatGPT, Omniremote:** auditados en la etapa 3 (guardas de `requestId`, `ChatGptHandoff.end`,
  `UNCERTAIN` con `GET_STATE`).

No se declara concluida: falta probar en un teléfono, sobre todo el micrófono y el desgrabador.

## Programa de consolidación: etapa 9, los pasos locales salen de `MainViewModel` (Fase 3)

`routeTurn` encadenaba en la interfaz los pasos locales de un pedido nuevo: repregunta, respuesta dictada, rutinas,
catálogo, «Ahora», resumen del día, feriados, Ajustes de Insto, contactos, notas, recordatorios y cadenas. Ahora esa
precedencia vive en `PanelLocalExtras` (`ui/PanelLocalExtras.kt`). Los paneles siguen siendo del ViewModel, porque
comparten su estado y su ciclo de vida, y la clase solo decide cuál responde. El orden, los textos y las condiciones
(`permitsLocalExtras`, corrección enseñada) no cambian. `MainViewModel.kt` pierde 18 líneas netas.

**Prueba:** `PanelLocalExtrasFlowTest` (Robolectric, nivel informativo). «¿Qué podés hacer?» y «Configurá los lugares»
se responden en el teléfono, sin consultar al clasificador. Mutación: si se desconecta `PanelLocalExtras` del turno,
falla.

**Medición** (`PillPipelineBenchmarkTest` solo, misma máquina de la nube de Claude Code, 4 núcleos, JVM 21 con
Robolectric; tres corridas por lado, medianas de 30 muestras; no son latencias del teléfono):

| Etapa | Antes (`b04b1bb`) | Después |
| --- | --- | --- |
| interpretación | 24,8 ms | 24,6 ms |
| ejecución | 2,4 / 3,8 / 3,3 ms | 3,3 / 3,9 / 3,9 ms |
| apertura | 6,2 / 8,8 / 9,5 ms | 8,4 / 6,8 / 7,1 ms |

Los rangos se superponen: en este entorno no hay diferencia medible. Una corrida con otras dos clases en paralelo
dio tiempos tres veces mayores y se descartó, porque no era la misma condición.

**Hallazgo corregido después (2026-12-22):** el nombre de una sección de Insto abre esa sección; lo que Android tiene
como ajuste (wifi, Bluetooth, pantalla, batería, sonido…) y una app instalada con ese nombre conservan la prioridad
(`SettingsIndex.voiceTarget`). Pasaba lo mismo con «abrí los ajustes de lugares», que se leía como los ajustes de una
app. Lo prueba `SettingsIndexTest` con el analizador incluido; falta confirmarlo en un teléfono. El hallazgo original:

«Abrí los ajustes del clima» no abre los Ajustes de Insto. El
analizador lo lee como «abrir la app "los ajustes del clima"» (`OpenApp`), y `PanelLocalAnswers.settings` se lo deja a
Android. En la prueba de flujo termina en «No encontré una aplicación llamada los ajustes del clima». «Configurá los
lugares» sí funciona. No se corrigió a ciegas: «abrí los ajustes del wifi» se analiza igual, y en un teléfono real
podría estar abriendo la app Ajustes de Android, que no hay que romper. Para decidir, hay que probar las dos frases en
el teléfono.

## Programa de consolidación: etapa 10, pruebas de estrés y concurrencia (Fase 6)

Cada prueba nueva se validó con una mutación: sin la protección que vigila, falla.

| Prueba | Qué garantiza | Mutación que la hace fallar |
| --- | --- | --- |
| `GroqKeyStoreTest.concurrentSavesAndReadsAlwaysSeeAWholeKey` (JVM, bloqueante) | 2 escritores y 6 lectores, con dos instancias, nunca ven una clave faltante o ilegible, y no quedan archivos temporales. | Escribir en el lugar sin el lock: las lecturas dan `UNREADABLE`. |
| `DotSlackPersistenceFlowTest.concurrent sends keep every accepted one and the limit holds` (Robolectric, bloqueante) | 160 envíos desde 8 hilos: se aceptan exactamente 100 (el límite), se rechazan 60 avisando, y ninguno aceptado se pierde. | Sin el lock de `DurableFiles` en `enqueue`: quedan 44 en vez de 100. |

**Descartada:** una prueba de estrés de `ChatGptHandoff.end` (16 hilos, hasta 3.000 rondas). No detectó que se le
sacara `@Synchronized`, porque la ventana de la carrera es demasiado corta para reproducirla en la JVM. No se dejó
como garantía falsa: la ejecución única de ese cierre la cubren las pruebas deterministas de la etapa 3.

**Pendiente de la Fase 6, fuera del alcance de la nube:**

- Pruebas instrumentadas en un dispositivo: no hay KVM ni teléfono.
- La regla de protección de `main`: solo la puede configurar el dueño
  ([protección de main](ANDROID-CI.md#protección-de-main)).

## Refactorización arquitectónica (2026-12-20)

Parte de `3f94556` (merge del #341). Se auditó el estado que dejaron las etapas anteriores para no rehacerlas: la
voz (`PanelCapture`, `PanelTranscription`, `VoiceRequestProcessor`), la ejecución (`ActionExecutionCoordinator`,
`ActionResultFlow`), el enrutamiento (`RequestRoutingCoordinator`) y la interfaz de Inicio ya están separados y con
pruebas. La implementación canónica de cada capacidad local ya vive en `PhoneActionExecutor` (la linterna y el
volumen no tienen otra; la restauración de `InstinctUndoActions` y `TemporaryModeManager` es un caso legítimo
distinto). Este PR se concentra en lo que seguía duplicado o acoplado.

| Cambio | Antes | Después |
| --- | --- | --- |
| Entregas externas (`PanelExternalRouting`) | ~400 líneas en `MainViewModel`: decisión automática, tarjeta de destino, registro por intento, ChatGPT, agente, seguimientos («¿ya respondió?», «eso era para ChatGPT»), correcciones | Un controlador con un `Host` de 11 operaciones. `MainViewModel.kt`: 2.616 → 2.231 líneas; la API pública no cambia |
| Lectura léxica por pedido | `GeminiCoordinator` y `LearnedPhraseStore.key` normalizaban el texto hasta 4 veces, lo dividían en pasos hasta 3 y evaluaban «pedido general» hasta 3 | `InterpretationRequest` las calcula una vez, perezosas y fuera de la igualdad |
| `ConversationSession.splitSteps` | Compilaba 3 expresiones regulares y enmascaraba las comillas 2 veces por llamada | Expresiones compiladas una vez |
| Sondeos de WhatsApp (accesibilidad) | Dos copias (texto y audio) | `scheduleSendPoll` |
| Liberación de lo pendiente (accesibilidad) | Copiada con diferencias en `onInterrupt`, `onDestroy` y la pausa del Modo banco; `onInterrupt` dejaba el sondeo y su intento con el pedido anterior | `dropSendPoll`, `dropVolumeHold`, `dropFullscreenCheck`; el Modo banco conserva sus pasos |
| Limpieza de capturas (`ScreenshotFiles`) | `CoroutineScope(Dispatchers.IO)` sin supervisor: una falla cancelaba toda expiración posterior | `BackgroundScope.scope` |
| Flujos de proceso en Compose | 7 `collectAsState` sin ciclo de vida | `collectAsStateWithLifecycle` |
| Servicio de accesibilidad | `PingAutoSendAccessibilityService`: 1.439 líneas con el envío automático de WhatsApp, la pill flotante, el volumen y el Modo banco | `WhatsAppAutoSender` (596: selectores, sondeos, confirmación, toques, PTT) y `FloatingPillOverlay` (388: vista y animación). El servicio queda en 552 y conserva el ciclo de vida, el Modo banco y la pausa |
| Spotify | `SpotifyService` con autorización, dispositivos, reproducción y resolución de música en una clase | `SpotifySession` (pedido y token autorizado), `SpotifyPlayers` (dispositivos, arranque, verificación) y `SpotifyMusicResolver` (búsqueda, recuperación). `SpotifyAccount.kt` queda en 534 líneas con el diagnóstico y la ejecución |
| `GeminiCoordinator` | 942 líneas: lectura local, llamadas a proveedores, validación y orquestación juntas | `LocalInterpretationStage` (lo que el teléfono resuelve solo), `InterpretationProviders` (Decisions con disyuntor y modo sombra, Groq, extracciones), `ProposalValidator` y `InterpretationRules`. El coordinador queda en 570 como orquestador: precedencia, especulación, presupuesto y guarda final |

### Arquitectura resultante del panel

```
AssistSurface / InicioScreen (Compose)
        │  StateFlow<FloatingAssistantState>, acciones
        ▼
MainViewModel ── coordinador de interfaz y del turno
  ├─ FloatingSessionController   generación, captura, audio retenido, job
  ├─ PanelCapture / PanelTranscription / VoiceRequestProcessor   micrófono → texto
  ├─ PanelDeliveryInput → RequestRoutingCoordinator   seguridad, rectificación, clasificación local
  ├─ PanelInterpreter → GeminiCoordinator   orquestador: precedencia, especulación, presupuesto, guarda
  │      ├─ LocalInterpretationStage (nuevo)   rechazos, mixtos, planes locales, reglas, aprendidas, contexto
  │      ├─ InterpretationProviders (nuevo)   Decisions 2 + disyuntor + sombra, Groq, extracciones
  │      ├─ ProposalValidator / InterpretationRules (nuevos)   control de propuestas, reglas deterministas
  │      └─ InterpretationRequest   lectura léxica única del pedido
  ├─ ActionExecutionCoordinator → PhoneActionExecutor   ticket, reserva, resultado, historial
  │      └─ SpotifyService → SpotifySession / SpotifyPlayers / SpotifyMusicResolver (nuevos)
  ├─ PanelConfirmations / PanelActionPrompts / PanelWorkflows   confirmaciones, permisos, secuencias
  ├─ PanelExternalRouting (nuevo)   ChatGPT, agente, tarjeta de destino, RoutedRequests, seguimientos
  │      └─ InstinctChatPanel → AgentTransport → DotOutbox   entrega durable
  └─ paneles locales (notas, recordatorios, Ahora, clima, feriados, contexto…)

PingAutoSendAccessibilityService ── ciclo de vida, Modo banco, volumen
  ├─ WhatsAppAutoSender (nuevo)   selectores, sondeos, confirmación del envío, PTT
  └─ FloatingPillOverlay (nuevo)   pill flotante
```

### Medición (`PillPipelineBenchmarkTest`)

JVM + Robolectric, Linux de 4 núcleos, OpenJDK 21.0.13. `main` en un worktree aparte y la rama en el árbol de trabajo,
cada corrida sola y alternadas (main, rama, main, rama). Mediana de 30 iteraciones (p90 entre paréntesis):

| Etapa | `main` (corridas 1 y 2) | rama (corridas 1 y 2) |
| --- | --- | --- |
| Interpretación local, 131 textos | 32,0 ms (51,2) · 39,0 ms (60,6) | 34,5 ms (59,9) · 34,6 ms (48,6) |
| Apertura simulada del ViewModel | 7,3 ms (12,0) · 8,1 ms (13,1) | 7,9 ms (11,6) · 7,9 ms (11,7) |
| Ejecución de un temporizador | 3,3 ms (4,0) · 3,8 ms (4,7) | 3,1 ms (5,4) · 4,0 ms (5,1) |
| Consulta de correcciones | 0,079 ms (0,188) · 0,077 ms (0,148) | 0,091 ms (0,186) · 0,089 ms (0,177) |

Lecturas locales del corpus: 66 de 131 en todas. Las diferencias están dentro del ruido de la máquina (las dos
corridas de `main` difieren un 22 %): la conclusión es que la extracción no agrega costo medible. El benchmark
interpreta con el parser local y no pasa por `GeminiCoordinator`, así que no mide la lectura léxica compartida.

### Pendiente (no hecho en este PR)

- **El turno dentro de `MainViewModel`.** `routeTurn` fija el orden de precedencia de cada pedido y lee y escribe
  unas quince variables del turno (confirmación, reintento, audio retenido, traza…). Sacarlo hoy obliga a un `Host`
  de más de 40 operaciones: mueve código sin desacoplarlo. El paso correcto es primero reunir ese estado en un objeto
  del turno con una sola fuente de verdad y después extraer el enrutamiento; va en un PR propio porque toca todos
  los flujos del panel.
- **Omniremote, Instinct y el outbox.** Auditados sin cambios: sin hilos sueltos ni scopes sin supervisor; la
  idempotencia sigue en `InstinctExecutionJournal` y `DotOutbox`.
- **Colectores de `floatingState` en `MainViewModel`.** Son tres (foco de audio, bloqueo del historial, propuestas en
  espera). Unirlos cambia el orden de despacho que comprueban pruebas existentes; queda para una medición propia.

### Validación en un teléfono

- Tarjeta de destino: elegir ChatGPT, el agente, audio, editar, cancelar y «Siempre a…»; la actividad registra un
  intento por elección.
- «¿Ya respondió?», «eso era para ChatGPT», «la próxima vez mandalo al Dot» y la pulsación larga sobre la etiqueta.
- Envío automático de WhatsApp (texto y audio) y una interrupción de TalkBack durante el sondeo; Modo banco manual y
  automático con un envío armado.
- Capturas compartidas con ChatGPT: el archivo desaparece del caché al vencer.
- La pill flotante: aparecer, arrastrar, tocar para abrir el panel y desaparecer al entrar en Modo banco.
- Spotify: «poné …» con el teléfono sin dispositivo activo (arranque y verificación) y un nombre mal transcripto
  (recuperación).
