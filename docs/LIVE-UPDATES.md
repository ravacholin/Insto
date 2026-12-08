# Notificaciones en curso y Live Updates

Insto muestra la cuenta y los botones del temporizador en el panel de notificaciones en todas sus versiones
compatibles de Android. Desde Android 16.1, el sistema también puede mostrar esa misma notificación como
**chip en la barra de estado**. La visibilidad en la pantalla de bloqueo depende de los ajustes del teléfono.

## Cómo funciona

- `phone/LiveUpdates.kt`:
  - `LiveUpdatePlan` (puro, probado en `LiveUpdatePlanTest`): de los ítems de «Ahora», el momento y los ajustes,
    decide el protagonista, el título, el cuerpo, el chip, las acciones, el resumen «+N en curso» y cuándo vence.
  - `LiveUpdates.refresh(context)`: un hilo propio, con las llamadas seguidas colapsadas (150 ms). `publishNow` lo
    hace en el momento, para receivers cuyo proceso puede terminar enseguida (vencimiento, arranque, actualización
    y botones).
  - `LiveUpdatePublisher`: publica, actualiza o cancela. `LiveUpdateReceiver` (no exportado) atiende los botones.
- Fuente única: `NowStripSources.read(context)`. El Live Update es otra vista de los mismos ítems de «Ahora»; no lee
  los almacenes por su cuenta. El único dato nuevo es `NowStrip.Item.conditionShort` («hasta casa»).
- Notificación en curso y silenciosa, ID 52 y categoría «Insto · en curso» (`insto_live`, desde Android 8).
  En Android 16.1 o posterior y cuando el sistema lo permita, Insto llama a `setRequestPromotedOngoing(true)`
  y usa `setShortCriticalText` para el texto fijo del chip. La notificación común está disponible si la promoción falla.
- El tiempo lo cuenta el cronómetro del sistema (`setWhen` + `setUsesChronometer`, con `setChronometerCountDown`
  para los temporizadores). Desde Android 8, `setTimeoutAfter` retira el aviso al vencer. El evento de vencimiento
  actualiza la notificación en todas las versiones.

## Qué entra y qué no

| Entra | No entra |
| --- | --- |
| Temporizador corriendo o pausado | Temporizador que suena (manda `TimerRingingService`, ID 51) |
| Cronómetro corriendo o pausado (si su interruptor está encendido) | Pedidos pendientes |
| Modo temporal con fin | Recordatorios por lugar o por estado |
| Escena con fin | Escena abierta (sin fin) |

Se muestra primero el temporizador que vence antes. Si todos están en pausa, se muestra el que tiene menos tiempo
restante. Cuando no hay temporizadores, se elige el modo o la escena con el fin más próximo y luego el cronómetro.
Los demás se cuentan en el cuerpo («+2 en curso») y siguen disponibles en «Ahora».

## Sin duplicados

- **Modo temporal:** si le toca el chip, usa el mismo ID 43 de `TemporaryModeService`.
- **Temporizador que suena:** `TimerRingingService` muestra sus controles. El aviso en curso pasa al siguiente
  temporizador disponible. Con «+1 min», el temporizador que sonaba vuelve a estar en curso.

## Cuándo se actualiza

Sin sondeo. Se llama a `LiveUpdates.refresh` cuando cambia una fuente: cada guardado de `LocalClockController`
(fuera de su `lock`), `TimerRingingService.stop()`, cada escritura del modo temporal y de la escena (empezar,
corregir, terminar, vencer, reiniciar), el arranque y la actualización de la app (`LocalClockReceiver`, que ya
recibe `BOOT_COMPLETED` y `MY_PACKAGE_REPLACED`), el regreso a Insto y los interruptores de Ajustes.

## Botones y toque

- Temporizador: «Pausar», «+1 min», «Cancelar». En pausa se ve el tiempo restante con «Seguir» y «Cancelar».
  Todas las acciones pasan por `LocalClockController.control`.
- Cronómetro: «Pausar» / «Seguir», «Poner en cero» (sin confirmación: es un botón explícito).
- Modo: «Terminar», como el botón de su notificación (`TemporaryModeManager.end(force = true)`). Escena:
  `SceneRunner.end(nombre)`.
- Los `PendingIntent` son inmutables y llevan la acción y el ID del ítem en el `data`, para que no se pisen.
- Tocar la notificación abre el Inicio de Insto, donde está la franja «Ahora». No se usa `EXTRA_NOW_ACTION`: en el
  panel ese extra ejecuta la acción del ítem (cancela el temporizador, termina el modo).

## Ajustes y diagnóstico

- Ajustes › Activación › En la barra de estado tiene un interruptor general y uno para el cronómetro.
- Ajustes y Centro de salud indican si Android bloquea las notificaciones de Insto o la categoría «Insto · en curso».
  Desde Ajustes se puede pedir permiso o abrir los ajustes de la app o de la categoría según corresponda.
- Cuando el aviso está habilitado, el Centro de salud indica si Android puede mostrar el chip o si corresponde
  una notificación común. Al volver de Ajustes, Insto actualiza el aviso con los permisos vigentes.
