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
