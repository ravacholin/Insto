# Auditoría 2026-12: plan en cinco etapas

Referencia: `d054bea` (PR #259 a #263). Cinco PR independientes y secuenciales, cada uno desde `main` actualizado,
con su baseline antes y sus pruebas, compilación y lint después. Ninguna etapa se integra con regresiones nuevas.

| Etapa | Tema | Estado |
| --- | --- | --- |
| 1 | Prevención de regresiones: baseline del nivel informativo, triage, pruebas de la pill, benchmarks, promociones | este PR |
| 2 | Robustez de la ejecución: `dispatchBackgroundAction()`, `ActionExecutionLedger`, `PanelHistory`, `ActionResources` | pendiente |
| 3 | Segundo plano: `BackgroundScope.kt`, `BackgroundWork.kt` y consumidores | pendiente |
| 4 | Persistencia: `DurableFiles.kt` y consumidores | pendiente |
| 5 | `MainViewModel` → `RequestRoutingCoordinator` | pendiente |

## Etapa 1

Detalle de la auditoría, la baseline y las pruebas nuevas: [`TESTING.md`](TESTING.md), «Baseline del nivel
informativo».

Medición de referencia (`PillPipelineBenchmarkTest`, una corrida en la nube de Claude Code, JVM 21 con Robolectric,
SDK 36; 5 de calentamiento y 30 medidas). Sirve para comparar commits en la misma máquina, no son latencias del
teléfono:

| Etapa medida | Mediana | p90 | Notas |
| --- | --- | --- | --- |
| `apertura` (ViewModel nuevo hasta grabar) | 6,8 ms | 9,9 ms | captura simulada |
| `interpretacion` (131 textos del corpus) | 30,6 ms | 38,1 ms | 66 locales; ~234 µs por texto |
| `ejecucion` (temporizador: iniciar y cancelar) | 2,3 ms | 3,6 ms | incluye la escritura del almacén |

### Riesgos y observaciones para las etapas siguientes

- **Etapa 2.** `dismissFloatingAssistant()` deja `mode = RECORDING` cuando se cierra grabando (solo `SENDING` vuelve a
  `IDLE`); la pill termina su ventana y no se ve, e Inicio usa `dismissHomeRequest()`, que sí lo limpia. Con la
  sesión compartida entre la pill e Inicio (1.63.0) conviene confirmar que ningún camino reabre ese estado.
- **Etapa 2.** El gancho de pruebas de `InstinctPlanEngine` ahora recibe la reserva; los demás ejecutores que reservan
  (`InstinctProposalCenter`, `ChainExecution`, `PanelUndo`) se revisan con el mismo criterio.
- **Etapa 3.** `ProactiveReceiver` corre su trabajo en un `Thread` propio por broadcast (fuera de `BackgroundWork`).
- **Baseline.** 39 fallas conocidas: 23 esperan el WhatsApp anterior a `AgentTransport` (1.67.0) y se convierten de a
  una; 10 por investigar; 2 de UI cambiada (a confirmar); 2 de entorno; 1 obsoleta (un alias nuevo de compartir);
  1 intermitente (`FloatingContextTest.replacingContextInvalidatesAnUnconfirmedCalendar`).
