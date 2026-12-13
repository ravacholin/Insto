# Enrutamiento externo: cifras (1.83.0)

Todas las cifras son simuladas y reproducibles en la JVM, con respuestas de Decisions fijadas por la prueba (un
oráculo, no un modelo). No hay mediciones en un teléfono real ni de precisión de Gemini en este documento.

## Corpus de los ejemplos del pedido

`SemanticRoutingTest.corpusSummaryCountsWhereEachRequestWasDecided`: los 17 ejemplos de la especificación.

| Dónde se decidió | Pedidos |
| --- | ---: |
| Acción local directa (volumen, música, clima, agenda) | 4 |
| Aclaración local (alarma sin hora) | 1 |
| Rechazo local (prohibición, pedido mixto) | 2 |
| Destino por regla local, sin Gemini (ChatGPT o Dot) | 7 |
| Destino por Decisions, entrega automática | 2 |
| Por decidir por Decisions (tarjeta) | 1 |
| **Llamadas a Decisions** | **3 en 17 pedidos (0,18 por pedido)** |

Ningún pedido llamó a Decisions más de una vez. Los cuatro comandos locales, la prohibición, el pedido mixto y los
siete reconocidos en el teléfono no llamaron a Gemini.

Reproducir:

```sh
scripts/test.sh SemanticRoutingTest
grep -o 'EXTERNAL_ROUTING[^<]*' app/build/test-results/testDebugUnitTest/TEST-com.example.phone.SemanticRoutingTest.xml
```

## Umbrales

`ExternalRoutingPolicy`: automática desde 0,95 con margen 0,5 sobre la segunda categoría, confirmación entre 0,85 y
0,95, elección por debajo. Son iniciales. Para ajustarlos hace falta, en el Centro de salud, la proporción de
entregas automáticas que la persona corrige (`ROUTE_CORRECTED` frente a `ROUTE_AUTO`) y de tarjetas confirmadas sin
cambio (`ROUTE_CONFIRMED`). Pendiente: no hay todavía datos de uso real.

## Contadores del teléfono

`LocalCounters` (solo números, nunca el texto): `ROUTE_EXPLICIT`, `ROUTE_LEARNED`, `ROUTE_LOCAL_RULE`,
`ROUTE_CHATGPT`, `ROUTE_DOT`, `ROUTE_AMBIGUOUS`, `ROUTE_FALLBACK`, `ROUTE_FAILURE`, `ROUTE_AUTO`, `ROUTE_CONFIRMED`,
`ROUTE_CORRECTED`, `ROUTE_LEARNED_SAVED`, `CHATGPT_OPENED`, `CHATGPT_PREPARED`, `CHATGPT_SENT`, `CHATGPT_UNCERTAIN`,
`CHATGPT_FAILED`. Las llamadas a Decisions y la latencia de clasificación siguen en `GeminiDiagnostics`; las
entregas al Dot, en el seguimiento de `DotRequestTracking`.
