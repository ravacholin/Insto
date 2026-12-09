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

## La barra del temporizador (1.55.0)

- En Android 16 (`SDK_INT >= 36`), un temporizador en curso o pausado suma `Notification.ProgressStyle`: un solo
  segmento tan largo como la duración total (en segundos) y el progreso en lo transcurrido. El cronómetro del sistema
  y el chip siguen igual: la barra es un agregado. Antes de Android 16 no cambia nada.
- Dato: `NowStrip.Item.totalMs`, opcional, que `DayBriefing.timers` completa desde `LocalTimer.durationMs`
  (nunca menor que lo restante). `LiveUpdatePlan.progress` lo convierte en `Progress(totalMs, elapsedMs)`.
- **«+1 min».** Con el temporizador corriendo o pausado, `LocalTimers.add` suma el minuto a `durationMs` y a lo
  restante a la vez: lo transcurrido no cambia y la barra no salta hacia atrás. El «+1 min» de la pantalla que suena
  (`snoozeRinging`) no toca `durationMs`: vuelve a correr con un minuto, así que la barra reaparece con la duración
  original y le queda el último minuto.
- **Un solo segmento.** El almacén guarda la duración con los minutos ya sumados, no cuántos «+1 min» hubo; un
  segmento por minuto agregado necesitaría guardar ese dato nuevo, y esta versión no toca el almacenamiento.
- **Promoción primero.** La barra se pone antes de pedir la promoción. Si con ella la notificación no cumple
  `hasPromotableCharacteristics()`, se vuelve a construir sin la barra; si tampoco, queda la notificación común.
- **Actualización.** Sin sondeo por segundo: la barra se mueve con los eventos de siempre (pausa, «+1 min»,
  cancelación, fin) y, mientras el temporizador corre, se publica otra vez una vez por minuto
  (`LiveUpdates.refreshAt`, en el mismo hilo y con el mismo token que `refresh`, así que cualquier evento la
  reemplaza). En el último minuto no se reprograma: el vencimiento publica. Si el proceso muere, la barra queda donde
  estaba hasta el siguiente evento.

## Qué entra y qué no

| Entra | No entra |
| --- | --- |
| Temporizador corriendo o pausado | Temporizador que suena (manda `TimerRingingService`, ID 51) |
| Cronómetro corriendo o pausado (si su interruptor está encendido) | Pedidos pendientes |
| Modo temporal con fin | Recordatorios por lugar o por estado |
| Escena con fin | Escena abierta (sin fin) |

**Cronómetro aparte (1.59.1).** El cronómetro tiene su propia notificación (ID 53), al lado de la del temporizador,
modo o escena (ID 52), con el texto «En marcha» o «Pausado · 12:03». Se publica primero y en su propio intento: una
falla en la otra no lo oculta. Antes compartía el ID 52, solo aparecía si no había otra cosa y en un moto g con
Android 16 no aparecía nunca. El interruptor «Cronómetro» lo sigue apagando.

Se muestra primero el temporizador que vence antes. Si todos están en pausa, se muestra el que tiene menos tiempo
restante. Cuando no hay temporizadores, se elige el modo o la escena con el fin más próximo.
Los demás se cuentan en el cuerpo («+2 en curso») y siguen disponibles en «Ahora».

## Sin duplicados

- **Modo temporal:** si le toca el chip, usa el mismo ID 43 de `TemporaryModeService`.
- **Temporizador que suena:** `TimerRingingService` muestra sus controles. El aviso en curso pasa al siguiente
  temporizador disponible. Con «+1 min», el temporizador que sonaba vuelve a estar en curso.

## El temporizador que suena (1.54.0)

- **Alarmas exactas.** Insto declara `USE_EXACT_ALARM` (además de `SCHEDULE_EXACT_ALARM`): desde Android 13
  `canScheduleExactAlarms()` da `true` sin pedir nada. Solo una alarma exacta puede arrancar `TimerRingingService`
  desde segundo plano en Android 12 o posterior.
- **Respaldo.** Si Android igual no deja arrancar el servicio (`LocalClockController.startService` devuelve `false`
  y lo anota en el Centro de salud, «Programación de alarmas»), se publica una notificación de respaldo con el
  **mismo ID 51**: categoría «Insto · temporizador (respaldo)», importancia alta, sonido de alarma por defecto
  (`USAGE_ALARM`, insistente hasta 10 minutos) y vibración, pantalla completa a `TimerRingingActivity`, el mismo
  título y los mismos «Detener» y «+1 min». Al abrirse, `TimerRingingActivity` arranca el servicio si falta, y su
  `startForeground` reemplaza el respaldo: nunca hay dos.
- **Wakelock.** Entre la alarma y `TimerRingingService.onStartCommand` se toma un `PARTIAL_WAKE_LOCK`
  («insto:temporizador», 10 s como mucho, `TimerWakeLock`), que se suelta cuando el servicio ya está en primer plano
  y sonando.
- **Arranque de la app.** `InstoApplication.onCreate` llama, fuera del hilo principal, a
  `LocalClockController.rearmOnStart`: si hay temporizadores en marcha o sonando, `rearm()` los vuelve a armar o los
  hace sonar (un proceso que murió mientras sonaba, una detención forzada). `fire()` y `rearm()` comparten el `lock`:
  el que llega segundo encuentra el temporizador ya sonando y no hace nada.
- **Foco de audio.** Cada sesión nueva pide `AUDIOFOCUS_GAIN_TRANSIENT` con atributos de alarma; la música se pausa
  y vuelve sola al soltarlo en `endSession()`. Perder el foco no detiene el sonido.

## Cuándo se actualiza

Sin sondeo (salvo la barra del temporizador, una vez por minuto en Android 16). Se llama a `LiveUpdates.refresh` cuando cambia una fuente: cada guardado de `LocalClockController`
(fuera de su `lock`), `TimerRingingService.stop()`, cada escritura del modo temporal y de la escena (empezar,
corregir, terminar, vencer, reiniciar), el arranque y la actualización de la app (`LocalClockReceiver`, que ya
recibe `BOOT_COMPLETED` y `MY_PACKAGE_REPLACED`), el arranque del proceso con temporizadores en marcha (1.54.0), el
regreso a Insto y los interruptores de Ajustes.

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
