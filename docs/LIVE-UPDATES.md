# Live Updates (1.52.0)

Android 16 (API 36) puede mostrar una notificación en curso como **chip en la barra de estado**, en la pantalla de
bloqueo y en la pantalla siempre encendida. Insto lo usa para lo temporal que deja corriendo. En Android 15 o
anterior no se publica nada nuevo.

## Cómo funciona

- `phone/LiveUpdates.kt`:
  - `LiveUpdatePlan` (puro, probado en `LiveUpdatePlanTest`): de los ítems de «Ahora», el momento y los ajustes,
    decide el protagonista, el título, el cuerpo, el chip, las acciones, el resumen «+N en curso» y cuándo vence.
  - `LiveUpdates.refresh(context)`: un hilo propio, con las llamadas seguidas colapsadas (150 ms). `publishNow` lo
    hace en el momento, para receivers cuyo proceso puede terminar enseguida (arranque, actualización, botones).
  - `LiveUpdatePublisher`: publica, actualiza o cancela. `LiveUpdateReceiver` (no exportado) atiende los botones.
- Fuente única: `NowStripSources.read(context)`. El Live Update es otra vista de los mismos ítems de «Ahora»; no lee
  los almacenes por su cuenta. El único dato nuevo es `NowStrip.Item.conditionShort` («hasta casa»).
- Notificación: `setRequestPromotedOngoing(true)`, `setOngoing(true)`, `setOnlyAlertOnce(true)`, título siempre,
  `setShortCriticalText` para el chip fijo. Sin `setColorized`, vistas propias, resumen de grupo ni `ProgressStyle`.
  Canal «Insto · en curso» (`insto_live`), importancia por defecto, sin sonido ni vibración. ID propio 52.
- El tiempo lo cuenta el cronómetro del sistema (`setWhen` + `setUsesChronometer`, con `setChronometerCountDown`
  para los temporizadores): nada se sondea. Lo que corre con fin real lleva `setTimeoutAfter`: se borra solo y el
  evento que sigue (la alarma del temporizador, el fin del modo o de la escena) vuelve a publicar.
- Sin color: el ícono es el glifo monocromo `ic_insto_live`. `Signal` en el último minuto no se usa: cambiarlo a
  tiempo exigiría sondear, y el sistema no colorea un chip promovido sin `setColorized`.

## Qué entra y qué no

| Entra | No entra |
| --- | --- |
| Temporizador corriendo o pausado | Temporizador que suena (manda `TimerRingingService`, ID 51) |
| Cronómetro corriendo o pausado (si su interruptor está encendido) | Pedidos pendientes |
| Modo temporal con fin | Recordatorios por lugar o por estado |
| Escena con fin | Escena abierta (sin fin) |

Protagonista: el `until` real más próximo (temporizador corriendo, modo o escena); si no hay, el cronómetro
corriendo; después el temporizador pausado con menos tiempo y por último el cronómetro pausado. Los demás que entran
se cuentan en el cuerpo («+2 en curso»).

## Sin duplicados

- **Modo temporal:** si es el protagonista, `TemporaryModeService` muestra la notificación promovida en su mismo ID 43
  (canal nuevo); si deja de serlo, vuelve a la suya. El servicio de primer plano sigue igual.
- **Temporizador que suena:** sale de «Ahora», así que el Live Update se aparta y queda solo la de
  `TimerRingingService`. Con «+1 min» vuelve a correr y el Live Update vuelve.

## Cuándo se actualiza

Sin sondeo. Se llama a `LiveUpdates.refresh` cuando cambia una fuente: cada guardado de `LocalClockController`
(fuera de su `lock`), `TimerRingingService.stop()`, cada escritura del modo temporal y de la escena (empezar,
corregir, terminar, vencer, reiniciar), el arranque y la actualización de la app (`LocalClockReceiver`, que ya
recibe `BOOT_COMPLETED` y `MY_PACKAGE_REPLACED`) y los interruptores de Ajustes.

## Botones y toque

- Temporizador: «Pausar», «+1 min», «Cancelar» / «Seguir», «Cancelar», por `LocalClockController.control`.
- Cronómetro: «Pausar» / «Seguir», «Poner en cero» (sin confirmación: es un botón explícito).
- Modo: «Terminar», como el botón de su notificación (`TemporaryModeManager.end(force = true)`). Escena:
  `SceneRunner.end(nombre)`.
- Los `PendingIntent` son inmutables y llevan la acción y el ID del ítem en el `data`, para que no se pisen.
- Tocar la notificación abre el Inicio de Insto, donde está la franja «Ahora». No se usa `EXTRA_NOW_ACTION`: en el
  panel ese extra ejecuta la acción del ítem (cancela el temporizador, termina el modo).

## Cómo se apaga

- Ajustes › Activación › En la barra de estado: interruptor general y uno solo para el cronómetro.
- Android puede no promoverlas: `canPostPromotedNotifications()` en false (bloqueadas o un teléfono sin el chip).
  Desde 1.52.1 Insto publica igual la misma notificación, como notificación común en curso con la cuenta regresiva
  del sistema: un temporizador nunca desaparece de la vista. Ajustes lo explica y su botón prueba, en orden,
  `ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`, `ACTION_APP_NOTIFICATION_SETTINGS` y la info de la app.
- Sin permiso de notificaciones tampoco se publica; Ajustes muestra el pedido de permiso.
- El Centro de salud dice el estado: activas, sin chip (notificación común), bloqueadas (sin permiso de
  notificaciones), apagadas o no disponibles en esta versión.
