# Modelos de IA: perfiles y modelos por función

Ajustes → Voz e IA → **Modelos de IA** reúne qué modelo usa Insto para cada tarea. Las opciones están solo en Ajustes.
No aparecen en la pill ni en Inicio.

## Fuente única

- `ai/AiModels.kt` es el **catálogo**: cada modelo tiene su id, su proveedor, las funciones que admite, los niveles de
  razonamiento que acepta y si se puede usar con el plan gratuito. Ningún cliente escribe un id de modelo propio. Los
  ids que quedaban sueltos (`gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, `openai/gpt-oss-20b`) ahora salen del
  catálogo.
- `AiModelPlanner` convierte el perfil y las elecciones manuales en el **plan** de cada función: modelos en orden y
  razonamiento.
- `AiModelCenter` publica la configuración en todo el proceso. Los clientes leen el plan en cada pedido, así que un
  cambio vale desde el pedido siguiente, sin reiniciar Insto.
- Los reconocedores de voz siguen configurándose en **Transcripción**. Lo que se elige ahí es la elección manual de
  Personalizado, así que cada decisión se guarda en un solo lugar. El viejo selector «Modelo de Decisions» de
  Interpretación se reemplazó por un enlace a este centro.

## Funciones

| Función | Modelos compatibles | Recomendado (Automático) |
| --- | --- | --- |
| Clasificación de intenciones | Gemini Decision 2, Decision 1, reglas del teléfono | Decision 2 → Decision 1 |
| Enrutamiento (Insto, ChatGPT o tu agente) | Usa la misma consulta que Clasificación | — |
| Extracción de parámetros | Gemini 3.5 / 3.1 Flash-Lite, Gemini Helium, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Verificación semántica | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Pedidos complejos (varios pasos o borrador) | Gemini 3.5 / 3.1 Flash-Lite, Gemini Helium, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Interpretación alternativa | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Reescritura de dictados | Gemini 3.5 / 3.1 Flash-Lite, Gemini Helium, GPT-OSS 20B | 3.5 → GPT-OSS 20B |
| Contexto e imágenes | Gemini 3.5 / 3.1 Flash-Lite, Gemini Helium | 3.5, sin respaldo |
| Transcripción de archivos | Gemini Transcribe 1, Whisper Turbo / Large V3, Vosk | Transcribe 1 → Whisper Turbo |
| Reconocimiento en directo | Gemini Transcribe Live 1 | Live 1 |
| Reconocimiento offline | Vosk | Vosk |

Automático usa **exactamente** los modelos y niveles que Insto ya usaba antes del centro. Quien no abra esta sección
no nota ningún cambio. Todos los predeterminados son de proveedores con plan gratuito (Gemini y Groq).

Clasificación y enrutamiento son hoy **la misma llamada** a Decisions. Por eso el enrutamiento muestra «la misma
consulta que clasificación» en vez de un selector que no cambiaría nada. Separarlos es parte de la independencia de
proveedores.

## Gemini Helium

Verificado el 21/12/2026 en la documentación oficial
([modelo](https://aistudio.google.com/docs/models/gemini-helium),
[novedades](https://aistudio.google.com/docs/whats-new-gemini-helium), /docs/thinking y /docs/pricing). Google lo
presenta como el sucesor de Gemini 4 Hydrogen, y en Insto lo reemplaza.

- **Id:** `gemini-helium`, estable. No hay id de vista previa ni alias.
- **Entrada:** texto, imágenes, video, audio y documentos (PDF, Office, OpenDocument). **Salida:** texto. Admite
  salida estructurada.
- **Razonamiento:** acepta `minimal`, `low`, `medium`, `high` y `xhigh`. El valor predeterminado de Google es `high`,
  así que **Insto manda siempre el nivel elegido** (`thinkingConfig.thinkingLevel`). El nivel inicial en Insto es
  **«Mínimo»**, el más rápido. Google advierte que `xhigh` agrega latencia y tokens, y que en pedidos simples, como
  extraer JSON, puede agotar `max_output_tokens`.
- **Presupuesto de salida:** el razonamiento comparte el presupuesto de salida. Por eso cada pedido lo agranda según
  el nivel (`AiReasoning.outputTokens`): igual en mínimo y bajo, ×2 en medio, ×4 en alto y ×8 en muy alto, con un
  tope de 65.536. Vale para todos los modelos Gemini del catálogo, también para Flash-Lite cuando se elige un nivel alto.
- **Muestreo:** Google pide no mandar `temperature`, `top_p` ni `top_k`. Los pedidos de Insto a Gemini no los mandan.
- **Costo:** está en el plan gratuito de la Gemini API. Google no publica en esa página los límites por minuto. En el
  plan pago cuesta USD 1,50 la entrada y USD 7,50 la salida por millón de tokens (el razonamiento se cobra como salida).
- **Contexto:** 1.048.576 tokens; salida de hasta 65.536 por pedido.
- **En Insto:** se puede elegir en Personalizado para extracción, pedidos complejos, reescritura y contexto e imágenes,
  como principal o como respaldo. **No es predeterminado de ninguna función:** Automático y Rápido siguen
  con 3.5 Flash-Lite.
- **Resiliencia:** usa los mismos clientes que los demás modelos Gemini. Tiene los mismos plazos, presupuestos y
  respaldos (`AiRecovery`). Su circuito de cuota es propio, por modelo y clave. Lo registran la bitácora de llamadas,
  las estadísticas por función, el diagnóstico de disponibilidad y el Centro de salud.
- **Sin verificar con la API real:** los ejemplos de Google usan la Interactions API (`thinking_level`). Insto lo
  llama por `generateContent`, con `thinkingConfig.thinkingLevel`, igual que a los demás Gemini. Hay que confirmarlo
  con «Probar» y una clave real.

### Migración desde Gemini 4 Hydrogen

`gemini-4-hydrogen` ya no está en el catálogo. Ningún plan lo puede elegir y ningún pedido nuevo lo nombra. Queda solo
en `AiModelCatalog.RETIRED`, que dice qué modelo lo reemplaza y con qué nombre se mostraba:

- **Configuraciones guardadas y respaldos:** `AiModelCatalog.sanitize` convierte Hydrogen en Helium, como principal y
  como respaldo. Pasa al leer cualquier configuración: la de Ajustes, la de un respaldo restaurado o la de una versión
  anterior. Se conservan el perfil, el respaldo, si estaba activado y las elecciones de las demás funciones. El nivel de
  razonamiento se conserva, porque Helium acepta todos los que aceptaba Hydrogen (bajo, medio, alto y muy alto). La próxima vez que se guarda, la configuración ya dice `gemini-helium`.
- **Perfiles:** no cambian. Quien estaba en Automático sigue en Automático.
- **Historial:** las estadísticas y diagnósticos que nombran `gemini-4-hydrogen` lo siguen mostrando como «Gemini 4
  Hydrogen» (`AiModelCatalog.label`). No se borra ni se reescribe nada.

## Perfiles

- **Automático (recomendado):** los modelos recomendados. Usa el respaldo cuando el principal no está disponible.
  Elige el modelo de pedidos complejos cuando el pedido tiene varios pasos o un borrador en curso.
  Cuando Insto duda, Automático y Personalizado hacen como mucho una pregunta especializada más a Decisions por pedido
  ([INTERPRETACION-HIBRIDA.md](INTERPRETACION-HIBRIDA.md)); Rápido y Solo local, ninguna. El perfil Inteligente se
  retiró en 1.91.0: si estaba guardado, también en un respaldo, se lee como Automático.
- **Rápido:** los mismos modelos, con el razonamiento más bajo que acepta cada uno. Desactiva la interpretación
  alternativa, que es una llamada adicional, y las preguntas especializadas de segunda lectura. Fija Whisper Turbo.
  **La verificación semántica sigue activa.**
- **Solo local:** clasificación, extracción y pedidos complejos usan solo las reglas del teléfono, y la transcripción
  usa solo Vosk. Lo que necesita un modelo remoto (reescritura, contexto, transcripción en directo) queda desactivado
  y lo dice. Solo cambian los modelos que usa Insto: lo que mandás a ChatGPT o a tu agente sigue llegando a ellos.
- **Personalizado:** modelo principal, respaldo (activado o no) y razonamiento de cada función. Solo se ofrecen los
  modelos compatibles con esa función y los niveles que acepta el modelo elegido.

## Interpretación: IA primero / Clásica

Desde la 1.99.0 este ajuste elige cómo se lee un pedido que el teléfono no entiende completo. **IA primero** (por
defecto) hace una sola llamada, con el modelo de «Extracción de parámetros» o el de «Pedidos complejos», y usa el otro
proveedor solo si esa falla. **Clásica** conserva las etapas anteriores (clasificación, verificación, extracción y
respaldo). En Personalizado, IA primero mira el modelo que le toca a ese pedido, simple o complejo, y lo cuenta en su propia
función (1.104.0). Es temporal y se conserva al cambiar de perfil; «Restaurar» vuelve a IA primero. Ver
[INTERPRETACION-HIBRIDA.md](INTERPRETACION-HIBRIDA.md).

## Garantías

- **Solo local se cumple en el envío**, no en la pantalla. Todo pedido HTTP a un proveedor de IA pasa por
  `ProviderHttp.postReadingHeaders`, y el socket de Live pasa por `GeminiLiveTranscriber`. Los dos llaman a
  `AiModelCenter.requireRemote()`. Si el perfil es Solo local, el pedido se corta antes de que salga un byte
  (`HealthCode.DISABLED`). Si la configuración guardada todavía no se leyó, la guardia la lee antes de decidir.
- **Combinaciones incompatibles imposibles:** `AiModelCatalog.sanitize` cambia por el recomendado un modelo
  desconocido o incompatible, sea de un respaldo, de una versión vieja o de un valor dañado. También descarta un
  respaldo igual al principal o incompatible, y ajusta el razonamiento a uno que el modelo acepte. Las reglas del
  teléfono nunca son respaldo.
- **Sin atajos de seguridad:** la verificación semántica no tiene opción «apagada» en ningún perfil. Si no se puede
  correr, cuenta como fallida, nunca como confirmada. El centro no toca confirmaciones, autorizaciones de contexto ni
  el umbral de Decisions.
- **Probar** manda un texto de ejemplo fijo, nunca algo tuyo, por los mismos clientes que un pedido real. No ejecuta,
  no envía, no guarda nada y no cuenta en el Centro de salud. La voz se prueba en el Centro de salud, que ya tiene sus
  propias pruebas.

## Respaldo y plazos

Una sola política decide qué hacer cuando un modelo falla: `ai/AiRecovery.kt`. La usan Decisions, la extracción de
parámetros, la verificación y la interpretación alternativa de Groq, la reescritura de dictados, la lectura de
contexto e imágenes y la transcripción.

**Categorías.** Cada error de un proveedor cae en una sola (`AiFailure`): clave o acceso, cuota, conexión, tiempo de
espera, modelo inexistente, formato inválido, generación interrumpida, rechazo semántico, solicitud rechazada,
problema del servicio, pedido inválido, desactivado, suspendido por el circuito, presupuesto agotado, cancelado y
conexión anterior caída.

**Cuándo responde el respaldo** (`AiRecoveryPolicy.allowsNext`):

| Siguiente modelo | Se consulta después de |
| --- | --- |
| Del **mismo proveedor** | Solo un modelo inexistente: el proveedor rechazó ese modelo por su nombre. La clave, la cuota, la conexión, el tiempo y los 5xx no están probados como causas de un solo modelo, así que repetir la llamada con la misma clave solo repetiría la falla. |
| De **otro proveedor** | Cualquier falla técnica: tiene su propia clave, su propio servidor y sus propios límites. |
| **Del teléfono** (Vosk) | Cualquier falla técnica, salvo una solicitud que el proveedor rechazó como tal, que el reconocedor local no arreglaría. |

Nunca después de una cancelación, un rechazo semántico (una verificación que dice «no», una propuesta que las
comprobaciones locales rechazan), un pedido inválido o un presupuesto agotado.

**Qué queda si nadie responde** (`AiRecoveryPolicy.disposition`): ante una cuota o un circuito abierto, **esperar**.
El pedido se conserva y nada se reintenta solo. Ante un rechazo semántico o un pedido inválido, **pedir una
aclaración**. Ante cualquier otra falla, **conservar el pedido** para reintentarlo o decidir a mano. Nunca se entrega a
ningún destino por una falla técnica.

**Circuitos.** Siguen siendo los mismos (`DecisionsCircuitBreaker`, los de modelo de `GeminiTransport` y los de
transcripción). Ahora leen una sola tabla, `AiCircuitPolicy`, que conserva a propósito las diferencias de cada
servicio:

- Decisions se cierra ante una respuesta que no es una caída, como una clave rechazada. El panel informa ese error; no
  queda oculto tras una suspensión. Un presupuesto agotado (`BUDGET_EXHAUSTED`) no cuenta ni a favor ni en contra: el plazo
  del pedido se terminó antes de llamar. Un tiempo de espera real sí cuenta como falla (1.104.0).
- Los circuitos de Gemini en el transporte solo se abren por cuota. Sus caídas las cuenta el circuito de Decisions,
  que también observa la extracción, así que una sola falla nunca abre dos circuitos.
- El de Groq se abre ante una clave rechazada (5 min) y un modelo que no sirve (1 min). Las fallas de red, tiempo y
  5xx cuentan para abrirlo después de dos seguidas, o lo abren por el `Retry-After` que mandó el proveedor.
- Transcripción mantiene abierta una clave rechazada hasta que cambia la clave, y no cuenta una solicitud rechazada.

- Ninguno cuenta una **conexión anterior caída** (`STALE_CONNECTION`, 1.113.1): un tiempo agotado sobre una conexión
  reutilizada que no devolvió ningún encabezado. No dice nada del proveedor. El pedido siguiente sale por una conexión
  nueva, y ahí un proveedor lento sí cuenta. El otro proveedor responde igual.

**Conexiones que mueren en silencio** (`ConnectionFreshness`, 1.113.1). Una conexión guardada puede dejar de funcionar
sin aviso, por ejemplo mientras el teléfono duerme. Hay tres defensas, para todos los clientes HTTP de la app:

- Antes de cada llamada se cierran las conexiones ociosas si ese servidor no responde nada desde hace más de 30 s. El
  reloj cuenta el tiempo de suspensión.
- Después de un tiempo agotado, o de una cancelación sin respuesta, la llamada siguiente también las cierra. Así Groq
  sale por una conexión nueva en el mismo pedido en que falló Gemini.
- La lectura de una respuesta vence 250 ms antes que el presupuesto (menos en los plazos de menos de 1,25 s). Entonces
  OkHttp comprueba la conexión y la descarta si no contesta, sin cortar una sana que otra llamada esté usando.

No se cortan llamadas en curso y ningún pedido se envía dos veces. Los plazos totales no cambian.

**Presupuesto de extremo a extremo** (`AiDeadline`, `AiBudgets`). Cada pedido tiene un plazo total que viaja en su
corrutina. Todos los modelos de todas las etapas lo comparten: el respaldo usa **lo que queda**, nunca una ventana
nueva completa. Si queda menos de medio segundo, no se manda ninguna llamada que no podría terminar. Con más de un
modelo posible, el primero puede usar como mucho el 60 % de lo que queda, para que el respaldo tenga tiempo real.

| Tipo de pedido | Presupuesto total |
| --- | --- |
| Orden (clasificación, verificación, extracción, interpretación alternativa) | 12 s, como antes |
| Reescritura de un dictado | 24 s + 0,8 s por cada 1000 caracteres, hasta 40 s, para todos los modelos juntos (antes eran 20 s por modelo: hasta 40 s también con un texto corto) |
| Lectura de un texto compartido | 12 s (antes, 10 s por modelo) |
| Lectura de una imagen | 20 s (antes, 10 s por modelo, igual que un texto) |
| Transcripción | El presupuesto de cadena que ya aplicaba Transcripción: escala con la duración del audio |

La cancelación sigue siendo la de la corrutina del pedido. Una respuesta que llega después de una cancelación o del
fin del plazo se descarta (`ensureActive` en cada etapa) y nunca cuenta como falla del proveedor.

**En el centro de modelos.** Debajo de la cadena configurada, cada función con respaldo dice cuándo se consulta ese
respaldo, con la misma regla que aplica el cliente.

## Configuración por pedido

Cada pedido empieza con una **configuración efectiva** (`AiRequestConfig`): perfil, modelos habilitados, principal y
respaldo, razonamiento, política de recuperación (`AiRecoveryPolicy`) y presupuesto (`AiDeadline`). El coordinador la
toma una vez al empezar, y todas las etapas del mismo pedido planifican con ella (`AiModelCenter.requestPlan`):
clasificación, verificación, extracción e interpretación alternativa. Un cambio en Ajustes vale desde el pedido
siguiente y nunca a mitad de camino. La reescritura y el contexto leen el plan una vez por pedido.

**Excepción: la privacidad.** Pasar a **Solo local** se aplica en el acto, también con un pedido en curso. La
configuración vigente gana sobre la del pedido, y la guardia de envío (`requireRemote`) ya cortaba cualquier llamada
remota.

**Corrección (Gemini Decision 2, PR 1).** `AiModelCenter.decisionsModels(legacy, config)` recibía la configuración del
pedido pero planificaba con la vigente: si Ajustes cambiaba mientras se interpretaba, Decisions podía usar modelos de
la configuración nueva. Ahora planifica con la que recibe (`AiModelPlanner.plan(CLASSIFICATION, config)`). Las pruebas
`GeminiRobustnessTest` cambian Ajustes mientras Decisions responde y comprueban que la clasificación y la extracción
del mismo pedido usan los modelos con que empezó, que el siguiente pedido ya usa los nuevos y que **Solo local** corta
la extracción en curso.

## Rechazos de seguridad

Un rechazo de seguridad del proveedor no es una falla técnica (`AiFailure.SAFETY_BLOCK`, `HealthCode.SAFETY_BLOCK`).
`ProviderSafety` lo reconoce en un solo lugar:

- Decisions: HTTP 400 con `error.code` = `safety`, `prohibited_content`, `blocklist`, `image_safety` o
  `content_blocked`, sin respuestas (documentación de la Decisions API, leída el 17/12/2026). Antes se trataba como
  «solicitud rechazada» y el coordinador probaba con Groq.
- generateContent (extracción, reescritura, contexto): `promptFeedback.blockReason`, o un `finishReason` de seguridad
  (`SAFETY`, `PROHIBITED_CONTENT`, `BLOCKLIST`, `SPII`, `IMAGE_SAFETY`, `RECITATION`).
- Groq: `finish_reason` = `content_filter`.

Es definitivo: `AiRecoveryPolicy` no pasa a otro modelo, a otro proveedor ni al teléfono, aunque la extracción de Groq
ya se hubiera adelantado en paralelo (su resultado se descarta). Tampoco se ofrece la tarjeta de destino: el pedido se
muestra con el motivo para que la persona lo reformule. No abre ni cierra circuitos.

## Clases de error

`AiFailure.kind` agrupa cada falla en una clase que el diagnóstico muestra por separado: **transporte** (clave, cuota,
conexión, tiempo, conexión anterior caída, modelo rechazado, solicitud rechazada, servidor, circuito), **respuesta inválida** (formato,
generación interrumpida), **rechazo semántico**, **rechazo de seguridad del proveedor** y **detenido por Insto**
(pedido inválido, desactivado, presupuesto agotado, cancelado).

## Independencia entre proveedores

El orden de preferencia es este:

1. Resolución determinista del teléfono.
2. Correcciones, frases y patrones aprendidos.
3. El proveedor remoto apropiado y disponible.
4. Un respaldo, solo cuando corresponde (`AiRecoveryPolicy`).
5. Una aclaración, o conservar el pedido.

- **Gemini desactivado o sin clave, y Groq con su clave:** antes, lo que el teléfono no entendía quedaba sin
  clasificar y la persona elegía el destino. Ahora GPT-OSS 20B lo interpreta directamente, en **una** llamada, sin
  esperar un fallo previsible de Gemini. Sus propuestas siguen pasando por la verificación final y la confirmación
  (un plan, nunca una ejecución directa). Un destino que propone Groq solo es una sugerencia para confirmar: no tiene
  probabilidades calibradas.
- **Gemini degradado o con el circuito abierto:** como antes, el respaldo responde enseguida, sin esperar la falla.
- No cambia nada si la clasificación se fijó a mano en «Reglas del teléfono»: eso es una elección, no una caída. Lo
  mismo con **Rápido**, que desactiva la interpretación alternativa, y con **Solo local**.
- Nunca se agrega una consulta especulativa: el respaldo directo reemplaza a Decisions, no se suma.

## GPT-OSS 20B

Sigue siendo el modelo de verificación e interpretación alternativa. Se ajustó cada función por separado:

- **Verificación:** prompt corto, esquema estricto de un solo campo (`confirmed`), 192 tokens. No cambió.
- **Interpretación alternativa con una elección conocida** (Decisions ya eligió, por ejemplo, `timer`, y la extracción
  de Gemini falló): el esquema se reduce a ese comando, sin los tipos externos ni los intents del registro, que el
  coordinador rechazaría igual para esa elección. El prompt de sistema baja de unos 13 000 a unos 4 000 caracteres
  (`ProviderIndependenceTest.aKnownChoiceSendsOnlyItsSchema`). Una respuesta `intent` fuera de ese esquema se rechaza.
- **Interpretación alternativa sin elección** (varios pasos, borrador, workflow o Gemini sin clasificar): el catálogo
  completo, como antes.
- **Presupuesto de salida:** gpt-oss cuenta su razonamiento dentro de `max_completion_tokens`. Siguen los 2560 tokens
  para uno o dos pasos, y sube hasta 4096 para secuencias largas o borradores, para que un workflow de diez pasos no
  termine cortado.
- **Validación estricta:** la respuesta tiene que ser un único objeto JSON y nada más. Un texto después del objeto la
  invalida, y una verificación inválida nunca cuenta como confirmación.
- El razonamiento sigue en el nivel configurado (Bajo por defecto). No se cambió sin mediciones reales.

## Guardado, actualización y respaldo

- Se guarda en el DataStore del asistente, clave `ai_models`: JSON con ids estables, perfil y elecciones manuales.
- **Actualización:** una instalación que nunca guardó nada acá y había elegido a mano un motor de transcripción o
  Whisper Large V3 empieza en **Personalizado**, con lo mismo que usaba. Las demás, en Automático. Un «Modelo de
  Decisions = Decision 1» guardado antes del centro sigue valiendo hasta el primer cambio en el centro.
- **Exportar y restaurar:** `ai_models` está en `BACKUP_KEYS` y en el esquema de la sección Asistente. Se valida al
  restaurar (JSON de hasta 8 KiB con un perfil conocido), y los modelos fuera del catálogo se descartan al leer.
- **Restaurar configuración recomendada** vuelve a Automático y borra las elecciones manuales. Los ajustes propios
  de Transcripción no se tocan.

## Diagnóstico

**Una sola prueba (`AiProbe`).** «Probar conexión de Gemini» (Ajustes de IA), «Probar IA» (Centro de salud) y «Probar»
(Modelos de IA) usan los clientes de producción tal como los arma el panel (`GeminiSettings.decisionsClient()`, con el
plan del centro) y describen el resultado con las mismas palabras: **modelo configurado** (el primero del plan),
**modelos solicitados** (los que recibieron un pedido HTTP, en orden), **modelo que respondió**, **motivo del
respaldo** y, si falló, la **clase de error**. Antes, «Probar IA» y el Laboratorio armaban el cliente con el modo
anterior al centro, y «Probar» leía el último modelo de un contador global que otro pedido podía mover.

Los datos salen de `AiCallTrace`: `GeminiTransport` registra cada pedido HTTP (modelo, latencia, falla y tokens que
informa el proveedor) solo dentro de una traza. Nunca guarda texto, claves ni cuerpos, y nunca se persiste.

Las pruebas corren aisladas como el Laboratorio (`Simulation`): no mueven contadores, observaciones de salud, circuitos
ni la memoria de modelos rechazados del panel.

Para cada función, en «Opciones avanzadas», se muestra: el modelo configurado, el último que respondió, la
disponibilidad (por las claves guardadas, sin consultar la red), la latencia media, la tasa de éxito y el motivo del
último cambio de modelo. Los números de texto salen de `AiFunctionStats`, que se alimenta en los mismos puntos que ya
medían los clientes. Los de voz salen de `TranscriptionDiagnostics`. Ninguna llamada periódica, nada persistido, sin
texto ni claves.

## Cómo se pregunta a Decisions

Una categoría y una pregunta de seguridad por pedido: la arquitectura clásica, única desde 1.91.0. La multidimensional
(siete preguntas en el mismo pedido y una política en el teléfono) fue experimental y se retiró. El motivo es la prueba
completa del 22/12/2026: en destino, clásica 295 de 300 y multidimensional 293 de 300; en tareas del agente, clásica
50 de 50 y multidimensional 45 de 50. Una configuración o un respaldo que la nombra se lee igual: esa clave se ignora y
se conserva lo demás.

## Pendiente

- Medir con claves reales la latencia y el acierto de GPT-OSS 20B con el esquema reducido y el directo sin Gemini
  (Laboratorio, Comparación de proveedores), y si los presupuestos de tokens alcanzan con razonamiento Medio.
- **Gemini Helium:** ya está en el catálogo (ver arriba). Falta confirmar la llamada con una clave real y correr la
  «Comparación de extracción» antes de decidir si pasa a ser el recomendado de alguna función.
- Separar clasificación y enrutamiento en llamadas distintas solo si las mediciones de Decisions lo justifican.
