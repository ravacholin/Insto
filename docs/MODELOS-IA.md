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
| Extracción de parámetros | Gemini 3.5 / 3.1 Flash-Lite, Gemini 4 Hydrogen, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Verificación semántica | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Pedidos complejos (varios pasos o borrador) | Gemini 3.5 / 3.1 Flash-Lite, Gemini 4 Hydrogen, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Interpretación alternativa | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Reescritura de dictados | Gemini 3.5 / 3.1 Flash-Lite, Gemini 4 Hydrogen, GPT-OSS 20B | 3.5 → GPT-OSS 20B |
| Contexto e imágenes | Gemini 3.5 / 3.1 Flash-Lite, Gemini 4 Hydrogen | 3.5, sin respaldo |
| Transcripción de archivos | Gemini Transcribe 1, Whisper Turbo / Large V3, Vosk | Transcribe 1 → Whisper Turbo |
| Reconocimiento en directo | Gemini Transcribe Live 1 | Live 1 |
| Reconocimiento offline | Vosk | Vosk |

Automático usa **exactamente** los modelos y niveles que Insto ya usaba antes del centro. Quien no abra esta sección
no nota ningún cambio. Todos los predeterminados son de proveedores con plan gratuito (Gemini y Groq).

Clasificación y enrutamiento son hoy **la misma llamada** a Decisions. Por eso el enrutamiento muestra «la misma
consulta que clasificación» en vez de un selector que no cambiaría nada. Separarlos es parte de la independencia de
proveedores.

## Gemini 4 Hydrogen

Verificado el 16/12/2026 en la documentación oficial (aistudio.google.com/docs/models, /docs/models/gemini-4-hydrogen,
/docs/thinking y /docs/pricing):

- **Id:** `gemini-4-hydrogen`, estable. No hay id de vista previa ni alias.
- **Entrada:** texto, imágenes, video, audio y documentos (PDF, Office, OpenDocument). **Salida:** texto. Admite
  salida estructurada y llamadas a funciones.
- **Razonamiento:** `thinking_level` acepta `low`, `medium`, `high` y `xhigh`. El valor predeterminado de Google es
  `high`. **No admite `minimal`** ni apagarlo. Google advierte que `xhigh` puede agotar `max_output_tokens` en pedidos
  simples, como extraer JSON. Insto lo ofrece en «Bajo» por defecto, que es el más rápido que acepta. Si se elige
  «Mínimo», se convierte en «Bajo», nunca en un valor que Google rechace.
- **Costo:** está en el plan gratuito de la Gemini API, con límites que se ven en AI Studio. La documentación no
  publica la tabla de RPM y RPD. En el plan pago cuesta USD 1,50 la entrada y USD 7,50 la salida por millón de tokens.
  El razonamiento se cobra como salida. Es unas cinco veces más caro que 3.5 Flash-Lite (USD 0,30 y 2,50).
- **Contexto:** 1.048.576 tokens. La salida máxima es de 65.536 tokens.
- **En Insto:** se puede elegir en Personalizado para extracción, pedidos complejos, reescritura y contexto e
  imágenes, como principal o como respaldo. **No es predeterminado:** Google lo describe para «coding and agentic
  workflows», y la guía de modelos sigue proponiendo 3.5 Flash-Lite para procesar datos simples. No se cambia un
  predeterminado sin medirlo con los pedidos de Insto (`PillPipelineBenchmarkTest` y el Laboratorio).
- **Sin verificar con la API real:** las páginas de razonamiento muestran ejemplos con la Interactions API. Insto lo
  llama por `generateContent`, con `thinkingConfig.thinkingLevel`, como a los Gemini 3. Hay que confirmarlo con
  «Probar» y una clave real. Tampoco se midió si el presupuesto de salida de la extracción (2048 tokens) alcanza con
  `high` o `xhigh`.

## Perfiles

- **Automático (recomendado):** los modelos recomendados. Usa el respaldo cuando el principal no está disponible.
  Elige el modelo de pedidos complejos cuando el pedido tiene varios pasos o un borrador en curso.
- **Rápido:** los mismos modelos, con el razonamiento más bajo que acepta cada uno. Desactiva la interpretación
  alternativa, que es una llamada adicional. Fija Whisper Turbo. **La verificación semántica sigue activa.**
- **Solo local:** clasificación, extracción y pedidos complejos usan solo las reglas del teléfono, y la transcripción
  usa solo Vosk. Lo que necesita un modelo remoto (reescritura, contexto, transcripción en directo) queda desactivado
  y lo dice. Solo cambian los modelos que usa Insto: lo que mandás a ChatGPT o a tu agente sigue llegando a ellos.
- **Personalizado:** modelo principal, respaldo (activado o no) y razonamiento de cada función. Solo se ofrecen los
  modelos compatibles con esa función y los niveles que acepta el modelo elegido.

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
problema del servicio, pedido inválido, desactivado, suspendido por el circuito, presupuesto agotado y cancelado.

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
  queda oculto tras una suspensión.
- Los circuitos de Gemini en el transporte solo se abren por cuota. Sus caídas las cuenta el circuito de Decisions,
  que también observa la extracción, así que una sola falla nunca abre dos circuitos.
- El de Groq se abre ante una clave rechazada (5 min) y un modelo que no sirve (1 min). Las fallas de red, tiempo y
  5xx cuentan para abrirlo después de dos seguidas, o lo abren por el `Retry-After` que mandó el proveedor.
- Transcripción mantiene abierta una clave rechazada hasta que cambia la clave, y no cuenta una solicitud rechazada.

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

Para cada función, en «Opciones avanzadas», se muestra: el modelo configurado, el último que respondió, la
disponibilidad (por las claves guardadas, sin consultar la red), la latencia media, la tasa de éxito y el motivo del
último cambio de modelo. Los números de texto salen de `AiFunctionStats`, que se alimenta en los mismos puntos que ya
medían los clientes. Los de voz salen de `TranscriptionDiagnostics`. Ninguna llamada periódica, nada persistido, sin
texto ni claves.

## Pendiente en los PR siguientes

- **Independencia de proveedores:** separar clasificación y enrutamiento en llamadas distintas y sumar al catálogo
  modelos de otros proveedores por función. Solo con modelos gratuitos como predeterminados.
- **Gemini 4 Hydrogen:** ya está en el catálogo (ver arriba). Falta confirmar la llamada con una clave real y medir
  latencia y aciertos con los pedidos de Insto antes de decidir si pasa a ser el recomendado de alguna función.
- Usar latencia y disponibilidad medidas para que Automático elija entre modelos equivalentes. Hoy elige por tarea y
  disponibilidad (respaldo), con los modelos de siempre.
