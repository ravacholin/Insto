# Insto Assurance

Desde la 1.59.0. Que el resultado de cada acción diga la verdad: **ejecutada no es lo mismo que completada**, la
recuperación nunca duplica efectos y todos los recorridos (orden suelta, cadena «… y …», workflow del panel, rutina de
Instinct) usan el mismo criterio. No agrega estados: traduce los que ya existían.

## Un solo criterio

`phone/ActionAssurance.kt` es la única traducción de `PhoneActionResult` (+ `Observation` cuando la hay):

| Pieza existente | Qué aporta |
|---|---|
| `PhoneActionOutcome` + `effectUnverified` | lo que dijo la acción; `REJECTED` + `effectUnverified` = posiblemente aplicada |
| `OutcomeVerdict` / `ActionOutcomeRules.judge()` | lo observado: verificada, no lograda, no observable, indeterminada |
| `DispatchState` (`ActionExecutionLedger`) | si se puede repetir: nunca después de `DISPATCHED_UNCERTAIN` |
| `StepStatus` (`WorkflowRunner`) | el paso de un compuesto |
| `ExecutionState` (diario de Instinct) | lo que queda registrado |

- `ActionAssurance.stepStatus(result)`: lo usa `WorkflowRunner.accept()` (workflow del panel, cadena y rutina de
  Instinct). Una falla con efecto sin verificar es `UNCERTAIN`, nunca `FAILED`, así que «Reintentar» no la alcanza.
- `ActionAssurance.chainMark(result, observation)`: la marca de la tarjeta de la cadena («?» y no «✗»).
- `ActionAssurance.ackKind(result, needsUser)`: `InstinctAck.kindOf`; el acuse sale `#insto-incierto`.
- `ActionAssurance.dispatch(result, observation)`: `DispatchState.of(result)` refinado por lo observado.

### Ciclo de vida, con lo que ya existe

interpretada (`InterpretationResult`) → validada (`SemanticCommandGuard`) → admitida (`ActionResources`) →
despachada (`ActionExecutionLedger.Ticket`, write-ahead de `PanelHistory`) → pendiente de observación
(`OutcomeSettling`, tarjeta «Comprobando…») → verificada (`VERIFIED`) / delegada (`HANDOFF` + `NOT_OBSERVABLE`) /
no observable / incierta (`INDETERMINATE`, `UNCERTAIN`) / fallo confirmado (`NOT_ACHIEVED`) / cancelada (`CANCELLED`).

Android aceptó el intent ≠ la app se abrió ≠ la operación fue solicitada ≠ el efecto se observó. Abrir una app nunca
confirma otra operación (la tarjeta lo dice). A lo que solo se puede delegar no se le pide verificación.

### Por qué los tres compuestos siguen distintos ante un paso incierto

- **Cadena**: la persona mira el panel; el paso queda «?» y sigue el próximo, porque todos se confirmaron juntos. Un
  paso **fallido** detiene la cadena.
- **Workflow del panel**: espera «Continuar» explícito. Es largo y persistido; puede retomarse con el panel cerrado.
- **Rutina de Instinct**: se detiene. Nadie mira e Instinct no puede responder.

## Políticas por capacidad

`OutcomeSettling.policy(command)` (no hay catálogo nuevo): evidencia que confirma, si es observable, plazo de espera,
reintento (`AUTOMATIC_ONCE`, `ON_REQUEST`, `NEVER`), si se puede deshacer (`ResultUndoPolicy`) y si el último paso es
de la persona.

| Capacidad | Evidencia | Reintento |
|---|---|---|
| Volumen absoluto, linterna, modos de sonido, No molestar | lectura de Android | automático, una vez |
| Volumen relativo («subí»), modos temporales, temporizadores y cronómetro propios, escenas | lectura propia | nunca |
| Spotify / música, pausa | sesión multimedia | a pedido |
| Alarmas del Reloj, llamadas, mensajes, Omniremote, órdenes de Instinct | ninguna fiable | nunca |
| Calendario | fila del calendario | nunca |
| Abrir una app | ninguna más allá de abrirla | a pedido |

## Recuperación acotada

`ActionAssurance.cause()` clasifica primero (permiso, recurso ocupado, app iniciándose, servicio no disponible,
conexión cortada, estado desactualizado, fallo definitivo, no observable, posiblemente ejecutada, cancelada).
`ActionAssurance.recovery()` decide:

- Reintento automático **solo** para `AUTOMATIC_ONCE`, **una vez**, con el mismo objetivo, cuando la lectura muestra que
  nada cambió (`untouched`: un valor distinto es un cambio manual o de Android y no se pisa) y el pedido sigue vigente.
  Corre dentro de la misma reserva de `ActionResources`, después de mostrar «Comprobando…»: no demora la acción.
- Nunca después de `DISPATCHED_UNCERTAIN` (`ActionExecutionLedger.lastState`), ni para mensajes, llamadas, alarmas,
  temporizadores, eventos u Omniremote. Un timeout no prueba que no ocurrió.
- Un pedido nuevo invalida la recuperación pendiente (se compara la generación del panel en el hilo principal).

Lo aplica `PanelActionResults` (orden suelta del panel). La cadena y la rutina de Instinct no reintentan solas.

## Contrato común de evidencia

Cada capa conserva sus estados propios; esta tabla fija qué significa cada uno, para que la pill, Main, Actividad,
las notificaciones, la bitácora y la respuesta al agente digan lo mismo. Despachada no es verificada; una acción con
efecto desconocido no se muestra como hecha ni como fallida.

| Significado | Resultado (`PhoneActionOutcome`) | Verificación (`OutcomeVerdict`) | Diario (`ExecutionState`) | Pedido externo (`RouteState`) | Actividad (`RecentActions.Status`) |
| --- | --- | --- | --- | --- | --- |
| Pendiente | `NEEDS_INPUT` | — | `RECEIVED`, `VALIDATED`, `WAITING`, `READY`, `SCHEDULED` | `ASKING`, `QUEUED` | (no se lista) |
| Ejecutando | — | — | `DISPATCHING`, `VERIFYING` (de este proceso) | — | `RUNNING` «En curso» |
| Preparada | — | — | — | `PREPARED`, `OPENED` | — |
| Despachada, sin forma de comprobar | `HANDOFF` | `NOT_OBSERVABLE` | `HANDED_OFF` | `SENT` | `HANDED_OFF` «Se lo pasé a la app» |
| Verificada | `COMPLETED` comprobado | `VERIFIED` | `VERIFIED`, `ANSWERED` | `DELIVERED`, `ANSWERED` | `DONE` «Hecho» |
| Incierta | `UNCERTAIN`, `REJECTED` con `effectUnverified` | `INDETERMINATE` | `UNCERTAIN`; `DISPATCHING`/`VERIFYING` de otro proceso o de hace más de 2 min | `UNCERTAIN` | `UNKNOWN` «No pude confirmarlo» |
| Fallida | `REJECTED` | `NOT_ACHIEVED` | `FAILED` | `FAILED` | `FAILED` «No se pudo» |
| Cancelada | — | — | `CANCELLED`, `EXPIRED` | `CANCELLED` | (el panel no registra cancelaciones) |

Reglas: lo incierto nunca se repite solo (requiere revisión); una fila de ejecución sin veredicto se muestra «en curso»
solo mientras la ejecuta este proceso (`PanelHistoryPolicy.running`); si el proceso muere, la recuperación la deja
`UNCERTAIN`. La respuesta al agente (`ActionOutcomeRules.ack`) usa las mismas cuatro categorías de `OutcomeVerdict`.

## Identidad y correlación (auditoría)

| Identificador | Quién lo usa | Resultado tardío |
|---|---|---|
| generación del panel | `PanelActionResults`, `ChainExecution`, `settleWorkflowStep` | no toca otra tarjeta (`PanelResultGuard`) |
| ticket de `PanelHistory` (+ `epoch`) | fila del historial | asienta solo su fila; tras «Borrar historial» se descarta |
| ticket de `ActionExecutionLedger` | resultado exactamente una vez | un callback duplicado se ignora |
| id de cadena (`chainTicket`) | filas hijas | — |
| `executionId` de Instinct | diario persistido | recuperación al arrancar: `UNCERTAIN` |
| `timerId`, `ModeLease.id` | corrección y verificación | la corrección reemplaza solo esa entidad |

Un resultado tardío que ya no corresponde suma «resultados tardíos que no tocaron otro pedido» en el Centro de salud.

## Métricas (Centro de salud › Métricas y registros › contadores locales)

Acciones verificadas, delegadas o no observables, inciertas, fallos confirmados, recuperadas con un reintento,
reintentos agotados, reintentos evitados por riesgo de duplicar, resultados tardíos, fallos al guardar antes o después
del despacho y verificaciones de más de 2 s. Los fallos de interpretación siguen en los contadores del router y en «Lo
que no entendí»; los de ejecución por capacidad, en el catálogo de salud (`HealthCode`).

## Validación física (Moto g, Android 16)

Lo que solo se simuló en JVM y hay que mirar en el teléfono:

1. «Poné el volumen al 40 %» con auriculares y el límite de seguridad activo: la tarjeta dice «No se pudo» sin
   reintentar en bucle (como mucho un reintento, invisible).
2. «Prendé la linterna» con la cámara abierta en otra app: «No se pudo» o «No pude confirmarlo», sin reintentos
   repetidos.
3. «Activá no molestar» y cambiarlo a mano antes de que termine «Comprobando…»: no se pisa el cambio manual.
4. Una cadena «poné una alarma a las 7 y activá no molestar»: la alarma sale «✓» (entregada), no «Hecho».
5. Un workflow de rutina con un paso que falla: «Reintentar» aparece; con un paso incierto, solo «Continuar».
6. Cerrar el panel mientras dice «Comprobando…» y abrir otro pedido: la tarjeta nueva no cambia sola.
7. Forzar el cierre de Insto a mitad de un workflow: al volver, el paso interrumpido figura incierto y no se repite.
