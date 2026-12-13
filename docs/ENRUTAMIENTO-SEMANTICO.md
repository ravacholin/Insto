# Enrutamiento semántico universal (1.83.0)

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

`ExternalRoutingPolicy` (solo destinos externos; las acciones locales siguen con `DecisionsPolicy`). La confianza es
el mínimo entre probabilidad y confianza de Decisions:

- **≥ 0,95**, con margen ≥ 0,5 sobre la segunda categoría (`SemanticDecision.runnerUp`) y la pregunta incondicional
  y la de seguridad ≥ 0,95 → `AUTO`.
- **0,85 a 0,95**, o empate cercano, o seguridad sin verificar → `CONFIRM`.
- **< 0,85** → `CHOOSE`, con el destino de Decisions solo como sugerencia.

Son valores iniciales: se ajustan con evidencia ([métricas](metrics/external-routing.md)). Respaldo, cortes de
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
consulta completa (y el contexto compartido explícitamente, si lo hay). Si el envío automático de capturas está
activado, `ChatGptHandoffDriver` verifica por Accesibilidad que el compositor tenga exactamente ese texto, sin otro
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
voz), **Editar** y **Cancelar**. Está atada a la solicitud exacta y su generación: una respuesta tardía o un toque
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
- Los umbrales de confianza son iniciales; ajustarlos con las cifras reales del Centro de salud.
