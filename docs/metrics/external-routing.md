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

Desde #294, `ExternalRoutingPolicy` no usa umbrales: una elección de `general_query` o `delegated_task` es `AUTO`.
Lo que protege es la seguridad semántica (`RequestSafetyPolicy`, negaciones de destino), no la confianza. Para evaluar
la precisión hace falta, en el Centro de salud, la proporción de entregas automáticas corregidas (`ROUTE_CORRECTED`
y `ROUTE_POST_CORRECTION` frente a `ROUTE_AUTO`). Pendiente: no hay todavía datos de uso real.

## Contadores del teléfono

`LocalCounters` (solo números, nunca el texto): `ROUTE_EXPLICIT`, `ROUTE_LEARNED`, `ROUTE_LOCAL_RULE`,
`ROUTE_CHATGPT`, `ROUTE_DOT`, `ROUTE_AMBIGUOUS`, `ROUTE_FALLBACK`, `ROUTE_FAILURE`, `ROUTE_AUTO`, `ROUTE_CONFIRMED`,
`ROUTE_CORRECTED`, `ROUTE_LEARNED_SAVED`, `CHATGPT_OPENED`, `CHATGPT_PREPARED`, `CHATGPT_SENT`, `CHATGPT_UNCERTAIN`,
`CHATGPT_FAILED`. Las llamadas a Decisions y la latencia de clasificación siguen en `GeminiDiagnostics`; las
entregas al Dot, en el seguimiento de `DotRequestTracking`.

Desde la consolidación: `ROUTE_CONTINUED` (seguimientos enviados), `ROUTE_POST_CORRECTION` (correcciones después del
envío), `ROUTE_DUPLICATE_AVOIDED` (segundas entregas que se pidió confirmar), `ROUTE_FOLLOW_UP_ANSWERED` (estado o
explicación respondidos en el teléfono), `ROUTE_PATTERN_SAVED` y `ROUTE_SPECULATION_SKIPPED` (extracciones de
respaldo evitadas en pedidos claramente externos). La apertura de ChatGPT se mide en `GeminiDiagnostics`
(`route.chatgpt_open`). Son cifras del teléfono; nada de esto se mide ni se simula en las pruebas JVM.

