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

1. **Seguridad:** prohibiciones, retractaciones, y citas, hipótesis o condiciones **que gobiernan una orden del
   teléfono** (`RequestSafetyPolicy`). Las palabras solas no rechazan nada: ver «Intención y lenguaje».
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

**Datos propios del teléfono (1.90.0).** Una consulta sobre la agenda, los mensajes, las notificaciones, las alarmas o los
contactos de la persona nunca va a ChatGPT por una regla local (`RequestSafetyPolicy.asksOwnPhoneData`, en
`LocalInterpretationStage` y en `DestinationCues.recognized`): si la gramática no la resuelve, decide Decisions. «Qué es
el subjuntivo», «qué es la agenda 2030» y los destinos explícitos no cambian.

**Preguntas abiertas (1.90.0).** `OpenQuestionFilter` distingue raíces («bateri», «alarm», «notificacion») de palabras
completas («mi», «me», «mes», «red»). «Mejor» y «mesa» ya no cuentan como palabras del teléfono.

Una acción local incompleta («Poné una alarma para mañana») pide su dato en el teléfono. Una acción local fallida o
dudosa nunca se convierte en externa.

## Intención y lenguaje

Una estructura gramatical no es una razón para rechazar un pedido. Un «cuando», un «si», una negación, una cita, una
hipótesis, la falta de tildes o de signos de interrogación son la forma en que se dice algo, no lo que se pide.
`RequestSafetyPolicy` separa:

- **Interpretación:** qué pide la persona. Lo deciden las lecturas de siempre (la gramática, el catálogo, las reglas,
  lo aprendido, Decisions), no la presencia de una palabra.
- **Destino:** teléfono, ChatGPT, el agente o por decidir. Una condición nunca lo decide.
- **Condición de ejecución:** si lo que se pide depende de algo que todavía no pasó. Solo detiene **acciones del
  teléfono**: una consulta o una tarea con condición sigue su camino.
- **Permisos y confirmaciones:** los del ejecutor, sin cambios.

**Orden del teléfono gobernada.** Una condición, una cita o una hipótesis detienen el pedido antes de cualquier modelo
solo si gobiernan una orden del teléfono (`holdsPhoneOrder`, `mentionsPhoneOrder`): una cláusula que empieza con una
orden («apagá el wifi cuando llegue a casa»), lo que precede a la conjunción, o una orden después del verbo propio de
la subordinada («cuando llegue a casa apagá el wifi»). El primer verbo después de «cuando» o «si» es el de la
condición («cuando **abre** el museo», «si **baja** el dólar»), nunca una orden. Una forma verbal después de un
artículo, un posesivo, una preposición o «que» es un sustantivo u otra cláusula («una **muestra**», «la **lista**»).
Una orden que el teléfono reconoce como tarea del agente o consulta («revisá mis correos») no es una orden del teléfono.
Las hipótesis cuentan también la primera y segunda persona y el condicional («supongamos que **apago** el wifi»,
«**prendería** la linterna»).

**Compuerta de ejecución.** Si ninguna orden del teléfono aparece en las palabras, el pedido sigue. Pero si cualquier
lectura posterior (una regla local, una frase aprendida, la extracción o el respaldo) propone una acción del teléfono
para un pedido con condición pendiente, `GeminiCoordinator.interpret` la retiene con
`RequestSafetyPolicy.executionCondition` y no se ejecuta («si fuera de noche, prendería la linterna», «seguí contando
el tiempo si no llegué»). Es un único punto por el que pasan el panel, la voz, la pill, Insto Main, el contenido
compartido y el Laboratorio. Las asociaciones exactas que la persona enseñó siguen fuera de esa compuerta, como antes.
Un aviso a una hora o tras un tiempo («avisame cuando pasen diez minutos») no es una condición: es el temporizador o el
recordatorio (`DestinationCues.timedNotice`).

**Recuperación.** Lo que no se puede hacer en el teléfono no se rechaza si otra vía lo resuelve: una consulta va a
ChatGPT, una tarea al agente, una acción incompleta pide solo el dato que falta, un destino ambiguo ofrece la tarjeta
de elección. Lo único que se rechaza por condición es una acción del teléfono condicionada, y el mensaje dice la
limitación real: «Todavía no puedo esperar a que se cumpla una condición para hacer una acción del teléfono. No se
ejecutó nada; pedímela cuando quieras que la haga.»

| Dicho | Antes | Ahora |
| --- | --- | --- |
| «cuando abre el museo», «cuando sale el próximo tren» | Rechazado (condición) | ChatGPT |
| «cuando vence mi próxima factura» | Rechazado (condición) | Agente |
| «si llueve, ¿conviene salir en bici?» | Rechazado (condición) | ChatGPT |
| «imaginate un mundo sin internet» | Rechazado (hipótesis) | ChatGPT |
| «"Cuando llegue el invierno" de quién es» | Rechazado (cita) | ChatGPT |
| «si baja el dólar avisame», «cuando llegue a casa revisá mis correos» | Rechazado (condición) | Agente |
| «avisame cuando pasen diez minutos» | Rechazado (condición) | Temporizador |
| «apagá el wifi cuando llegue a casa», «si fuera de noche, prendería la linterna» | Rechazado | Retenido (igual) |
| «suponete que apagás el wifi», «"apagá la luz", dijo» | Rechazado | Retenido (igual) |

**Revisión semántica (2026-12).** Una condición o una forma de cita leídas por el parser son una inferencia sobre la
forma, no la última palabra. Las fórmulas de cortesía de una lista cerrada («si podés, prendé la linterna», «cuando
puedas, apagá el wifi») son la misma orden sin la fórmula: se resuelven en el teléfono, también sin Internet. Las demás
(«si tenés ganas, prendé la linterna»), con Decisions disponible, se revisan con preguntas especializadas antes de rechazarse, y si Decisions lee un pedido explícito para ahora el
resultado es un plan que la persona confirma. Una condición real, una prohibición o cualquier falla dejan el rechazo
igual. Ver [`INTERPRETACION-HIBRIDA.md`](INTERPRETACION-HIBRIDA.md).

Pruebas: `IntentVersusLanguageTest` (los ejemplos del pedido y un corpus rioplatense con y sin tildes, sin signos,
errores de transcripción, preguntas indirectas y condicionales), más las de negaciones, condiciones y rutas que ya
existían.

## Categorías de Decisions

`LocalIntentRegistry.choices` suma a los intents locales las de `ExternalChoices`:

| Id | Destino | Cuándo |
| --- | --- | --- |
| `general_query` | ChatGPT | Respuesta, explicación, recomendación, análisis, redacción o contenido generado. |
| `delegated_task` | Dot | Revisar cuentas, correos, repositorios o servicios; gestiones; avisos futuros; trabajo que sigue después. |
| `ambiguous` | por decidir | Referencias sin contexto, pedidos incompletos o mezcla de acción y consulta. |
| `unsupported` | — | Operación del teléfono fuera del catálogo, hipótesis o condición. |

### Identificadores canónicos

Hasta esta versión Decisions recibía dos pares de categorías para la misma intención: `app_open` y `open_app` (abrir
una app), `temporary_mode_end` y `end_mode` (terminar el modo temporal). Elegir una u otra llevaba por caminos
distintos y repartía la probabilidad entre dos nombres. Ahora se ofrece un solo nombre por intención, el que conserva el
camino para el que se grabaron los casos: `app_open` (el registro local primero, después la extracción) y `end_mode`
(la acción fija, con sus propios controles de datos extra y preguntas). `temporary_mode_end` sigue siendo una
intención local del registro para sus frases.

`CapabilityCatalog.aliases` conserva los nombres viejos: una respuesta grabada, un caso del Laboratorio, un
clasificador de prueba o un registro que diga `open_app` o `temporary_mode_end` se lee como la categoría canónica
(`CapabilityCatalog.canonical`, aplicado en `HybridPhoneRouter` antes de cualquier validación). Los tipos de comando
`open_app` y `end_mode` de `PhoneCommandCodec` no cambian, así que borradores, frases aprendidas, respaldos y
contratos siguen iguales.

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

Con «IA primero» no hay probabilidad: el destino que leyó el proveedor principal es `AUTO` con las condiciones de
[`INTERPRETACION-HIBRIDA.md`](INTERPRETACION-HIBRIDA.md) («Destino externo»), y el que leyó el respaldo siempre se confirma.

## Fallos

Un timeout, un error de red o de cuota, una respuesta inválida o un id desconocido nunca entregan: si el pedido es
claramente una consulta general, queda en la tarjeta como «por decidir» con el motivo del fallo
(`External.undecided(TECHNICAL_FAILURE, failure)`); si no, es un fallo que conserva el pedido. Sin Internet, la
tarjeta no se ofrece y se dice que hace falta conexión.

## Entrega

`ExternalDelivery.decide` entrega solo si el resultado es `AUTO` y además:

- el enrutamiento automático y el destino están habilitados en **Ajustes → Agente y ChatGPT → Enrutamiento automático**
  (salvo destino explícito);
- no es un dictado ni una transcripción local (que puede tener errores), salvo destino explícito;
- ChatGPT está instalado si el destino es ChatGPT. Un destino no disponible se informa y el pedido se conserva;
  nunca se sustituye por otro.

**ChatGPT** (`ChatGptTextDispatcher`): abre la app oficial con `ACTION_SEND` de texto (`com.openai.chatgpt`), con la
consulta completa (y el contexto compartido explícitamente, si lo hay). Si el envío automático de consultas está
activado (`ChatGptSettings.autoSendText`, ver «Consolidación»), `ChatGptHandoffDriver` escribe la consulta si ChatGPT
no tomó `EXTRA_TEXT`, verifica por Accesibilidad que el compositor tenga exactamente ese texto y la envía una sola vez,
sin que la persona toque Enviar (ver «Envío automático en ChatGPT»). Sin portapapeles, sin coordenadas fijas, sin API
de OpenAI, sin intermediarios. La consulta queda «Derivada» cuando Android acepta la apertura. Si la apertura falla,
queda «Error» y se conserva el pedido. Las capturas usan la misma apertura con el JPEG adjunto.

**Dot** (`InstinctChatPanel`, `AgentTransport`, `DotOutbox`, `DotRequestTracking`): la misma ruta de siempre por
Slack, con el nombre configurado del agente; los estados guardado, en cola, entregado, respondido, incierto y fallido
son los del seguimiento existente.

No se adjunta automáticamente audio, captura ni contexto privado que la persona no haya compartido.

## Teléfono bloqueado (1.102.0)

El panel se muestra sobre la pantalla bloqueada. Con `KeyguardManager.isKeyguardLocked`, nada que nazca en él sale al Dot ni
a ChatGPT: `OutboundGate` es el único control y retiene el pedido, ya resuelto, con `UnlockController.holdForUnlock`. El panel
dice «Desbloqueá el teléfono para mandárselo a …» y pide el desbloqueo. La comprobación va antes de encolar, de abrir ChatGPT y
de anotar el pedido en la actividad.

- **Al desbloquear** sale exactamente ese pedido, una vez, sin transcribir ni consultar a la IA de nuevo.
- **Si se cancela, pasan 60 segundos, se cambia el texto o empieza otro pedido**, no sale nada. El texto o el audio se
  conserva; en la tarjeta de destino, vuelve la misma tarjeta.
- **Salidas que pasan por ahí:** `PanelExternalRouting` (entrega automática, tarjeta con texto o audio, seguimientos y
  continuación en el hilo), palabra clave por texto o voz, audio sin transcripción, búsqueda web en ChatGPT, los botones del agente
  (`open`, `openManually`), el dictado al Dot, los adjuntos y capturas, y volver a mandar un pedido en espera.
- **Pedidos anteriores:** «¿ya respondió?» contesta el estado de un pedido al Dot. Todo lo que muestra o lee el texto del
  pedido («¿por qué fue ahí?», la última consulta a ChatGPT, repetirlo, enseñarlo) espera el desbloqueo.
- **No pasa por ahí** lo que no nace en el panel: ver [`DOT-SLACK.md`](DOT-SLACK.md), «Teléfono bloqueado».

Las acciones del teléfono siguen con `LockScreenPolicy`, sin cambios. Pruebas: `OutboundGateTest` (JVM, tiempo virtual) y
`LockedPanelFlowTest` (el panel real).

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
Insto desde 1.95.0, sin las correcciones contadas). Clave: la forma canónica del pedido. Son locales, editables y revocables en Ajustes; nunca le ganan a la
seguridad, a una orden del teléfono ni a una instrucción explícita. Sin embeddings ni RAG.

Desde 1.85.0 una **corrección** guardada desde «Aprendizaje» o «Corregir interpretación» es distinta: es un destino
exacto con `correction = true` que se consulta en el paso 3b, antes de la lectura local. Los destinos aprendidos al
usar Insto y las estructuras («Siempre mandá este tipo de pedidos al Dot») siguen en el paso 6. Ver
[`docs/APRENDIZAJE.md`](APRENDIZAJE.md).

### Interjecciones y rectificaciones (consolidación 2026-12)

- **Interjecciones** alrededor del pedido («Che, apagá la linterna», «Bueno, prendé la linterna», «Prendé la linterna,
  dale», «… diez minutos, gracias»): si la gramática no leyó el pedido, o pidió un dato que ya estaba, se lee otra vez
  sin la interjección y solo se acepta una acción (o una pregunta por un dato, si antes era una falla). Un «dale»,
  «che» o «bueno» solos siguen siendo respuestas, nunca acciones; «dale play» sigue siendo reproducir.
- **Rectificaciones a mitad de frase** («un timer de cinco, no, de diez minutos», «apagá la linterna, digo,
  prendela», «llevame a Retiro, no, a Palermo»): la gramática no ejecuta la primera cláusula ni la parte en dos pasos
  (`ConversationSession.splitSteps` la deja entera). Va al intérprete, que lee la corrección completa. Antes la primera
  pedía un dato ya dicho, la segunda se rechazaba sin consultar a nadie y «prendé la linterna, no, apagala» podía
  prender la linterna. El texto libre (un mensaje, el título de un evento) conserva su lectura: un «no» ahí es contenido.
- **Volumen por nivel**: «al máximo», «al mínimo», «a la mitad».
- **«Ponele»** se lee como «poné».

`RioplatenseCorpusTest` (JVM) fija estos casos, más negaciones, condiciones, preguntas y pedidos compuestos, y cuenta
cuántas veces se consultó a Decisions en cada uno.

## Diagnóstico

`LocalCounters` cuenta, sin texto: decisiones por destino explícito, aprendido, regla local, Decisions o respaldo;
ChatGPT, Dot y por decidir; entregas automáticas, confirmadas y corregidas; fallos técnicos; derivaciones y errores
de apertura de ChatGPT. `GeminiDiagnostics` cuenta las llamadas a Decisions. Una consulta externa
correcta es `VERIFIED` (no un comando local fallido) y una aclaración legítima no es un fallo de Gemini; un
`External` con fallo cuenta como el fallo que es. Los pedidos mixtos no entran en «Pedidos que no salieron».

## Pruebas

- `SemanticRoutingTest`: los ejemplos del pedido, precedencia, prohibiciones, mixtos, destinos aprendidos, política de
  confianza, fallos, y que las órdenes conocidas, reglas locales y destinos aprendidos no llaman a Gemini.
- `DestinationCuesTest`, `ExternalRoutingPolicyTest`, `DestinationPreferencesTest`, `ExternalDeliveryTest` (JVM).
- `ChatGptComposerTest` (compositor, consultas largas, Unicode, botones y adjuntos) y `ChatGptHandoffDriverTest`
  (envío automático en tiempo virtual), `GeminiTransportTest` (tipos del respaldo).
- `DestinationRoutingFlowTest` (Robolectric, informativa): destino explícito sin Gemini, tarjeta con respuesta
  escrita, cancelación, destino ausente sin sustitución y sin duplicados.

## Pendiente de validación en un teléfono

- El envío automático en la app real de ChatGPT (texto y capturas) no se probó en un dispositivo: las pruebas usan un
  árbol de Accesibilidad simulado. Ver «Envío automático en ChatGPT → Validación en un teléfono».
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

### ChatGPT: una sola entrada

`ChatGptDelivery` es la fachada común de `ChatGptTextDispatcher` y `ChatGptImageDispatcher` (disponibilidad,
apertura, armado de la asistencia del compositor, deshacer si falla) y de la búsqueda (`searchIntent`).
`ChatGptSettings` separa el envío automático de consultas (`chatgpt_auto_send_text`, que hereda una vez el valor de
capturas) del de capturas, que no cambia. Ajustes → Agente y ChatGPT → Envío en ChatGPT muestra «Enviar consultas en
ChatGPT automáticamente».

La asistencia del compositor termina si la persona toma el control o si los elementos necesarios para escribir o
tocar Enviar no aparecen dentro de su ventana. Insto no inspecciona la conversación después del envío, no espera
respuesta y no reintenta después de una acción de envío aceptada.

### Envío automático en ChatGPT

Con el ajuste activado y la Accesibilidad de Insto conectada, una consulta derivada sale sola: ChatGPT se abre, la
consulta queda escrita y se envía. La persona no toca nada. No hay estados nuevos ni avisos: «Derivada» sigue siendo el
resultado de la apertura y «Error» el de una apertura fallida.

**Piezas.** `ChatGptComposer` decide sobre copias inmutables de los nodos (`UiNode`), `ChatGptHandoffDriver` decide
cuándo mirar y qué hacer, y `ChatGptScreen` (`AccessibilityChatGptScreen`) es lo único que toca el framework: mirar la
ventana enfocada de ChatGPT, `ACTION_SET_TEXT`, `ACTION_CLICK` y el toque alternativo con `dispatchGesture`.

**Reconocimiento** (`ChatGptComposer.inspect`):

- El compositor es el campo editable visible y habilitado. Con varios, el enfocado o, si no hay foco, el único que tiene
  un botón Enviar al lado. Si siguen dudas, no hay compositor.
- El texto se compara completo, con Unicode normalizado (NFC) y espacios, saltos de línea y espacios duros
  colapsados. Lo que se escribe es siempre el texto original. Un campo que muestra su propio placeholder
  (`isShowingHintText` o texto igual a `hintText`) está vacío.
- Enviar es una etiqueta exacta («Send», «Send message», «Send prompt», «Enviar», «Enviar mensaje», «Enviar prompt»)
  en un nodo que acepta clic (`isClickable` o `ACTION_CLICK`), o en el ícono de un botón con clic que lo contiene. Tiene
  que estar en la fila del compositor o debajo de él.
- Si ningún control lleva esa etiqueta (la primera prueba en un Motorola con Android 16 mostró que el envío no
  ocurría: muy probablemente el botón redondo con la flecha no se llama así), Enviar es **por posición** el único
  botón del extremo derecho de la tarjeta del compositor (o de su fila, si no hay tarjeta): más o menos cuadrado, no
  más alto que tres veces la caja, a la derecha de su mitad y a la altura de su primera línea o más abajo, con clic, y
  sin una etiqueta de los otros controles (voz, dictado, micrófono, agregar, modelo, herramientas, detener, «Send
  feedback»…). Solo se usa con la caja que tiene exactamente la consulta (cuando ChatGPT muestra Enviar ahí), y el
  driver lo toca únicamente si dos miradas seguidas lo ven en el mismo lugar. Dos botones igual de a la derecha no
  son respuesta.
- Un `EditText` que no se declara editable cuenta igual como campo.
- La imagen de una captura cuenta solo dentro de la tarjeta del compositor (el nodo más chico que contiene el campo y
  Enviar, sin ser la pantalla entera). Una imagen de la conversación no es el adjunto.
- No se usan identificadores de recursos de ChatGPT: todavía no se observó ninguno en un dispositivo. Si la validación
  muestra identificadores estables, se agregan con un fixture del árbol real.

**Lectura del árbol.** Para ChatGPT el recorrido llega a profundidad 64 y 1200 nodos (WhatsApp sigue en 28 y 800).
Si aun así no aparece un campo editable, se busca el nodo con foco de entrada (`findFocus(FOCUS_INPUT)`, el campo
donde escribe el teclado) y se suma el subárbol de sus seis ancestros más cercanos: la tarjeta del compositor con
Enviar. Un diagnóstico de Android 16 mostró 24 miradas de la ventana de ChatGPT sin ningún campo ni botón.

**Lectura completa.** `AccessibilityUiTree.snapshot` sigue copiando 512 caracteres por nodo para WhatsApp y los demás
usos. Para ChatGPT, los campos editables se leen completos y los demás textos hasta el largo de la consulta más un
margen, para reconocer una copia en la conversación. Así una consulta larga, con código o con una transcripción no se
confunde con otro texto.

**Esperas** (tiempo monotónico, `SystemClock.uptimeMillis`):

- Una sola tarea programada por intento. La primera mirada es inmediata. Después, cada 200 ms mientras ChatGPT no está
  en pantalla, 150 ms mientras falta el compositor y 80 ms cuando solo falta un cambio corto. Un evento de ChatGPT
  adelanta la mirada a 40 ms y nunca la atrasa: una ráfaga de eventos no impide el envío.
- Plazo: 15 s para texto y 20 s para capturas (la imagen tiene que subirse), contados desde la apertura.
- Con la consulta y Enviar listos, se envía en esa misma mirada.
- Un compositor vacío espera 700 ms a que llegue `EXTRA_TEXT` antes de escribir.

**Escritura.** Solo en un compositor vacío. `ACTION_SET_TEXT` reemplaza, no agrega. Si Android rechaza la escritura,
o si no aparece en la caja en 600 ms, se intenta una vez más (dos escrituras como máximo). Otro texto en la caja
(un borrador) espera 1,5 s por si ChatGPT lo reemplaza con lo compartido. Si no, queda para la persona: nunca se pisa.

**Envío.** El handoff se reclama (`ChatGptHandoff.end`) antes del clic: ninguna mirada, evento o callback posterior
puede volver a actuar. Si `ACTION_CLICK` devuelve `true`, terminó. Si devuelve `false`, Insto vuelve a mirar. Si la
consulta ya salió de la caja (caja vacía o una copia nueva en la conversación), no hace nada más. Si la caja sigue con
la consulta y el mismo Enviar habilitado, toca una vez el centro actual de ese botón con `dispatchGesture`, la misma
técnica del envío de WhatsApp. Nunca hay coordenadas fijas ni un toque después de un clic aceptado.

**Duplicados e interferencias.**

- Cada handoff tiene su id. Un intento anterior no puede actuar sobre un pedido nuevo: cada mirada comprueba el id y un
  `start` nuevo cancela la tarea anterior.
- Las copias de la consulta en la conversación se cuentan en la primera mirada. Una pregunta idéntica del historial no
  es un envío. Una copia nueva, o una consulta que estaba en la caja y desapareció, sí: no se vuelve a escribir.
- Un toque de la persona en ChatGPT (`TYPE_VIEW_CLICKED`) le devuelve el control, salvo en los 400 ms posteriores a una
  escritura de Insto. Si ChatGPT deja de estar en primer plano por 1,5 s después de verse el compositor, también.
- Cerrar la pill no termina el handoff. La desconexión, la interrupción o la destrucción del servicio sí, y cancelan la
  tarea pendiente.
- Solo se mira la ventana de ChatGPT cuando es la app en pantalla: la ventana de aplicación de más arriba que no sea
  de Insto (su panel puede estar cerrándose encima), y solo si es de `com.openai.chatgpt`, con el teléfono
  desbloqueado (`ScreenCapture.unlocked`). No se exige que Android la marque enfocada o activa: en un Motorola con
  Android 16, mientras ChatGPT tardaba unos segundos en abrir, Insto la vio una vez y después no volvió a reconocerla
  con esa condición. Si otra app está encima, no se hace nada. Nunca se actúa sobre otra app ni sobre la pantalla
  bloqueada.

**Último recurso.** Sin el servicio de Accesibilidad conectado, o si Insto no reconoce la pantalla antes del plazo, la
consulta queda en ChatGPT (por `EXTRA_TEXT` o por la escritura de Insto) para enviarla a mano. No hay aviso ni estado
nuevo.

**Diagnóstico.** Solo `LocalCounters`, sin textos ni imágenes: `chatgpt.send.click`, `chatgpt.send.gesture`,
`chatgpt.send.click_failed`, `chatgpt.send.gesture_cancelled`, `chatgpt.send.latency_ms` (suma de milisegundos desde
la apertura hasta el envío; dividido por clics más gestos da el promedio), `chatgpt.assist.service_off`,
`chatgpt.assist.no_window`, `chatgpt.assist.no_composer`, `chatgpt.assist.no_send`, `chatgpt.assist.other_text`,
`chatgpt.assist.write_failed`, `chatgpt.assist.already_sent`, `chatgpt.assist.prepared` y
`chatgpt.assist.taken_over`. No son estados de entrega.

**Clic aceptado no es enviado.** `chatgpt.send.click` cuenta que Android aceptó el clic, no que la consulta salió.
Después de un clic, un toque alternativo, un clic fallido o una consulta que salió sola, una verificación **pasiva**
(`ChatGptHandoffDriver.Observation`) mira ChatGPT cada 250 ms durante hasta 4 s: solo lee la pantalla, nunca escribe,
hace clic ni toca, así que no puede enviar dos veces. Registra `chatgpt.send.observed` (una copia nueva de la consulta
apareció en la conversación), `chatgpt.send.box_emptied` (la caja se vació pero no se vio la copia),
`chatgpt.send.still_in_box` (la consulta siguió en la caja) o `chatgpt.send.unobserved` (ChatGPT dejó la pantalla, o
llegó otro pedido o se detuvo el servicio). Nada de esto cambia el estado visible: la consulta sigue «Derivada», sin
tarjetas, alertas ni confirmaciones nuevas. Si la consulta siguió en la caja, queda ahí para enviarla a mano.

**Diagnóstico para compartir.** Cada intento deja un informe (`ChatGptTraceStore`, historial rotativo de los últimos
30 intentos; la actualización de un intento reemplaza su propia entrada): id técnico aleatorio, resultado y lo
observado después, método (clic de accesibilidad o toque alternativo), versión de ChatGPT, Android y modelo del
teléfono, tiempos desde la apertura (ventana, caja, consulta en la caja, Enviar habilitado, clic y si Android lo
aceptó, toque despachado y si Android lo completó o canceló, verificación, fin), escrituras, si Enviar se encontró por posición, cuántas miradas encontraron la ventana de ChatGPT y, si
alguna no, qué ventanas listaba Android (tipo, paquete, foco, capa), y la estructura de la última pantalla vista
(`ChatGptComposer.describe`: campos y controles con clic, sus ids, banderas y posiciones). Nunca la consulta ni la
conversación: un campo muestra solo su largo y si es la consulta, y una etiqueta solo si es corta y no es parte de la
consulta. En Ajustes → Agente y ChatGPT → Envío en ChatGPT aparece siempre el estado (último intento o ninguno, y si la
accesibilidad de Insto está conectada) y **Compartir
diagnóstico**, que abre el menú de compartir de Android con el último intento completo y una línea por cada intento
anterior (fecha, id, resultado, tiempos, versiones). Insto no lo envía a ningún lado.

**Búsqueda.** «Buscá en ChatGPT…» sigue abriendo el enlace de búsqueda (`ChatGptDelivery.searchIntent`) sin envío
automático: es una búsqueda web que ChatGPT ejecuta al abrir el enlace, no un mensaje del compositor.

#### Validación en un teléfono

La primera prueba real (Motorola, Android 16, Gboard) mostró la consulta en la caja de ChatGPT sin enviarse. El
reconocimiento por posición y el diagnóstico para compartir vienen de ahí. El paso 1 de abajo se puede reemplazar por
**Compartir diagnóstico** después de un intento. Fuera de eso, nada se validó todavía en un dispositivo real. Las pruebas (`ChatGptComposerTest`,
`ChatGptHandoffDriverTest`) usan pantallas simuladas. Prueba manual para los Motorola con Android 15 y Android 16,
con Gboard, la Accesibilidad de Insto activa y la última versión de ChatGPT:

1. **Árbol real.** Con ChatGPT abierto en un chat nuevo, volcar el árbol de Accesibilidad
   (`adb shell uiautomator dump /sdcard/chatgpt.xml && adb pull /sdcard/chatgpt.xml`) con el teclado cerrado, con el
   teclado abierto, con texto escrito y con una imagen adjunta. Anotar `resource-id`, `content-desc`, `clickable`,
   `enabled`, `focused` y `bounds` del campo, de Enviar, del ícono de Enviar y de la vista previa de la imagen. Con
   esos datos, agregar un fixture a `ChatGptComposerTest`, y los identificadores solo si son estables.
2. **Consulta corta**, apertura fría (ChatGPT cerrado) y caliente (ChatGPT en segundo plano): la consulta aparece
   como mensaje enviado y ChatGPT empieza a responder sin tocar nada.
3. **Consulta larga** (más de 512 caracteres, con saltos de línea, código y emojis) y una con contexto compartido.
4. **Borrador preexistente** en ChatGPT: no se pisa ni se envía.
5. **Captura con consulta**: se envía cuando la imagen terminó de subir. Con «Enviar automáticamente en ChatGPT»
   (capturas) apagado, queda lista sin enviar.
6. **Ajuste de consultas apagado**: la consulta queda escrita y no se envía.
7. **Tocar ChatGPT** mientras abre: Insto no envía.
8. **Dos consultas seguidas**: cada una se envía una vez y en su orden.
9. **Verificación posterior**: después de cada envío, «Compartir diagnóstico» debe decir «consulta vista en la
   conversación». Si dice «la consulta siguió en la caja» o «caja vacía…», anotar el caso: es la evidencia que
   distingue un clic aceptado de un envío real en ese teléfono.
10. **Latencia**: anotar `chatgpt.send.latency_ms` y la cantidad de envíos (Centro de salud → contadores) antes y
   después de cada serie, para obtener el promedio de apertura → envío. Anotar también si hubo
   `chatgpt.send.gesture` (el clic falló) o `chatgpt.assist.no_send`.

Registrar el modelo, la versión de Android, la de ChatGPT y la de Gboard. Hasta hacerlo, el envío automático se
considera implementado y probado con simulaciones, no validado en un teléfono.

### Registro de pedidos, continuidad y correcciones

`RoutedRequests` (`routed-requests.json`, sin copia de seguridad, 3 días, 40 pedidos, 500 caracteres) guarda cada
pedido que sale: destino, base, por qué, estado, id del seguimiento del agente y pedido anterior. No es otra cola:
la entrega del agente sigue en `DotOutbox` y su seguimiento en `DotRequestTracker` (`RouteActivity` lee de ahí el
estado real). Para ChatGPT, «Derivada» y «Error» son los resultados de la apertura. Al leer el historial se guardan
como «Derivada» las consultas que figuraban como abiertas, preparadas, enviadas o inciertas. Se conservan las fechas,
el texto disponible y los errores registrados.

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

Insto Main → Hoy muestra **Actividad reciente** cuando hay pedidos. Para una consulta derivada a ChatGPT, la fila
muestra «ChatGPT», la hora, el texto y «Derivada». El toque largo permite corregir la interpretación. El agente
mantiene sus detalles y el acceso al hilo en Slack.

La pill muestra el destino junto al estado. Para ChatGPT, «Ver última consulta» muestra los mismos datos que la fila
de Actividad reciente. «Por qué fue ahí» explica la ruta de los demás destinos. La tarjeta de destino suma «Es una orden
del teléfono», que vuelve al texto sin autorizar ninguna acción.

### Contadores nuevos

`ROUTE_CONTINUED`, `ROUTE_POST_CORRECTION`, `ROUTE_DUPLICATE_AVOIDED`, `ROUTE_FOLLOW_UP_ANSWERED`,
`ROUTE_PATTERN_SAVED`, `ROUTE_SPECULATION_SKIPPED`, y la latencia de apertura de ChatGPT en `GeminiDiagnostics`
(`route.chatgpt_open`). Sin texto.

### Pruebas

`DestinationNegationTest`, `IndirectQuestionsAndConditionsTest`, `ContrastiveRoutingTest`, `RouteContinuityTest`,
`DestinationPatternsTest`, `ChatGptComposerTest` (JVM).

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

`RouteState.canMoveTo` define las transiciones: un estado nunca retrocede (respondido no vuelve a entregado; un
resultado tardío de un intento viejo no pisa al nuevo), lo incierto puede resolverse (a entregado o respondido) y fallido o pendiente de elección pueden reintentarse con `reattempt`, que abre un intento nuevo (`attempt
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

Ajustes → Agente y ChatGPT → Enrutamiento automático → **Laboratorio de enrutamiento** (plegado; no se arma nada hasta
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
escrituras concurrentes, intentos), `ChatGptComposerTest` (compositor y envío único), `AgentDeliveryRaceTest`
(el id del outbox llega aunque se cierre el panel), `ChosenDestinationTest` y `RoutingLabTest` (JVM), y
`LabIsolationTest` ampliado a la pantalla nueva.

### Pendiente de validación en un teléfono

- Que el compositor de ChatGPT exponga los controles necesarios para completar un envío de texto o con captura.
- El selector con TalkBack, fuentes grandes, pantallas chicas y teclado físico, y que no demore la apertura de la
  pill ni el comienzo de la grabación (no hace trabajo al abrir: solo se compone).
- El laboratorio en análisis completo con claves reales (latencias y cuota).
