# Interpretación de pedidos

Desde la 1.99.0 hay dos caminos y un ajuste que elige: **Modelos de IA › Interpretación: IA primero / Clásica**. «IA
primero» viene por defecto. Este apartado describe el camino nuevo; lo que sigue, desde «Interpretación híbrida
AI-first», describe **Clásica** y las piezas que los dos comparten.

## IA primero

El teléfono resuelve solo lo que entiende **completo**. Todo lo demás lo lee un modelo en **una** llamada, y el código
valida, confirma y ejecuta.

| Paso | Dónde | Qué hace |
| --- | --- | --- |
| 1 | `MainViewModel.routeTurn` | Lo pendiente, lo enseñado con las mismas palabras, el destino elegido a mano, cancelar y retractarse. Igual que antes |
| 2 | `PanelLocalExtras` | Notas, listas, recordatorios y cadenas, solo si la lectura es completa. Un `Unclear`, un `Ask` o un `Refused` deja seguir el pedido |
| 3 | `GeminiCoordinator.modelFirstNow` | **El único punto que elige el camino**: ajuste encendido, conexión, permiso para usar IA y una clave |
| 4 | `ModelFirstStage` | Prohibiciones reales, lectura completa, reglas y frases enseñadas, pedido externo inequívoco: terminan en el teléfono |
| 5 | `RequestContract` | La llamada: qué se manda, la forma de la respuesta y cómo se decodifica, igual para Gemini y Groq |
| 6 | `ModelProposalCheck` | Qué queda en pie de la propuesta |
| 7 | `ModelActionPolicy` | Qué se ejecuta directo y qué pide confirmación |

### Lectura completa

`CompleteReading` es la única definición: una sola orden o consulta, con todos sus datos y sin palabras con significado
sin usar. Un texto libre (nombre de lista, nota, título, etiqueta, mensaje, recordatorio) que contiene otra orden, la
segunda mitad de una lista de pedidos o el nombre de otra cosa de Insto («un recordatorio para…») no es completo. Tampoco
un nombre que se tragó una hora. Una cadena vale solo si cada parte es completa. No lee nada por sí misma ni arregla
frases: ante la duda, no es completa.

Siguen siendo finales y locales: cancelar, retractarse, las prohibiciones («no pongas la alarma»), las respuestas a algo
pendiente, lo enseñado y el destino elegido a mano. «No me dejes olvidar de…» y «que no me olvide de…» piden recordar.

### La llamada

- **Recibe:** el pedido literal, la fecha, la hora y la zona, el borrador activo, el texto compartido si lo hay y la
  lectura local incompleta como pista no confiable. **No recibe** contactos, agenda, notas guardadas, ubicación ni la
  lista de apps: devuelve los nombres como se dijeron y el teléfono los resuelve.
- **Devuelve** `plan` (1 a 10 acciones), `draft` (falta un dato, con una pregunta), `general_query`, `delegated_task`,
  `ambiguous` o `unsupported` con el motivo, y siempre `unrepresented`: lo que no pudo representar.
- **Sin esquema en la API (1.99.1):** en la 1.99.0 Gemini respondió HTTP 400 a las llamadas con el esquema propio, de decenas
  de campos opcionales. Sin ese esquema, en la 1.99.1, las llamadas pasan. Ahora se pide JSON, la forma va en
  las instrucciones y `RequestContract.parse` y `CommandDraft` validan la respuesta.
- **Catálogo:** `CapabilityCatalog.contractSpecs`, con los comandos, almacenes y ejecutores que ya existían. Clásica
  sigue con `CapabilityCatalog.specs`. Lo que puede ordenar el Dot (`InstinctProposals.allowed`) no cambió.
- **Días y horas (1.114.0):** `calendar` lleva `allDay` y `lastDate` (último día incluido); `reminder`, `times` (todas las horas) y
  `monthDay` (1 a 31; 31 es el último día del mes). `ModelProposalCheck` los compara con lo dicho: un día, una hora o una
  repetición que nadie dijo no pasan, y lo dicho que no se puede guardar («hasta el viernes») se nombra.
- **Quién contesta:** el primer modelo de Gemini del plan de Modelos de IA (extracción, o pedidos complejos si hay
  borrador o varios pasos). Solo ante una falla técnica o una respuesta inválida se pregunta una vez más, primero al otro
  proveedor. Desde la 1.114.0 también se pregunta al otro cuando el primero tarda (abajo, «Groq en paralelo»).
  Nunca hay una tercera llamada, y todo entra en `AiBudgets.COMMAND_MILLIS` (12 s). Si el circuito del primero
  está abierto, contesta directamente el otro. Una lectura válida que el código rechaza no se vuelve a preguntar.
- **Dos excepciones con su propia pregunta:** un acceso directo pedido por su nombre que el teléfono no encuentra (una
  sola llamada, en lugar de esta) y una app con un nombre aproximado, que usa la segunda llamada si quedó libre.

### Groq en paralelo (1.114.0)

Con los dos proveedores disponibles y el circuito de Gemini cerrado, si Gemini no contestó en 1,5 s
(`ModelFirstStage.PARALLEL_AFTER_MILLIS`) se llama también a Groq, sin cancelar a Gemini. Si contesta o falla antes, todo sigue
como en la 1.113.

- **Gana** la primera lectura válida con acciones o con una pregunta por un dato. La otra llamada se cancela y queda
  registrada como cancelada.
- **Groq no decide solo** un destino externo, un «no se puede» ni una lectura que el código rechaza: se espera a Gemini hasta
  sus 4 s. Si contesta, vale la suya; si no, la de Groq con las reglas del respaldo (los destinos preguntan).
- **Si Groq falla,** Gemini tiene hasta 8 s desde su inicio. **Si Gemini falla** con un error que no permite preguntar a otro
  (`AiRecoveryPolicy.allowsNext`), se cancela Groq y se informa ese error.
- **Circuito:** perder la carrera no cuenta como falla de Gemini; vencer sus 4 u 8 s, sí. La llamada que vuelve a probar a Gemini
  después de una suspensión no corre en paralelo: se la espera hasta 4 s.
- **Conexión nueva (1.114.1):** al consultar a Groq por demora se renuevan antes las conexiones ociosas. Si la de Gemini murió en
  silencio, la de Groq pudo morir con ella, y sin esto fallaban los dos (`ConnectionFreshnessTest`).
- **Cambio de red (1.114.1):** los circuitos olvidan las demoras y los errores de conexión contados en la red anterior
  (`ConnectionFreshness.networkEpoch`), pero no una cuota ni una clave rechazada.
- **Motivo (1.114.1):** la tarjeta y el error dicen por qué no contestó el proveedor principal (`External.mainFailure`).
- `ai.fallback` observa solo lo que Groq contestó tras una falla. Las consultas por demora tienen sus contadores en el Centro de
  salud: `ai.parallel.asked` y `ai.parallel.won`.

Las dos llamadas corren en el mismo alcance del pedido: cancelarlo cancela las dos. Una sola corrutina decide, y cada llamada
solo devuelve lo que leyó. `ParallelReadingTest` lo prueba con tiempo virtual.

### Destino externo (1.102.0)

`ModelFirstStage.outside` entrega sin preguntar, como «Clásica»: `delegated_task` sale al Dot y `general_query` a ChatGPT
(`AUTO`, base `DECISIONS`) cuando contestó el proveedor principal, no hay texto compartido ni borrador, el pedido no une
una acción del teléfono con otra cosa y no pregunta por datos de este teléfono (`asksOwnPhoneData`). No hace falta que esté
escrito como pregunta ni que tenga un solo paso: «Fijate qué festivales cierran en enero y pasame la lista» es una tarea.

Siguen preguntando lo ambiguo, el texto compartido, las mezclas («Bajá el volumen y revisá mis correos») y lo que contestó
el respaldo. «Lo sugirió el intérprete de respaldo» aparece solo en ese último caso; los demás no muestran un motivo.
Después decide `ExternalDelivery`, sin cambios: ajustes de envío automático, dictado, transcripción local y ChatGPT sin instalar.

### Lo que se pregunta sin modelo (1.106.0)

Si «¿de la mañana o de la tarde?» es lo único que falta en un evento o una alarma, pregunta el teléfono (`PeriodQuestion`): lee
el pedido con las dos horas posibles y solo pregunta si las dos lecturas pasan `CompleteReading` y difieren en esas 12 horas. En
un recordatorio, también cuando dijo el día y falta la hora. Un pedido doble, una condición, una corrección o un texto dudoso
sigue yendo al modelo. Nunca supone una de las dos.

### Validación

El código compara **valores**, no ortografía: «el 28», «en dos semanas» o «esta noche a las 9» pueden volver como fecha
y hora de 24 horas.

- Cada nombre y cada texto tiene que estar en lo que se dijo. Si no, se rechaza.
- Una duración, un porcentaje o una hora que nadie dijo se quita y se pregunta. Si la hora puede ser de la mañana o de la
  tarde, se pregunta cuál.
- Una aplicación que nadie nombró se quita. Un evento no se mueve a un día anterior al suyo: vale el siguiente con ese nombre.
- Un recordatorio no toma la hora de un evento del mismo pedido: si su parte no dice ninguna, se pregunta.
- La fecha tiene que existir, ser futura y coincidir con el día nombrado. Una dicha de una forma que el teléfono no lee
  («Nochebuena») se acepta porque hay una palabra que la nombra, y la persona la ve en la confirmación.
- Si algo quedó sin representar, porque el modelo lo declaró o porque el código encontró una hora, una duración, un
  porcentaje, una repetición o una orden que ningún paso lleva, **no se hace nada**: se dice qué se entendió y qué falta.
- Una condición, una cita o una restricción fuera de los textos retiene la acción aunque el modelo la haya ignorado.

### Confirmaciones

Directo, solo una acción única, completa y reversible o de consulta: temporizador, volumen, brillo, linterna, música,
abrir una app, buscar, agregar a una lista, nota, clima, agenda, batería. Un mensaje, un evento, un recordatorio, una
llegada o vaciar una lista abren la tarjeta que ya tenían, que muestra los datos y espera. Todo lo demás (llamada, alarma,
silencio, No molestar, borrar, tachar, cambiar algo, varios pasos o un borrador) es un plan a confirmar.

El clima se consulta solo: un plan que lo incluye junto con otros pasos no se prepara, y se dice.

### Sin modelo

Sin conexión, sin clave, en «Solo local» o si fallan los proveedores, lee la gramática de siempre con sus mensajes. Con
«IA primero» elegido, lo que esa gramática leyó sin ser una lectura completa se muestra antes de hacerlo, con el aviso de
que puede faltar una parte. El pedido y el audio se conservan como antes.

### Vuelta atrás

«Clásica» devuelve el recorrido de la 1.98: `PanelLocalExtras` termina lo suyo y `GeminiCoordinator.interpretUnchecked`
encadena Decisions, verificación, extracción, reconsideración y respaldo. Es temporal. **Cuando se retire, se borra:**

- `AiModelConfig.modelFirst` (la marca `classic` guardada), su control en `AiModelCenterSettings` y el parámetro `modelFirst`
  del coordinador;
- `GeminiCoordinator.interpretUnchecked`, `ProposalValidator` salvo `unavailableRoute`, la verificación y la extracción de
  `GroqIntentVerifier`, `StructuredCommandClient.extract`, `SemanticRefusalReview`, la reconsideración
  y el uso de Decisions para clasificar (queda para accesos directos, apps y enrutamiento);
- el parámetro `reviews` de `LocalInterpretationStage.read`, las condiciones `waits` y `prefersModel` de `PanelLocalExtras`, y
  `CapabilityCatalog.specs` como catálogo aparte;
- la columna «Clásica» de la evaluación del Laboratorio y las pruebas de esas piezas.

No hay modo sombra ni comparadores en producción. Las dos llamadas de «Groq en paralelo» leen el mismo pedido, pero sale un solo
resultado y se ejecuta una sola vez.

### «Bien al primer intento»

`RequestOutcomes` guarda, por pedido y sin texto: el resultado, quién lo resolvió (teléfono, modelo, enseñado, destino
externo) y el tiempo desde el fin del habla (o el envío, si se escribió) hasta el resultado. Una falla técnica (red,
permiso, proveedor, o una acción entendida que el teléfono no pudo hacer) queda fuera del porcentaje. Preguntar un dato que
la persona no dijo se cuenta aparte. El Centro de salud muestra los últimos 7 días; con menos de 20 pedidos, solo la
cantidad.

### Pruebas

`ModelFirstTest` (llamadas, validación, confirmaciones, respaldo, cancelación), `ModelFirstDestinationTest` (qué destino
sale solo y cuál pregunta) y `LabCorpusTest` (las 232 frases del corpus
versionado, 157 hasta la 1.101.0 y 187 hasta la 1.105.0) usan respuestas simuladas: prueban lo que hace el código, **no** cuánto acierta un modelo. Eso se mide en
**Laboratorio › Evaluar el corpus con IA real**. La corrida
del 23/12/2026 en el teléfono del dueño, con la 1.99.1 y una sola pasada, dio 150 de 157 bien en «IA primero» (p50 22 ms, p95
3036 ms) y 131 de 157 en «Clásica» (p50 15 ms, p95 542 ms). Los tiempos incluyen lo que cierra el teléfono. Con la 1.99.2,
«IA primero» dio 149 (p95 7094 ms: Gemini no contestó a tiempo 11 veces y se cayó 7). La diferencia entre 150 y 149 está dentro de
lo que varía una sola pasada. Parte de las instrucciones se ajustó mirando estas mismas frases: el número no predice el acierto
con frases nuevas; para eso está «Bien al primer intento». La de la 1.99.0 no midió al modelo: Gemini rechazaba las llamadas.

# Interpretación híbrida AI-first (Clásica)

Insto interpreta con dos fuentes: la lectura del teléfono (gramática, registro, reglas, lo enseñado) y la de Gemini
Decisions. Esta arquitectura cambia **quién decide qué**: la IA comprende, desambigua, reconsidera y verifica; el
código determinista valida, ejecuta y comprueba. El parser aporta evidencia y candidatos; no es la autoridad semántica
cuando lo único que leyó es la *forma* de las palabras.

El objetivo no es gastar menos IA ni resolver más en local: es entender mejor sin perder ninguna garantía
(permisos, confirmaciones, cancelación, idempotencia, entregas durables).

Se implementa en tres etapas, una por PR, cada una con su propio rollback:

| Etapa | Contenido | Estado |
| --- | --- | --- |
| 1 | Contratos de evidencia, política de reconciliación, rechazos por la forma revisados por Decisions | Este documento |
| 2 | Preguntas especializadas versionadas, reconsideración semántica, resolvedor de entidades, contexto operativo | Pendiente |
| 3 | Revisión de planes y preguntas especializadas en el laboratorio. El perfil Inteligente, la cuota de Decisions y el modo sombra se retiraron en 1.91.0 | Vigente en parte |

## Auditoría: caminos que terminan antes de Decisions (Etapa 1)

Sobre `main` en `664ea3b`. Un camino «terminal» devuelve un resultado sin que Decisions haya leído el pedido.

| # | Dónde | Qué termina | ¿Correcto? |
| --- | --- | --- | --- |
| 1 | `MainViewModel.routeTurn` (antes de interpretar) | `RequestSafetyPolicy.refusal(text)` → `refuseRoute` | **No siempre**: ver causa C1 |
| 2 | `LocalInterpretationStage.answer` | El mismo `refusal(text)` → `Rejected` | **No siempre**: C1 |
| 3 | `RoutingLab` | El mismo `refusal(text)`: el laboratorio repetía el error | **No siempre**: C1 |
| 4 | `InterpretationRules.heldByCondition` (después de cualquier lectura) | `executionCondition(text)` retiene la acción | **No siempre**: C1 |
| 5 | `InterpretationRules.mixedRequest` | Acción del teléfono + consulta → `MIXED` | Sí por ahora; planes compuestos en la Etapa 3 |
| 6 | Secuencias con accesos directos / `ConversationSession.Prompt` | Plan local o aclaración | Sí: el parser leyó cada paso |
| 7 | `PhoneRoute.Local` en un turno simple | `Direct` sin consultar | Sí: camino inmediato de comandos inequívocos |
| 8 | `PhoneRoute.Clarify` sin contexto compartido | Aclaración local | Sí: pide el dato, no rechaza |
| 9 | Reglas activas, frases y estructuras aprendidas, contexto operativo, destinos enseñados | Lectura local | Sí: preferencias explícitas de la persona |
| 10 | Destinos inequívocos (`DestinationCues.recognized`) | Externo reconocido | Sí |
| 11 | `PhoneRoute.Unsupported(recoverable = false)` en un turno simple | `Rejected` | Revisar en la Etapa 2 (reconsideración) |
| 12 | `router.needsDecision == false` (Decisions apagado) | Sin clasificador | Sí: configuración de la persona |
| 13 | Sin Internet / Solo local | Sólo lo local | Sí: privacidad y offline |
| 14 | Correcciones exactas enseñadas (`GeminiCoordinator.corrected`) | Ganan a todo | Sí: precedencia de lo enseñado |

Después de Decisions, los rechazos que hoy cierran un pedido recuperable (`RETAIN`, «la clasificación y los datos no
coinciden», pasos de más o de menos) son el objetivo de la reconsideración semántica de la Etapa 2.

### Evidencia medida antes del cambio

Sonda JVM (`RequestSafetyPolicy.refusal`, `executionCondition` y `PhoneCommandParser.parse`) sobre `main`:

| Pedido | Antes | Problema |
| --- | --- | --- |
| «si podés, prendé la linterna» | Rechazado: condición | Cortesía, no condición |
| «cuando puedas, apagá el wifi» | Rechazado: condición | Disponibilidad, no condición |
| «si no es molestia, poné una alarma a las 7» | Rechazado: condición | Cortesía |
| «por favor si podés subí el volumen» | Rechazado: condición | Cortesía |
| «si te parece, abrí Spotify» / «si querés poné música de Spinetta» | Rechazado: condición | Cortesía |
| «che, si podés pausá la música» / «si es posible bajá el brillo» | Rechazado: condición | Cortesía |
| «prendé la linterna si podés» | Rechazado: condición | Cortesía al final |
| «si llueve, prendé la linterna», «cuando llegue a casa apagá el wifi» | Rechazado: condición | Correcto: condición real |
| «no prendas la linterna» | Rechazado: prohibición | Correcto |
| «suponete que apago el wifi se corta la descarga» (sin signos, como llega por voz) | Rechazado: hipótesis | Es una consulta |

**C1.** Una palabra de condición que gobierna una orden («si», «cuando») se trata como condición real antes de que
ninguna IA lea el pedido, y en cuatro lugares (panel, coordinador, laboratorio, compuerta final). Es una restricción
del parser convertida en restricción del lenguaje: la persona no puede pedir algo con cortesía.

Actualización (2026-12-22): las fórmulas de cortesía de una lista cerrada se resuelven antes, en el teléfono: ver
[«Fórmulas de cortesía»](#fórmulas-de-cortesía-sin-decisions).

**C2.** El sistema no distinguía qué *naturaleza* tenía un rechazo: una prohibición auténtica, una retractación, un
envío prohibido y una restricción sin capacidad son restricciones reales; una palabra de condición o una forma de cita
son inferencias del parser sobre la forma. Todas cerraban el pedido igual.

### Criterios de aceptación (Etapa 1)

1. Un pedido con fórmula de cortesía que Decisions lee como pedido explícito para ahora, con certeza ≥ 0,95, sin
   condición pendiente (P ≤ 0,05) e intención coincidente con la orden que el parser lee sin la cláusula, llega a un
   **plan confirmado** por la persona; nunca se ejecuta sin preguntar.
2. Una condición real, una duda, poca certeza, una intención distinta, una falla técnica, una respuesta inválida,
   la falta de conexión o Decisions apagado **mantienen el rechazo exacto de antes** (mismo mensaje y motivo).
3. Prohibiciones, retractaciones, envíos prohibidos y restricciones no disponibles **nunca** llegan a Decisions.
4. Una cita o hipótesis nunca se convierte en orden; sólo puede ir a ChatGPT, con confirmación, si Decisions la lee
   como consulta.
5. Lo enseñado por la persona gana sin consultar a nadie.
6. Las cuatro compuertas (panel, coordinador, laboratorio y la compuerta final) aplican la misma regla.

## Contratos (`InterpretationEvidence.kt`)

- `EvidenceKind`: lo enseñado por la persona, preferencias explícitas, restricciones reales de ejecución, evidencia
  determinista verificada, inferencias del parser y lecturas semánticas.
- `RefusalNature`: la naturaleza de cada rechazo de `RequestSafetyPolicy` (prohibición, envío prohibido,
  retractación, cita o hipótesis, condición, restricción no disponible). Sólo `CONDITION` y `HYPOTHESIS_OR_QUOTE` son
  **revisables**: son lecturas de la forma.
- `InterpretationCandidate`, `Discrepancy` (`DiscrepancyKind`), `Resolution` (`ResolutionOutcome`).
- `ReconciliationPolicy`: la precedencia explícita.
  1. Lo enseñado y las restricciones reales se mantienen: ningún modelo los revisa.
  2. La evidencia verificada gana a la lectura de un modelo sobre el mismo dato.
  3. Una inferencia del parser sobre la forma no le gana a una lectura contextual: una lectura semántica afirmativa,
     explícita y casi segura (≥ 0,95) puede revisarla, y lo que resulta se confirma antes de ejecutarse.
  4. Sin esa certeza, o si la lectura semántica falla, queda la lectura conservadora. Una falla técnica nunca relaja
     un rechazo.
- Contadores `hybrid.*` en `LocalCounters`: sólo números, nunca el texto.

## Preguntas especializadas (`DecisionQuestions.kt`)

`DecisionQuestionSet` es un conjunto versionado de preguntas independientes sobre una misma entrada, en **una**
solicitud HTTP, con el mismo contrato estricto que la clasificación (claves exactas, números en [0, 1], probabilidades
que suman 1, confianza coherente). `DecisionClassifier.ask` lo envía; `GeminiDecisionsClient` lo implementa con los
mismos modelos, presupuesto, circuitos y libro de llamadas que la clasificación. Un clasificador que no lo implementa
responde `DecisionQuestionsUnavailable` y quien preguntó queda en su lectura conservadora, sin tocar el circuito.

Primer conjunto: **`refusal-review-1`**.

| Clave | Tipo | Pregunta |
| --- | --- | --- |
| `intent` | elección | Qué acción del teléfono o consulta nombra el pedido, dejando de lado cortesía y condiciones |
| `pending_condition` | sí/no | Si depende de algo que todavía no ocurrió; la cortesía («si podés», «cuando puedas») no cuenta |
| `explicit_now` | sí/no | Si la persona lo pide explícitamente ahora (no una cita, hipótesis ni descripción) |

Se envía sólo el texto del pedido: nada de contexto compartido, borradores ni historial.

## Rechazos revisados (`SemanticRefusalReview`)

1. `RequestSafetyPolicy.refusal` devuelve un `Refusal` con su `nature`.
2. Si es revisable, Decisions está activo, hay conexión y el perfil permite servicios remotos
   (`GeminiCoordinator.reviewsRefusal`), el panel no corta el turno y la etapa local devuelve un rechazo
   **provisional** en lugar de final.
3. El coordinador pregunta `refusal-review-1` dentro del presupuesto del pedido y del circuito de Decisions.
4. `RequestSafetyPolicy.orderWithoutCondition` extrae, **sólo por estructura**, la orden sin la cláusula de condición
   («si podés, prendé la linterna» → «prendé la linterna»). La gramática la vuelve a leer; un rechazo propio de esa
   orden no se revisa otra vez.
5. `ReconciliationPolicy.reviewRefusal` decide:
   - consulta segura → ChatGPT **con confirmación**;
   - pedido explícito, sin condición pendiente, intención = orden leída → `Plan(reviewed = true)`, que la persona
     confirma; un dato faltante → la aclaración de siempre sobre la orden sin la cláusula;
   - cualquier otro caso → el rechazo original, exacto.
6. `heldByCondition` deja pasar sólo el plan revisado; `SemanticCommandGuard` lo compara con la orden sin la cláusula
   (pasos, horas, duraciones y textos citados siguen exigidos). Un plan revisado nunca se aprende como frase.

| Pedido | Antes | Ahora (Decisions disponible) |
| --- | --- | --- |
| «si tenés ganas, prendé la linterna» | Rechazado | Plan «Prender linterna», confirmado por la persona |
| «si tenés ganas, poné una alarma» | Rechazado | Pregunta la hora de la alarma |
| «si llueve, prendé la linterna» | Rechazado | Rechazado, mismo mensaje |
| «no prendas la linterna» | Rechazado | Rechazado, sin consultar |
| «suponete que apago el wifi se corta la descarga» | Rechazado | ChatGPT con confirmación (si Decisions lee una consulta) |
| Sin conexión / Decisions apagado / falla | Rechazado | Rechazado, sin cambios |

Costo: una solicitud de Decisions sólo para los pedidos que antes se rechazaban por la forma; ninguna para el resto.

### Fórmulas de cortesía, sin Decisions

`CourtesyFormulas` tiene la única lista: «si podés», «si puede ser», «si es posible», «si no es (una) molestia», «si no
te molesta», «si te parece», «si querés», «cuando puedas», «cuando quieras» y «cuando tengas un minuto», con sus formas
de tú y de usted y sin tildes. El pedido se lee como la misma orden sin la fórmula, en el teléfono: funciona sin
Internet, se ejecuta directo si esa orden ya se ejecutaba directo y se confirma si ya se confirmaba.

- Vale sólo como cláusula completa, al principio (también después de «che», «dale», «bueno» o «por favor») o al final, y
  sólo si lo que queda es una orden del teléfono. «Si podés y llueve…», «cuando puedas llegar a casa…» y «si podés no
  prendas…» no lo son y siguen retenidos.
- Al final se saca sólo si la orden no lleva texto propio: en «anotá comprar pan si podés» o «mandale a Ana que venga
  si puede» esas palabras pueden ser parte del texto. Lo que sigue a los dos puntos de un mensaje o una nota («mandale a
  Ana: si podés, traé pan») es literal y tampoco cuenta como condición.
- La usan el panel, `LocalInterpretationStage`, `RoutingLab`, `InterpretationRules.heldByCondition`,
  `SemanticCommandGuard` y el parser. Lo que sale del teléfono, a ChatGPT o al agente, va como se escribió.
- Lo que no está en la lista («si tenés ganas», «si te parece bien») sigue por la revisión de arriba.

## Etapa 2: inteligencia ampliada

### Causas y criterios de aceptación

- **C3, entidades por nombre exacto.** Decisions elegía bien la acción («abrir una app») pero el nombre quedaba
  tal como se dijo o se transcribió («guasap», «el feisbuk»). El ejecutor sólo encontraba coincidencias exactas o
  contenidas y terminaba preguntando o diciendo que no había nada. Criterio: un nombre aproximado se resuelve entre
  las apps **instaladas**; la IA elige un número de una lista corta, nunca un identificador; si duda, queda el flujo
  anterior.
- **C4, la duda entre acciones terminaba en «retener».** Cuando la clasificación era afirmativa pero repartía la
  probabilidad entre dos acciones del teléfono, el pedido se retenía sin una segunda lectura. Criterio: una sola
  reconsideración, con otra pregunta y con la evidencia del teléfono; nunca la misma consulta repetida, nunca para un
  pedido sin seguridad afirmativa y nunca relajando un umbral.
- **C5, el contexto operativo no tenía procedencia ni vencimiento.** Criterio: sólo hechos verificados, con hora y
  procedencia, que vencen y se borran; a Decisions sólo llegan cuando el pedido se refiere a algo anterior («eso»,
  «lo mismo», «otra vez»).

### `SemanticEntityResolver` (`entity-1`)

Resuelve nombres de aplicaciones, el único tipo de entidad que usa Insto. Primero busca una coincidencia exacta o por alias
(sin red); si no hay, arma una lista corta (como mucho 12) por parecido de texto y le pregunta a Decisions cuál de las
opciones numeradas nombra el pedido, con «ninguno» siempre disponible. Selecciona sólo con probabilidad y lectura
explícita ≥ 0,95; con menos devuelve ambigüedad (para preguntarle a la persona) o nada. Una opción que no está en la
lista se rechaza: la IA no puede inventar un identificador porque nunca los ve.

`PanelInterpreter` entrega las apps del lanzador. Una app resuelta por la IA se devuelve como plan que la persona
confirma, no como ejecución directa. Los accesos directos
conservan su pedido clásico en `GeminiDecisionsClient.chooseShortcut` (mismo formato y umbral): moverlos al
resolvedor sumaba unos 300 ms a la primera consulta en frío y rompía la prueba de presupuesto de tiempo.

### `SemanticRecoveryCoordinator` (`reconsider-1`)

Sólo cuando la política retiene una clasificación **afirmativa** que dudó entre al menos dos acciones del teléfono.
Pregunta otra cosa: sólo entre las acciones dudadas (más «ninguna»), con la lectura de la gramática local y, si hay,
el contexto operativo. El presupuesto (`RecoveryBudget`, 1 por pedido) viaja en el contexto de la corrutina, así que
ningún camino puede encadenar reconsideraciones. El resultado pasa por la misma política: si vuelve a retener, queda
la primera decisión. Comparte el circuito de Decisions y una falla deja todo como estaba.

### Contexto operativo

`OperationalContext` guarda hasta cinco hechos verificados recientes (tipo, app, hora, procedencia), que vencen con el
mismo plazo del contexto y se borran con él. Una falla no se registra. Sólo se envían cuando el pedido tiene una
referencia a algo anterior.

### Música multimodal: investigado, no implementado

Decision 2 recibe texto. No encontramos documentación de entrada de audio para el modelo de Decisions; sí para los
modelos generativos de Gemini ([audio en la API de Gemini](https://ai.google.dev/gemini-api/docs/audio?lang=rest),
[Firebase AI Logic](https://firebase.google.com/docs/ai-logic/analyze-audio?platform=android)). Mandar audio del
pedido implicaría otro proveedor, más datos personales y otra latencia, sin una métrica que muestre que la
transcripción es la causa de los errores de música. Queda para medir en el laboratorio antes de decidir.

### Rollback de la Etapa 2

Revertir el PR. Sin `entityCandidates` (pruebas y laboratorio) el coordinador se comporta como en la Etapa 1;
`recoveryLimit = { 0 }` apaga la reconsideración sin revertir. Nada nuevo se persiste.

### Pruebas de la Etapa 2

- **Simuladas (JVM, bloqueantes):** `SemanticIntelligenceTest` (resolución exacta y por alias, lista corta, opciones
  numeradas sin identificadores, respuesta forjada rechazada, duda, «ninguno», sin coincidencias, app aproximada en
  el coordinador, app conocida sin consulta, falla sin cambios, reconsideración única, sin relajar umbrales, nunca
  sin seguridad afirmativa ni sin presupuesto, contexto con evidencia, vencimiento y borrado, falla no registrada).
- **Con proveedores reales:** no corridas. Falta medir `entity-1` sobre los nombres mal transcriptos del corpus y
  `reconsider-1` sobre los pedidos retenidos.
- **En un teléfono:** falta probar «abrí el guasap» por voz.

## Etapa 3: planes, aprendizaje y laboratorio

En 1.91.0 se retiraron el perfil Inteligente, la revisión de planes con Decisions (`plan-review-1`), la cuota propia de
Decisions (`DecisionsUsage`), que sólo frenaba experimentos, y el modo sombra. Un perfil «smart» guardado, también en un
respaldo, se lee como Automático y conserva lo demás.

### Causas y criterios de aceptación

- **C6, un único nivel de ayuda semántica.** Las preguntas especializadas tenían el mismo límite en todos los
  perfiles. Criterio: el centro de modelos existente decide cuántas (`AiProfile.semanticBudget`: Automático y
  Personalizado 1, Rápido y Solo local 0), sin otra configuración y sin tocar Solo local.
- **C8, los planes de varios pasos no se revisaban contra el pedido.** Un plan podía ejecutar ahora lo que se pidió
  para más tarde, o deshacer en un paso lo que hacía otro. Criterio: esos planes no se ejecutan; se pregunta.
- **C9, el laboratorio no simulaba las preguntas especializadas.** Su clasificador no sabía hacerlas, así que un
  pedido que el panel revisa con Decisions figuraba en el laboratorio como rechazado.

### Planes (`PlanReview`)

Para un plan de dos o más pasos que no trae borrador (`Plan.draft`), antes de la tarjeta de confirmación, siempre y sin
red: si el pedido deja algo para más tarde («en diez minutos», «mañana», «a las 8») y ningún paso lo programa (alarma,
temporizador, evento, modo temporal, llegada, escena), no se ejecuta nada y se explica que Insto todavía no deja pasos
programados. Si un paso deshace otro (linterna prendida y apagada), se pregunta qué debe quedar. El texto citado no
cuenta.

Nunca agrega pasos ni quita confirmaciones. Lo que no cubre: dependencias entre pasos con datos que produce otro paso
(Insto no tiene esa infraestructura) y la ejecución parcial, que sigue siendo responsabilidad del ejecutor de planes.

### Aprendizaje

Auditado, sin cambios de código: una frase sólo se aprende después de una ejecución que la persona confirmó
(`saveConfirmed`), así que lo que infiere la IA no se promueve solo. Desde la Etapa 1, un plan revisado contra un
rechazo por la forma no se aprende nunca. Una app resuelta por la IA (Etapa 2) llega como plan que la persona
confirma: recién ahí puede aprenderse.

### Laboratorio

El laboratorio ahora hace las mismas preguntas especializadas que el panel (revisión de rechazos, reconsideración,
entidades) con el proveedor real, dentro de `Simulation.run`: sin ejecutar nada, sin contadores ni
aprendizaje del panel. Cada informe dice qué conjuntos se preguntaron. Así, los pedidos que el teléfono rechaza por
la forma (y que antes nunca llegaban a la IA) se pueden comparar.

### Pruebas de la Etapa 3

- **Simuladas (JVM, bloqueantes):** `PlanReviewTest` (promesas sin programación, pasos que se deshacen, texto citado,
  sin consultas) y `AiModelCenterTest` («smart» guardado, presupuestos por perfil).

## Rollback

Cada etapa es revertible por separado. En la Etapa 1, revertir el PR devuelve exactamente el comportamiento anterior;
ningún dato guardado cambia de formato (`RefusalNature` y `Plan.reviewed` no se persisten).

## Pruebas

- **Simuladas (JVM, bloqueantes):** `HybridInterpretationTest` (15 casos: extracción del núcleo, naturalezas, plan
  confirmado, condiciones reales, falla técnica e inválida, sin conexión, prohibiciones, intención distinta,
  aclaración, hipótesis como consulta, política, contrato del conjunto de preguntas, precedencia de lo enseñado), más
  las suites existentes de coordinador, guard, negaciones, condiciones y corpus rioplatense.
- **Con proveedores reales:** no corridas. Falta medir en el laboratorio cuánto acierta `refusal-review-1` con
  Decision 2 sobre el corpus de cortesía y de condiciones reales (criterio: ninguna condición real despejada).
- **En un teléfono:** falta validar el recorrido completo por voz y por panel (tarjeta de confirmación del plan
  revisado).
