# Enrutamiento semántico universal (1.83.0, consolidado en 1.84.0)

Todo pedido que no es una orden del teléfono tiene un destino tipado: **ChatGPT** (consulta), **el Dot** (tarea
delegada por Slack) o **por decidir** (la persona elige). Lo decide la misma llamada a Gemini Decisions que ya elegía
el intent local, con categorías nuevas; no hay un segundo enrutador, otro modelo, otra API ni un servidor intermedio.
Gemini Live no clasifica.

Clasificar no autoriza nada. La clasificación propone; `ExternalRoutingPolicy` decide si puede entregarse sin
preguntar; `ExternalDelivery` lo contrasta con lo que solo sabe el panel (ajustes, si ChatGPT está instalado,
transcripción local, dictado); y la entrega usa los canales existentes: la app de ChatGPT con Accesibilidad y el
outbox del Dot por Slack.

## Precedencia

En `GeminiCoordinator.interpretUnchecked`, de arriba abajo; la primera que responde gana:

1. **Seguridad:** prohibiciones, retractaciones, hipótesis, condiciones sobre acciones (`RequestSafetyPolicy`).
   «No le preguntes a ChatGPT…» o «nunca se lo mandes al Dot» son prohibiciones aunque sigan con una pregunta
   (`DestinationCues.forbidsDelivery`). Un pedido **mixto** («bajá el volumen y revisá mis correos») se rechaza
   entero con `RejectionReason.MIXED`: ni se ejecuta la parte local ni se delega todo.
2. **Confirmaciones y continuaciones:** borradores, tarjetas pendientes, respuestas a la tarjeta de destino
   («Mandáselo al Dot», «Preguntale a ChatGPT», «Es una orden del teléfono», «No, dejalo», «Mejor te explico»;
   `DestinationCues.reply`, en `MainViewModel.routeTurn`).
3. **Destino explícito:** «Preguntale a ChatGPT qué es RAG», «ChatGPT: …», «Al Dot: …», «…, mandáselo al Dot», y el
   nombre configurado del agente (`DestinationCues.explicit`). Se envía el cuerpo, sin la dirección, y sin llamar a
   Gemini. La forma heredada «Instinct …» sigue yendo al agente.
3b. **Correcciones exactas de la persona** (1.85.0, [`docs/APRENDIZAJE.md`](APRENDIZAJE.md)): una acción del teléfono
   o un destino que la persona guardó a propósito para esas mismas palabras. Le gana a todo lo que sigue, sin llamar
   a Gemini; nunca al destino explícito ni a la seguridad.
4. **Contexto y capacidades locales:** la gramática del teléfono, el catálogo, clima, agenda, cuentas, búsquedas
   (incluida la búsqueda existente de ChatGPT, `openChatGptSearch`).
5. **Frases aprendidas y reglas locales activas.**
6. **Destinos aprendidos** (`DestinationPreferences`), solo para un turno nuevo sin contexto compartido.
7. **Consultas y tareas inequívocas reconocidas en el teléfono** (`DestinationCues.recognized`): «¿Qué es RAG?»,
   «Explicame…», «Escribime un poema…» → ChatGPT; «Revisá mis correos», «Revisá los últimos PR de Insto», «Buscame un
   turno con el dentista», «Avisame cuando salga…» → Dot.
8. **Gemini Decisions**, una sola llamada.
9. Extracción y verificación (solo para acciones del teléfono con parámetros).
10. Entrega o aclaración.

Una acción local incompleta («Poné una alarma para mañana») pide su dato en el teléfono. Una acción local fallida o
dudosa nunca se convierte en externa.

## Categorías de Decisions

`LocalIntentRegistry.choices` suma a los intents locales las de `ExternalChoices`:

| Id | Destino | Cuándo |
| --- | --- | --- |
| `general_query` | ChatGPT | Respuesta, explicación, recomendación, análisis, redacción o contenido generado. |
| `delegated_task` | Dot | Revisar cuentas, correos, repositorios o servicios; gestiones; avisos futuros; trabajo que sigue después. |
| `ambiguous` | por decidir | Referencias sin contexto, pedidos incompletos o mezcla de acción y consulta. |
| `unsupported` | — | Operación del teléfono fuera del catálogo, hipótesis o condición. |

La categoría genérica `instinct` se migró a `general_query`/`delegated_task`: Decisions ya no la recibe y una
respuesta con ese id es inválida. Los proveedores de respaldo (Groq, extracción de Gemini) pueden seguir devolviendo
`instinct` y se lee como `general_query`, siempre como sugerencia para confirmar.

La pregunta incondicional de Decisions se reescribió: un aviso o una tarea sobre un **evento externo futuro**
(«avisame cuando anuncien una muestra nueva») es un pedido para ahora; una condición que demora una **acción del
teléfono** («si llueve pausá la música») no. `RequestSafetyPolicy` deja pasar esas tareas futuras y las preguntas
indirectas («¿podés averiguar si…?», «a ver si me conseguís…») solo cuando no contienen una acción del teléfono, y
siempre aplica las prohibiciones.

## Resultado tipado

`InterpretationResult.External(destination, mode, basis, confidence, reason, failure)` reemplaza a la antigua
`Query`. El texto, el id, la generación, el origen y el contexto viajan con la solicitud del panel como antes.

- `destination`: `CHATGPT`, `DOT` o `null` (por decidir).
- `mode`: `AUTO` (entregar si el panel lo permite), `CONFIRM` (destino sugerido, se confirma) o `CHOOSE` (elegir).
- `basis`: `EXPLICIT`, `LEARNED`, `LOCAL_RULE`, `DECISIONS`, `FALLBACK`, `NONE`.
- `reason`: `CLASSIFIED`, `AMBIGUOUS`, `LOW_CONFIDENCE`, `UNVERIFIED_SAFETY`, `FALLBACK`, `TECHNICAL_FAILURE`,
  `OFFLINE`, `UNCLASSIFIED`.

Invariantes en el constructor: sin destino solo se elige; un fallo técnico nunca se entrega solo; un respaldo o una
clasificación inexistente nunca es `AUTO`.

## Política de confianza

`ExternalRoutingPolicy` (solo destinos externos; las acciones locales siguen con `DecisionsPolicy`). Si Decisions
elige `general_query` o `delegated_task` con confianza (mínimo de probabilidad y confianza declarada) de al menos
0,85, el pedido va a ChatGPT o al agente sin confirmación (`AUTO`): el dueño pidió no confirmar un destino que el
clasificador ya eligió. Por debajo de 0,85, la línea en la que una acción del teléfono ya no se verifica sino que se
conserva (`DecisionsPolicy.belowVerification`), Decisions mismo duda: el destino se sugiere y se confirma con un toque
(`CONFIRM`, `LOW_CONFIDENCE`). No es un umbral nuevo y se mueve junto con el de las acciones locales; como las
probabilidades suman uno, también cubre los empates (un segundo candidato por encima de 0,15). La probabilidad de
condición no cuenta para destinos externos: una condición solo retiene acciones del teléfono (`RequestSafetyPolicy`).
Los destinos explícitos, aprendidos, corregidos y por regla local nunca pasan por esta política. Solo una elección sin
destino (`ambiguous`, `unsupported`) pide elegir (`CHOOSE`). El panel sigue aplicando los ajustes de enrutamiento automático,
el reconocimiento local, el dictado y la disponibilidad del destino (`ExternalDelivery`). Respaldo, cortes de
circuito y presupuestos son los de siempre; no hay segunda llamada sistemática a Decisions.

## Fallos

Un timeout, un error de red o de cuota, una respuesta inválida o un id desconocido nunca entregan: si el pedido es
claramente una consulta general, queda en la tarjeta como «por decidir» con el motivo del fallo
(`External.undecided(TECHNICAL_FAILURE, failure)`); si no, es un fallo que conserva el pedido. Sin Internet, la
tarjeta no se ofrece y se dice que hace falta conexión.

## Entrega

`ExternalDelivery.decide` entrega solo si el resultado es `AUTO` y además:

- el enrutamiento automático y el destino están habilitados en **Ajustes → Agente → Enrutamiento automático**
  (salvo destino explícito);
- no es un dictado ni una transcripción local (que puede tener errores), salvo destino explícito;
- ChatGPT está instalado si el destino es ChatGPT. Un destino no disponible se informa y el pedido se conserva;
  nunca se sustituye por otro.

**ChatGPT** (`ChatGptTextDispatcher`): abre la app oficial con `ACTION_SEND` de texto (`com.openai.chatgpt`), con la
consulta completa (y el contexto compartido explícitamente, si lo hay). Si el envío automático de consultas está
activado (`ChatGptSettings.autoSendText`, ver «Consolidación»), `ChatGptHandoffDriver` verifica por Accesibilidad que el compositor tenga exactamente ese texto, sin otro
borrador, y toca Enviar una sola vez (`ChatGptComposer.readyToSend(requiresImage = false)`). Sin portapapeles, sin
coordenadas, sin API de OpenAI, sin intermediarios. Los estados son distintos: abierta, preparada (la persona envía),
enviada verificada, incierta, fallida (`ChatGptHandoff.Outcome`). La entrega de capturas no cambia.

**Dot** (`InstinctChatPanel`, `AgentTransport`, `DotOutbox`, `DotRequestTracking`): la misma ruta de siempre por
Slack, con el nombre configurado del agente; los estados guardado, en cola, entregado, respondido, incierto y fallido
son los del seguimiento existente.

No se adjunta automáticamente audio, captura ni contexto privado que la persona no haya compartido.

## Tarjeta de destino

`PanelDestinationChoice` y la tarjeta de `AssistOverlayScreen`: «Por decidir», «Parece una consulta para ChatGPT» o
«Parece una tarea para {agente}», con **Preguntar a ChatGPT**, **Mandar al {agente}**, **Mandar el audio** (si fue
voz), **Editar**, **Es una orden del teléfono** (solo sin sugerencia) y **Cancelar**. Está atada a la solicitud exacta y su generación: una respuesta tardía o un toque
sobre una tarjeta que ya no está no envía nada, y cada pedido sale una sola vez. «Es una orden del teléfono» no
autoriza ninguna acción: vuelve al texto para reformularlo. Editar no es elegir destino: el texto reenviado vuelve
a la tarjeta.

`testTag`: `overlay_instinct_choice`, `overlay_destination_chatgpt`, `overlay_instinct_send_text`,
`overlay_instinct_send_audio`, `overlay_destination_edit`, `overlay_destination_cancel`,
`overlay_destination_remember`.

## Destinos aprendidos

Cuando la persona lleva dos veces el mismo pedido al mismo destino a mano, la tarjeta ofrece «Siempre a …». Solo
con ese toque se guarda (`DestinationPreferences`, en las preferencias `assistant_routing`, incluidas en la copia de
seguridad). Clave: la forma canónica del pedido. Son locales, editables y revocables en Ajustes; nunca le ganan a la
seguridad, a una orden del teléfono ni a una instrucción explícita. Sin embeddings ni RAG.

Desde 1.85.0 una **corrección** guardada desde «Aprendizaje» o «Corregir interpretación» es distinta: es un destino
exacto con `correction = true` que se consulta en el paso 3b, antes de la lectura local. Los destinos aprendidos al
usar Insto y las estructuras («Siempre mandá este tipo de pedidos al Dot») siguen en el paso 6. Ver
[`docs/APRENDIZAJE.md`](APRENDIZAJE.md).

## Diagnóstico

`LocalCounters` cuenta, sin texto: decisiones por destino explícito, aprendido, regla local, Decisions o respaldo;
ChatGPT, Dot y por decidir; entregas automáticas, confirmadas y corregidas; fallos técnicos; ChatGPT abierto,
preparado, enviado, incierto y fallido. `GeminiDiagnostics` cuenta las llamadas a Decisions. Una consulta externa
correcta es `VERIFIED` (no un comando local fallido) y una aclaración legítima no es un fallo de Gemini; un
`External` con fallo cuenta como el fallo que es. Los pedidos mixtos no entran en «Pedidos que no salieron».

## Pruebas

- `SemanticRoutingTest`: los ejemplos del pedido, precedencia, prohibiciones, mixtos, destinos aprendidos, política de
  confianza, fallos, y que las órdenes conocidas, reglas locales y destinos aprendidos no llaman a Gemini.
- `DestinationCuesTest`, `ExternalRoutingPolicyTest`, `DestinationPreferencesTest`, `ExternalDeliveryTest` (JVM).
- `ChatGptComposerTest` (texto sin imagen), `GeminiTransportTest` (tipos del respaldo).
- `DestinationRoutingFlowTest` (Robolectric, informativa): destino explícito sin Gemini, tarjeta con respuesta
  escrita, cancelación, destino ausente sin sustitución y sin duplicados.

## Pendiente de validación en un teléfono

- La entrega de **texto** a la app real de ChatGPT (`ACTION_SEND` text/plain) y la verificación del compositor sin
  imagen no se probaron en un dispositivo: las pruebas usan Robolectric y un árbol de Accesibilidad simulado. Hasta
  validarlo, «enviada» solo se informa cuando el driver lo verifica; si no, queda como preparada o incierta.
- Ver también «Consolidación → Pendiente de validación en un teléfono».

## Consolidación (1.84.0)

Sin modelos, servicios, APIs ni dependencias nuevas, y sin una segunda llamada sistemática a Decisions.

### Seguridad semántica y negaciones de destino

Desde la consolidación de IA (PR 3), una clasificación externa por debajo de 0,85 se confirma en vez de entregarse
(ver «Política de confianza» y [`metrics/ai-consolidation.md`](metrics/ai-consolidation.md)).

La confianza del clasificador no decide la seguridad: solo separa una entrega directa de una sugerencia, y lo que
protege es `RequestSafetyPolicy` y las negaciones. `DestinationCues.reply` lee las respuestas a la tarjeta y
`DestinationCues.mentions` cada mención de destino con su negación (`no`, `nunca`, `jamás`, `ni`, `tampoco`); «mejor»,
«sino», «pero», «entonces», «y» y la puntuación cortan la negación. Solo se acepta una respuesta formada por palabras
de respuesta conocidas: un pedido nuevo nunca se toma como respuesta.

| Dicho | Resultado |
| --- | --- |
| «Al Dot» | Dot |
| «No al Dot» | No al Dot (la tarjeta sigue; no se envía) |
| «No, mejor al Dot» | Dot |
| «No a ChatGPT, al Dot» | Dot |
| «No se lo mandes al Dot» / «Nunca se lo mandes al Dot» | No al Dot |
| «No lo mandes» / «Mejor no» | Cancelar |
| «No, a ChatGPT» | ChatGPT |
| «No a ChatGPT ni al Dot» | Cancelar |

`DestinationCues.explicit` ya no toma como destino explícito una mención negada («no se lo mandes al Dot, decime qué
es RAG»), y `forbidsDelivery` se evalúa en el texto completo y en cada cláusula. Variantes de transcripción («chat
jpt», «chat yipiti», «chat gepete») cuentan como ChatGPT. Limitación conocida: «No a ChatGPT al Dot» sin coma se lee
como prohibición (lado seguro).

### Interrogativas, condiciones y contenido citado

`RequestSafetyPolicy` ya no ve condiciones dentro del contenido: texto entre comillas, el contenido de un texto que se
pide escribir («escribí un cuento que empiece con…») o de un mensaje para otra persona («decile a Ana que me avise
cuando llegue»). «Cuándo» con o sin tilde en una pregunta indirecta («averiguá cuándo juega Boca») no es condición.
«Apagá el wifi cuando llegue a casa» sigue rechazándose como condición sobre una acción del teléfono; «avisame
cuando publiquen una versión nueva» es una vigilancia del agente.

### Fronteras ChatGPT / agente / teléfono

Las descripciones de `general_query` y `delegated_task` y las instrucciones de Decisions llevan ejemplos
contrastivos (qué es RAG / revisá los últimos PR; cuándo juega Boca / cuándo vence mi próxima factura; escribime un
correo / mandá este correo; cómo funciona WhatsApp / mandale un WhatsApp a Juan). Las reglas locales reconocen
«mandá este correo» y preguntas sobre registros personales externos («¿cuándo vence mi próxima factura?») como tareas
del agente sin llamar a Gemini. No se agregaron categorías.

### Velocidad

Cuando un pedido de un solo turno es claramente externo (consulta general, pregunta indirecta o tarea futura) y lo
local no lo resolvió, `GeminiCoordinator` no lanza la extracción especulativa del respaldo
(`ROUTE_SPECULATION_SKIPPED`). El camino local rápido no cambia. El respaldo semántico sigue siendo el de Groq ya
existente (`StructuredCommandClient` ya admite destinos externos y siempre pide confirmación).

### ChatGPT: una sola entrada y verificación del envío

`ChatGptDelivery` es la fachada común de `ChatGptTextDispatcher` y `ChatGptImageDispatcher` (disponibilidad,
apertura, armado del handoff con un id de pedido, deshacer si falla) y de la búsqueda (`searchIntent`).
`ChatGptSettings` separa el envío automático de consultas (`chatgpt_auto_send_text`, que hereda una vez el valor de
capturas) del de capturas, que no cambia. Ajustes → Agente → Enrutamiento automático muestra «Enviar consultas en
ChatGPT automáticamente».

Después de tocar Enviar, `ChatGptComposer.afterSend` decide con evidencia: si la consulta sigue en la caja, no se
envió (queda «preparada»); si la caja está vacía **y** aparece la burbuja con ese texto o el control de detener, está
enviada; cualquier otra cosa es incierta. Un compositor vacío solo no prueba nada. Nunca se toca Enviar dos veces ni
se reintenta sola.

### Registro de pedidos, continuidad y correcciones

`RoutedRequests` (`routed-requests.json`, sin copia de seguridad, 3 días, 40 pedidos, 500 caracteres) guarda cada
pedido que sale: destino, base, por qué, estado, id del seguimiento del agente y pedido anterior. No es otra cola:
la entrega del agente sigue en `DotOutbox` y su seguimiento en `DotRequestTracker` (`RouteActivity` lee de ahí el
estado real). Estados: pendiente de elección, ChatGPT abierto, preparado, en cola, enviado, entregado, respuesta
detectada, incierto, fallido, cancelado. Abierto no es enviado, enviado no es respondido y respondido no es terminado.

El contexto es solo el último pedido, durante 10 minutos, hasta que llega un pedido nuevo independiente o se borra
la actividad. Nunca se agrega a la entrada de un proveedor. `RouteFollowUp` reconoce:

- Continuar: «Decile también que…», «Agregale que…», «Pedile que revise…», «Preguntale cómo va», «Continuá con lo
  anterior». Con el agente y un hilo de Slack confirmado, va al mismo hilo (`AgentTransport.sendInThread`); sin hilo,
  sale como pedido nuevo que cita al anterior, y se avisa. Con ChatGPT siempre es una consulta nueva: Insto no puede
  escribir en una conversación que no verifica.
- Estado: «¿Qué pasó con el pedido anterior?», «¿Ya respondió?», «Mostrame qué contestó» (abre la respuesta en
  Slack; Insto no la copia), «Mostrame el último pedido», «¿Por qué lo mandaste ahí?».
- Corregir: «Eso era para ChatGPT», «Mandáselo al Dot mejor», «No era para el Dot». Si el pedido pudo haber llegado,
  se pide confirmar una segunda entrega y se aclara que no se puede retirar; nunca se reenvía en silencio.
- Repetir: «Repetí el último pedido en ChatGPT».
- Enseñar: «La próxima vez mandalo al Dot» (solo ese pedido) y «Siempre mandá este tipo de pedidos al Dot» (un patrón
  acotado: el comienzo del pedido hasta «de», «sobre», «para»…, con 1 a 6 palabras libres después). Los patrones se
  ven con «…» en Ajustes y se olvidan uno por uno. Nunca le ganan a la seguridad, a un destino explícito, a una
  orden del teléfono, a una tarjeta pendiente ni a un seguimiento.

### Actividad reciente e indicación de destino

Insto Main → Hoy muestra **Actividad reciente** (solo si hay algo): destino, estado con su forma Carbon (un pedido
abierto en ChatGPT sin verificar es «sin confirmar», nunca un tilde), hora, pedido, por qué fue ahí, qué falló,
«Abrir en Slack» para el hilo del agente y «Borrar actividad».

La pill muestra una etiqueta discreta del destino junto al estado («LOCAL», «CHATGPT», el nombre del agente). Un
toque largo, o la acción de TalkBack «Por qué fue ahí», explica el destino. La tarjeta de destino suma «Es una orden
del teléfono», que vuelve al texto sin autorizar ninguna acción.

### Contadores nuevos

`ROUTE_CONTINUED`, `ROUTE_POST_CORRECTION`, `ROUTE_DUPLICATE_AVOIDED`, `ROUTE_FOLLOW_UP_ANSWERED`,
`ROUTE_PATTERN_SAVED`, `ROUTE_SPECULATION_SKIPPED`, y la latencia de apertura de ChatGPT en `GeminiDiagnostics`
(`route.chatgpt_open`). Sin texto.

### Pruebas

`DestinationNegationTest`, `IndirectQuestionsAndConditionsTest`, `ContrastiveRoutingTest`, `RouteContinuityTest`,
`DestinationPatternsTest`, `ChatGptSendVerificationTest` (JVM).

### Pendiente de validación en un teléfono

- Señales reales del árbol de Accesibilidad de ChatGPT después de enviar (burbuja del usuario, botón de detener) que
  usa `afterSend`; si la app las nombra distinto, el resultado queda «incierto», nunca «enviado».
- Si la consulta ya aparece como mensaje en la conversación (ChatGPT la mandó solo o vació la caja después de
  enviar lo que escribió Insto), el driver la da por entregada (`inConversation`) en vez de «no se pudo escribir»,
  y no la vuelve a escribir. Falta confirmar en un teléfono qué hace ChatGPT con `EXTRA_TEXT`.
- Continuación en el hilo de Slack del agente con un pedido real.
- Etiqueta de destino y acción «Por qué fue ahí» con TalkBack, fuente grande y movimiento reducido.
- «Actividad reciente» en pantallas chicas.


## Entregas consolidadas, selector de destino y laboratorio (1.85.0)

### Integridad del pedido

`RoutedRequest` separa lo que se ve de lo que se entrega: `preview` (hasta 500 caracteres, para mostrar),
`original` (el texto completo, hasta 20.000 caracteres, solo para reenviar, corregir o enseñar), `truncated`,
`sharedContext` (si iba con contenido compartido, que nunca se guarda) y `attempt`. Un reenvío, una corrección
(«Eso era para ChatGPT»), una repetición o una enseñanza usan siempre `original`; si ya no está (pasaron 24 horas,
o es un registro anterior a esta versión y estaba cortado), Insto lo dice y abre el texto que queda para editarlo:
**nunca entrega una vista previa cortada como si fuera el pedido**. Las citas («Decile también que…» sin hilo) marcan
con «…» cuando no citan el pedido entero, y se avisa si el pedido original iba con contenido compartido.

No se guardan capturas, archivos ni audio. Caducidad efectiva: la lectura, el arranque y cada escritura descartan lo
vencido (3 días), lo que tiene fecha más de 10 minutos en el futuro (un cambio de hora no lo deja eterno) y quitan los
originales de más de 24 horas; un archivo dañado se descarta entero. Límite: 40 pedidos.

### Estados y entregas

`RouteState.canMoveTo` define las transiciones: un estado nunca retrocede (respondido no vuelve a enviado; un
resultado tardío de un intento viejo no pisa al nuevo), lo incierto puede resolverse (a enviado, entregado o
respondido) y fallido o pendiente de elección pueden reintentarse con `reattempt`, que abre un intento nuevo (`attempt
+ 1`) sin heredar error ni id de seguimiento. `update` recibe el intento: el de otro intento no cambia nada. No es una
jerarquía lineal: `DotOutbox` y `DotRequestTracker` siguen siendo la fuente de verdad del agente.

- **Resultados tipados:** `InstinctChatPanel.lastDelivery` (estado mutable compartido) ya no existe. `send` devuelve
  un `Handoff` al invocador y `submit`, un `AgentDelivery?`. Cuando el outbox acepta un envío, `OutboxAcceptance`
  (elemento del contexto de la corrutina) le pasa el id a su propio registro aunque el panel se haya cerrado; la
  entrega sigue con su ciclo de vida y su resultado tardío no toca sesiones posteriores.
- **Tarjeta de destino:** cerrar, cancelar, reemplazar y editar se distinguen (`PanelDestinationChoice.Drop`). Una
  tarjeta descartada deja el registro como cancelado, con el motivo; editar enlaza el pedido nuevo con el anterior
  (por generación de sesión: una edición vieja no se engancha a una sesión nueva). Cerrar la interfaz no cancela una
  entrega que el outbox ya aceptó.

### ChatGPT: verificación diferencial

`ChatGptComposer.evidence` toma una foto antes de escribir y otra al tocar Enviar: cuántas veces aparece la consulta
fuera de la caja de texto, si hay un control de respuesta en curso y qué textos identifican la conversación.
`afterSend` solo da por enviado lo que **aparece de nuevo** en la misma conversación (una copia más, o un control de
respuesta que antes no estaba). Que la misma consulta ya estuviera en pantalla, que ChatGPT ya estuviera respondiendo o
un compositor vacío no prueban nada: queda incierto, sin escribir ni tocar Enviar otra vez y sin pisar un borrador
ajeno. Sin coordenadas ni portapapeles; los ajustes de envío de texto y de capturas siguen separados.

«No se entregó» (`NOT_WRITTEN`) exige haber **visto** la caja vacía: que ChatGPT no la mostrara antes de escribir, o
que siguiera vacía 1,5 s después de que Insto escribió la consulta (`ChatGptHandoff.writeSettled`). Si en los 12 s Insto
no pudo leer una caja única (otra pantalla de ChatGPT, una escritura que no vio), el resultado es `UNSEEN`, incierto:
«no pude comprobar si quedó escrita». Antes eso figuraba como «No se entregó» aunque la consulta estuviera escrita y la
persona la enviara (auditoría 2026-12, reportado desde un teléfono).

### Selector rápido de destino

Junto al lápiz de dictado, en la pill y en el compositor de Insto Main (la misma superficie), un control compacto
muestra el destino del pedido: **Auto** (el enrutamiento de siempre, casi invisible), **Insto**, **ChatGPT** o el
nombre del agente. Es un único desplegable Carbon con estado para TalkBack («Destino del pedido»), de 48 dp de alto.

- `ChosenDestination` viaja con el pedido (`FloatingAssistantState.chosenDestination`), no como estado global: se
  conserva al grabar, transcribir, editar, pasar de voz a teclado, ampliar a Main o recuperarse de un error, y vuelve a
  Auto cuando termina la sesión.
- **Insto**: solo capacidades del teléfono. Lo que sería para ChatGPT o el agente no se deriva: se responde que Insto
  no puede hacerlo solo y se cuenta en `route.manual_insto_refused`.
- **ChatGPT / agente**: entrega directa con `RequestRoutingCoordinator.chosenDestination`, sin Gemini Decisions. Se
  mantienen la política de seguridad (prohibiciones, pedidos mixtos, condiciones), el destino dicho en voz alta (si
  nombra otro destino, se pregunta) y las confirmaciones de siempre. Se cuenta en `route.manual`. Un seguimiento del
  pedido anterior no se interpreta cuando el destino es manual.

### Laboratorio de enrutamiento

Ajustes → Agente → Enrutamiento automático → **Laboratorio de enrutamiento** (plegado; no se arma nada hasta
abrirlo). Muestra cómo enrutaría Insto un pedido sin ejecutarlo ni enviarlo.

- **Mismo núcleo:** `com.example.lab.RoutingLab` recorre las piezas de producción en el orden del panel para un turno
  nuevo sin nada pendiente: revisión de seguridad de `RequestRoutingCoordinator`, selector, destino explícito, lectura
  local y búsqueda de ChatGPT, luego `GeminiCoordinator` con la misma precedencia y `ExternalDelivery.decide` con los
  ajustes reales. No hay un clasificador propio ni resultados predefinidos para los ejemplos.
- **Sin efectos:** corre dentro de `Simulation.run`: `LocalCounters` no cuenta, `GeminiDiagnostics` no agrega ni informa
  salud de proveedores, y sus disyuntores son propios. Lee lo aprendido con `SimulationReadings` (frases sin podar,
  estructuras, destinos y correcciones), sin contexto operativo ni accesos directos. No abre ChatGPT, no escribe a
  Slack, no toca el outbox, alarmas, confirmaciones, historial, hábitos ni lo aprendido. `LabIsolationTest` lo vigila.
- **Modos:** análisis local (sin llamadas externas: donde haría falta Decisions o una extracción, se detiene y lo
  dice) y análisis completo, solo después de autorizar por nombre a los proveedores (envía el texto y consume cuota).
  No analiza mientras se escribe: solo con «Analizar».
- **Informe:** origen y regla de la decisión, destino, intent, parámetros, lo que falta, frase o destino aprendido que
  respondió, categoría y probabilidad de Decisions (solo si hubo consulta), restricción de seguridad, motivo de
  rechazo o ambigüedad, si preguntaría antes de actuar, disponibilidad del destino, latencia por etapa y total, y
  cantidad de llamadas externas. Un seguimiento del pedido anterior se nombra, pero no se simula (depende del
  registro).
- **Herramientas:** copiar el informe (sin el texto del pedido ni sus parámetros, salvo que se pida), repetir,
  comparar un destino manual con Auto, guardar el caso con el destino esperado en el Laboratorio del Centro de salud
  (no enseña nada) y exportar los casos de enrutamiento anonimizados para pruebas de regresión.

### Pruebas (1.85.0)

`RoutedRequestIntegrityTest` (500, 2.000 y 10.000 caracteres, reinicios, migración, caducidad, reloj, archivo dañado,
escrituras concurrentes, intentos), `ChatGptSendVerificationTest` (evidencia diferencial), `AgentDeliveryRaceTest`
(el id del outbox llega aunque se cierre el panel), `ChosenDestinationTest` y `RoutingLabTest` (JVM), y
`LabIsolationTest` ampliado a la pantalla nueva.

### Pendiente de validación en un teléfono

- Que el árbol de Accesibilidad de ChatGPT repita la consulta enviada fuera de la caja (la burbuja) y muestre el
  control de detener: sin eso, el resultado queda incierto, nunca enviado.
- El selector con TalkBack, fuentes grandes, pantallas chicas y teclado físico, y que no demore la apertura de la
  pill ni el comienzo de la grabación (no hace trabajo al abrir: solo se compone).
- El laboratorio en análisis completo con claves reales (latencias y cuota).
