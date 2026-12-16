# Consolidación de la arquitectura de IA: métricas antes y después

Mismo entorno para cada comparación: contenedor Linux, JDK 21, Android SDK 36.1, Robolectric, `scripts/test.sh`.
Ninguna cifra viene de un dispositivo ni de llamadas reales a Gemini o Groq. Las latencias son las entradas
declaradas del arnés en tiempo virtual (Decisions 700 ms, extracción 900 ms, Groq 800 ms, verificación 400 ms,
error 250 ms): muestran efectos relativos del enrutamiento, no tiempos de red.

## PR 1: políticas de respaldo, disponibilidad y presupuesto global

**Método.** `InterpretationRoutingMetricsTest` (127 pedidos: el corpus `gemini-es-corpus.json` sin contexto más 17
frases rioplatenses), política de especulación predeterminada (`WHEN_DEGRADED`). Se agregaron al arnés p90,
porcentaje de pedidos con respaldo, pedidos resueltos solo en el teléfono, respuestas inválidas y el escenario
`stacked_timeouts` (verificación, extracción y respaldo colgados a la vez). «Antes» = `origin/main` en `62721ba` con
el mismo arnés (sin la línea que pone el plazo). «Después» = esta rama, con cada pedido dentro de su
`AiDeadline` en tiempo virtual.

**Resultado: las nueve filas son idénticas antes y después**, número por número:

| Escenario | Correctas | Inseguras | Parámetros perdidos | Inválidas | Llamadas por pedido | Respaldos (%) | Solo locales | p50 / p90 / p95 con proveedor (ms) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `healthy` | 88/91 | 0 | 0 | 0 | 0.244 | 0.8 | 113/127 | 1100 / 1600 / 1600 |
| `decisions_5xx` | 88/91 | 0 | 0 | 0 | 0.157 | 11.0 | 113/127 | 800 / 950 / 950 |
| `decisions_timeout` | 88/91 | 0 | 0 | 0 | 0.157 | 11.0 | 113/127 | 800 / 4000 / 4000 |
| `decisions_unsupported` | 76/91 | 0 | 0 | 0 | 0.126 | 1.6 | 113/127 | 700 / 700 / 1500 |
| `extraction_5xx` | 88/91 | 0 | 0 | 0 | 0.299 | 6.3 | 113/127 | 1100 / 2650 / 2650 |
| `extraction_timeout` | 88/91 | 0 | 0 | 0 | 0.299 | 6.3 | 113/127 | 1100 / 5500 / 5500 |
| `extraction_5xx_sparse` | 88/91 | 0 | 0 | 0 | 0.283 | 4.7 | 113/127 | 1100 / 2650 / 2650 |
| `all_providers_down` | 75/91 | 0 | 0 | 0 | 0.157 | 11.0 | 113/127 | 1050 / 1050 / 1050 |
| `stacked_timeouts` | 77/91 | 0 | 0 | 0 | 0.378 | 9.4 | 113/127 | 6200 / 12000 / 12000 |

El recorrido de las órdenes no cambia: el plazo total de 12 s ya existía y ningún escenario deja menos de medio
segundo antes de un respaldo. Lo nuevo es que cada etapa lo ve. El respaldo recibe lo que queda en vez de su ventana
de 6 s, y una llamada que no podría terminar no se manda (`GeminiCoordinatorTest.aBudgetAlmostSpentByDecisionsStartsNoFallback`
y `theFallbackGetsWhatIsLeftNotAWindowOfItsOwn`, con reloj virtual). Las 3 falsas negativas de `healthy` son las
mismas que documenta `reliability-before-after.md`.

**Donde sí cambia** (comportamiento determinista, cubierto por `AiRecoveryTest`; los tiempos son los límites
configurados, no mediciones):

| Caso | Antes | Después |
| --- | --- | --- |
| Reescritura en Personalizado con dos modelos de Gemini y clave rechazada (403) | 2 llamadas | 1 llamada |
| Lectura de contexto en Personalizado (3.5 → 3.1) con cuota, red, tiempo o 5xx | 2 llamadas | 1 llamada |
| Reescritura o contexto cuando Google rechaza el modelo por nombre (404) | 2 llamadas | 2 llamadas (sin cambio) |
| Espera máxima de una reescritura corta con Gemini colgado y Groq de respaldo | 20 s + 20 s = 40 s | 24 s en total (Gemini hasta 14,4 s; Groq, lo que queda) |
| Espera máxima de una reescritura de 20 000 caracteres | 40 s | 40 s |
| Plazo de una imagen compartida | 10 s, igual que un texto | 20 s |
| Llamada iniciada con menos de 0,5 s de presupuesto | se mandaba y se cortaba | no se manda |

**Circuitos.** `DecisionsCircuitBreakerTest`, `GeminiTransportTest` y `FallbackAudioTranscriberTest` pasan sin
cambios: la tabla compartida reproduce exactamente las reglas anteriores de cada servicio.

**Pendiente de medir con proveedores reales:** si la cuota de Gemini y Groq es independiente por modelo para la clave
de Insto. Si lo es, una cuota agotada podría justificar el modelo hermano del mismo proveedor. Hoy no se consulta,
porque no hay evidencia.

## PR 2: independencia de proveedores, GPT-OSS 20B y configuración por pedido

**Método.** El mismo arnés y el mismo corpus que el PR 1, con dos escenarios nuevos: Gemini desactivado o sin clave
y Groq con clave, sin el camino directo (`gemini_off_without_direct`, el comportamiento hasta el PR 1) y con él
(`gemini_off`). Las otras nueve filas siguen **idénticas** a las del PR 1: la configuración por pedido y el esquema
reducido no cambian el enrutamiento con los proveedores simulados.

| Escenario | Correctas | Incorrectas aceptadas | Inseguras | Parámetros perdidos | Llamadas por pedido | Llamadas a Groq | Solo locales | p50 / p90 / p95 con proveedor (ms) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Gemini apagado, antes | 75/91 | 12 (sin clasificar: la persona elegía) | 0 | 0 | 0,000 | 0 | 127/127 | — |
| Gemini apagado, después | **88/91** | **0** | 0 | 0 | 0,102 | 13 | 114/127 | 800 / 800 / 800 |

Con Gemini apagado, lo que el teléfono resolvía sigue sin tocar la red (114 pedidos). Los 13 restantes hacen una sola
llamada a Groq, sin Decisions, sin extracción y sin verificación. Las 3 falsas negativas que quedan son las mismas de
siempre (`reliability-before-after.md`).

**Prompts de GPT-OSS 20B** (caracteres del prompt de sistema; determinista, `ProviderIndependenceTest`):

| Interpretación alternativa | Antes | Después |
| --- | --- | --- |
| Elección conocida `timer` | 12 997 | 3 833 (−70 %) |
| Elección conocida `alarm` | 12 997 | 4 074 (−69 %) |
| Elección conocida `calendar` | 12 997 | 3 977 (−69 %) |
| Sin elección, varios pasos, borrador o workflow | 12 997 | 12 997 |

Los tokens reales y la latencia de Groq con el prompt reducido quedan por medir con una clave real.

## PR 3: calibración de Decisions y enrutamiento externo

**Qué cambió.** `ExternalRoutingPolicy` entregaba sin preguntar cualquier elección de ChatGPT o del agente, aunque
Decisions mismo dudara. Ahora usa la línea ya calibrada de `DecisionsPolicy` (0,85, `belowVerification`), sin números
nuevos:

| Confianza de Decisions (mín. de probabilidad y confianza) | Antes | Ahora |
| --- | --- | --- |
| ≥ 0,85 | `AUTO` | `AUTO` (sin cambios: no se agregan confirmaciones en la banda que una acción local verifica) |
| < 0,85 (incluye empates entre ChatGPT y el agente) | `AUTO` | `CONFIRM` con el destino sugerido (`LOW_CONFIDENCE`) |
| `ambiguous`, `unsupported` | `CHOOSE` | `CHOOSE` |

Una condición no frena una consulta ni una tarea (sí una acción del teléfono). Los destinos explícitos, el selector
manual, las correcciones aprendidas, las preferencias autorizadas y las reglas locales no consultan a Decisions ni a
esta política (`ExternalRoutingFlowTest`, `CorrectionPrecedenceTest`). Por qué 0,85 y no 0,95 (el umbral de la
política anterior a #294): entre 0,85 y 0,95 una acción local se verifica con Groq. En destinos externos no hay
verificador, y el dueño pidió no confirmar un destino ya elegido. Pedir confirmación ahí volvería a lo que #294 quitó.

**Arnés de interpretación** (`InterpretationRoutingMetricsTest`, mismo corpus y latencias simuladas): todas las filas
quedan **idénticas** a las del PR 2. Por ejemplo, `healthy/when_degraded` da 88/91 correctas, 0 incorrectas, 0,244
llamadas por pedido y p50/p90/p95 con proveedor de 1100/1600/1600 ms. El oráculo de ese arnés responde con confianza
alta, así que la política no interviene. Tampoco agrega llamadas: decide con la respuesta que ya llegó.

**Laboratorio** (`DecisionsModelComparison`). Al corpus de 36 frases rioplatenses se suman 16 en cuatro grupos nuevos:

- consultas y tareas con condición: «avisame si baja el dólar blue»;
- reformulaciones dentro del mismo pedido: «poneme una alarma a las siete, no, mejor a las siete y media»;
- pedidos compuestos para uno o dos destinos;
- referencias al contexto sin turno previo: «lo mismo pero para el jueves».

En total son 52 frases. El informe agrega, por modelo, qué habría hecho cada política con las mismas respuestas:
entregas sin preguntar, cuántas a un destino equivocado y cuántas confirmaciones de más. `RoutingLabTest` lo
comprueba con un clasificador **guionado**, que es un fixture y no una medición. Con ese guion, la política nueva
convierte en confirmación las 5 tareas mal clasificadas con duda, y 4 de las confirmaciones habrían sido correctas.
Un error con confianza alta pasa igual: ninguna política basada en la confianza lo ve.

**Correcciones aprendidas.** Se resuelven antes que Decisions y no dependen de un modelo: no entran en la comparación
por modelo. Sus pruebas deterministas siguen pasando sin cambios.

**Pendiente de medir con credenciales reales.** No hay cifras de Decision 1 contra Decision 2 en este documento.
Hay que correr Ajustes → Laboratorio → «Comparar modelos de Decisions», que hace 104 pedidos. Hay que registrar acá:

- categoría y destino correctos por grupo;
- negaciones que actuarían y parámetros conservados;
- bandas de confianza;
- la fila «Destino externo» de cada política;
- mediana y p90.

Con esos datos se decide si 0,85 sobra o falta en destinos externos. En el teléfono, la proporción de entregas
automáticas corregidas (`ROUTE_CORRECTED` y `ROUTE_POST_CORRECTION` frente a `ROUTE_AUTO`) dirá si bajaron los
errores de destino. Ninguna de las dos cosas se midió todavía.
