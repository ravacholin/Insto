# Notificaciones en curso

Insto muestra los temporizadores, el cronómetro y las escenas con fin en el panel de notificaciones, con su cuenta y sus
botones, igual en todas las versiones de Android que soporta (desde Android 13). Son notificaciones en curso comunes:
no dependen de ningún permiso especial ni de la versión de Android, salvo la barra del temporizador (Android 16,
opcional). La visibilidad en la pantalla de bloqueo depende de los ajustes del teléfono.

Hasta la 1.59.2, Insto además pedía a Android 16.1 que mostrara la notificación como chip en la barra de estado. Desde la
1.60.0 eso no existe: exigía Android 16.1 y sus caminos alternativos solo sumaban fragilidad.

## Cómo funciona

- `phone/LiveUpdates.kt` (el nombre del archivo y de las clases quedó de la 1.52.0):
  - `LiveUpdatePlan` (puro, probado en `LiveUpdatePlanTest`): de los ítems de «Ahora», el momento y los ajustes,
    decide el protagonista, el título, el cuerpo, las acciones, el resumen «+N en curso» y cuándo vence.
  - `LiveUpdates.refresh(context)`: un hilo propio, con las llamadas seguidas colapsadas (150 ms). `publishNow` lo
    hace en el momento, para receivers cuyo proceso puede terminar enseguida (vencimiento, arranque, actualización
    y botones).
  - `LiveUpdatePublisher`: publica, actualiza o cancela. `LiveUpdateReceiver` (no exportado) atiende los botones.
- Fuente única: `NowStripSources.read(context)`. La notificación es otra vista de los mismos ítems de «Ahora»; no lee
  los almacenes por su cuenta.
- Notificación en curso y silenciosa, ID 52, categoría «Insto · en curso» (`insto_live`). Si la categoría ya existe,
  Insto solo actualiza su nombre y su descripción: Android conserva la importancia y lo que la persona cambió.
- El tiempo lo cuenta el cronómetro del sistema (`setWhen` + `setUsesChronometer`, con `setChronometerCountDown`
  para los temporizadores). `setTimeoutAfter` retira el aviso al vencer. El evento de vencimiento actualiza la
  notificación.
- En pausa no corre el cronómetro: el cuerpo dice el tiempo congelado («Pausado · 4:12 restantes», «Pausado · 12:03»).

## La barra del temporizador (1.55.0)

- En Android 16 (`SDK_INT >= 36`), un temporizador en curso o pausado suma `Notification.ProgressStyle`: un solo
  segmento tan largo como la duración total (en segundos) y el progreso en lo transcurrido. El cronómetro del sistema
  sigue igual: la barra es un agregado. Antes de Android 16 no cambia nada.
- Dato: `NowStrip.Item.totalMs`, opcional, que `DayBriefing.timers` completa desde `LocalTimer.durationMs`
  (nunca menor que lo restante). `LiveUpdatePlan.progress` lo convierte en `Progress(totalMs, elapsedMs)`.
- **«+1 min».** Con el temporizador corriendo o pausado, `LocalTimers.add` suma el minuto a `durationMs` y a lo
  restante a la vez: lo transcurrido no cambia y la barra no salta hacia atrás. El «+1 min» de la pantalla que suena
  (`snoozeRinging`) no toca `durationMs`: vuelve a correr con un minuto, así que la barra reaparece con la duración
  original y le queda el último minuto.
- **Un solo segmento.** El almacén guarda la duración con los minutos ya sumados, no cuántos «+1 min» hubo; un
  segmento por minuto agregado necesitaría guardar ese dato nuevo, y esta versión no toca el almacenamiento.
- **Nunca impide la notificación.** La barra se arma y se construye dentro de `runCatching`: si falla, la
  notificación sale sin barra.
- **Actualización.** Sin sondeo por segundo: la barra se mueve con los eventos de siempre (pausa, «+1 min»,
  cancelación, fin) y, mientras el temporizador corre, se publica otra vez una vez por minuto
  (`LiveUpdates.refreshAt`, en el mismo hilo y con el mismo token que `refresh`, así que cualquier evento la
  reemplaza). En el último minuto no se reprograma: el vencimiento publica. Si el proceso muere, al reconstruirse
  (1.60.0) se publica una vez y la barra queda al día.

## Qué entra y qué no

| Entra | No entra |
| --- | --- |
| Temporizador corriendo o pausado | Temporizador que suena (manda `TimerRingingService`, ID 51) |
| Cronómetro corriendo o pausado (si su interruptor está encendido) | Pedidos pendientes |
| Escena con fin | Recordatorios por lugar o por estado |
| | Escena abierta (sin fin) |
| | Modo temporal: tiene su propia notificación (ID 43); solo cuenta en «+N en curso» |

**Cronómetro aparte (1.59.1).** El cronómetro tiene su propia notificación (ID 53), al lado de la del temporizador o
la escena (ID 52), con el texto «En marcha» o «Pausado · 12:03». Se publica primero y en su propio intento: una falla
en la otra no lo oculta. El interruptor «Cronómetro en las notificaciones» lo apaga.

**Mismo camino que el temporizador (1.60.4).** Hasta la 1.60.0 el cronómetro se publicaba dos veces seguidas: en el
acto, desde `LiveUpdates.stopwatchProblem`, y otra vez 150 ms después por `refresh`. Ahora solo lo publica `refresh`,
como al temporizador, y `stopwatchProblem` solo calcula el aviso (interruptor, bloqueo, y lo que diga el diagnóstico).
`LiveUpdatePublisher.build` es el mismo para las dos: lo que cambia sale solo del plan (cuenta hacia arriba, sin
vencimiento, sin barra, una acción). No se sabe todavía si esto lo arregla: ver «Diagnóstico del cronómetro».

Se muestra primero el temporizador que vence antes. Si todos están en pausa, se muestra el que tiene menos tiempo
restante. Cuando no hay temporizadores, se elige la escena con el fin más próximo. Los demás (modos incluidos) se
cuentan en el cuerpo («+2 en curso») y siguen disponibles en «Ahora».

## Sin duplicados

- **Modo temporal:** una sola notificación, la de `TemporaryModeService` (ID 43), con «Terminar», la hora de
  restauración y, si termina «hasta que…», la condición. Nunca entra en la 52: si el modo es lo único en curso, la 52
  se cancela.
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

Sin sondeo (salvo la barra del temporizador, una vez por minuto en Android 16). Se llama a `LiveUpdates.refresh`
cuando cambia una fuente: cada guardado de `LocalClockController` (fuera de su `lock`), `TimerRingingService.stop()`,
cada escritura del modo temporal y de la escena (empezar, corregir, terminar, vencer, reiniciar), el arranque y la
actualización de la app (`LocalClockReceiver`, que ya recibe `BOOT_COMPLETED` y `MY_PACKAGE_REPLACED`), el regreso a
Insto y los interruptores de Ajustes. Desde la 1.60.0 también:

- **Al reconstruir el proceso** (`rearmOnStart`): con temporizadores en marcha publica `rearm()`; con solo
  temporizadores en pausa o el cronómetro, se publica una vez igual.
- **Al desbloquear el teléfono** (`USER_PRESENT`), si el receiver de `InstinctStateService` está activo. Es barato:
  la llamada se colapsa en el hilo propio.

## Botones y toque

- Temporizador: «Pausar», «+1 min», «Cancelar». En pausa se ve el tiempo restante con «Seguir» y «Cancelar».
  Todas las acciones pasan por `LocalClockController.control`.
- Cronómetro: «Pausar» / «Seguir», «Poner en cero» (sin confirmación: es un botón explícito).
- Escena: «Terminar» (`SceneRunner.end(nombre)`). Modo: «Terminar» en su propia notificación
  (`TemporaryModeManager.end(force = true)`).
- Los `PendingIntent` son inmutables y llevan la acción y el ID del ítem en el `data`, para que no se pisen.
- 1.60.6: tocar la notificación de un temporizador o del cronómetro abre la hoja del reloj (`ClockSheetActivity`)
  encima de la app en la que estaba la persona, enfocada en lo que tocó: el tiempo grande en vivo, el hilo de lo que
  queda y los mismos controles que la notificación (`LiveUpdateActions.act`, compartida con `LiveUpdateReceiver`;
  después de cada acción, `LiveUpdates.publishNow`). Lo demás que corre va abajo en filas compactas; tocar una la pasa
  al foco. Se cierra con atrás, deslizando hacia abajo o tocando el velo, y la persona vuelve a donde estaba (tarea
  propia, fuera de recientes). No se muestra sobre la pantalla bloqueada. Sigue el almacén del reloj cuando cambia
  desde afuera y `TimerRingingService.CHANGED`; si el temporizador enfocado suena, se cierra y manda la pantalla de
  alarma. Si lo tocado ya no está: «Ese temporizador ya terminó» sobre lo demás, o un instante y se cierra.
  Cada ítem tiene su propio `PendingIntent` (data `insto-clock-sheet:<KIND>/<id>` y request code propio).
- Escenas y modos siguen abriendo el Inicio de Insto, donde está la franja «Ahora». No se usa `EXTRA_NOW_ACTION`: en
  el panel ese extra ejecuta la acción del ítem (cancela el temporizador, termina el modo).

## Ajustes y diagnóstico

- Ajustes › Notificaciones en curso (id interno `statusbar`) tiene «Mostrar notificaciones en curso» y «Cronómetro en
  las notificaciones». Las claves en `live_updates` no cambiaron.
- Ajustes indica si Android bloquea las notificaciones de Insto o la categoría «Insto · en curso», con botones para
  pedir el permiso o abrir los ajustes de la app o de la categoría. Al volver de Ajustes, Insto actualiza la
  notificación con los permisos vigentes.
- Centro de salud: «Avisos en curso: activos / apagados / notificaciones de Insto bloqueadas / categoría bloqueada» y,
  si está bloqueado, el arreglo en una línea («Habilitá … en Ajustes › Notificaciones en curso.»).
- **Al iniciar un temporizador o el cronómetro** (y al reanudarlos), si no se va a ver, la respuesta lo dice con una
  frase corta y dónde habilitarlo (`LiveUpdatePlan.timerHidden` / `stopwatchHidden`). Si se ve, la respuesta no
  cambia. Para el temporizador nunca se leen las notificaciones activas; para el cronómetro, sí, pero a los 2,5 s
  (ver abajo), nunca en el acto.

## Diagnóstico del cronómetro (1.60.4)

En un moto g con Android 16 la notificación del cronómetro (53) no aparece nunca, mientras la del temporizador (52)
anda. En la JVM (Robolectric) la 53 se publica, así que hace falta evidencia del teléfono. En la 1.59.1 una lectura de
las activas en el acto ya decía que la 53 no estaba; la 1.59.2 la borró suponiendo un falso positivo, sin prueba. Desde
la 1.60.4 se mide en vez de suponer:

- **Registro de cada pasada.** Cada `LiveUpdatePublisher.publish` anota, para la 53: hora, hilo, el plan (o por qué
  no hay: avisos apagados o bloqueados, no hay cronómetro en «Ahora», interruptor apagado), el resultado de
  `notify()` («ok» o la excepción con clase y mensaje) y si la pasada la canceló
  (`StopwatchNotificationDiagnostics`, puro y probado; `StopwatchNotificationProbe` guarda en `live_updates_diag`).
- **Lectura a los 2,5 s.** Después de cada publicación, en el hilo de `LiveUpdates` y con otro token (un `refresh` no
  la borra), se lee `NotificationManager.activeNotifications`: si la 53 está, con sus flags (con nombre), categoría,
  canal y grupo (o el grupo automático de Android); si no, se anota igual. Siempre con las otras IDs activas de Insto,
  la importancia de la categoría y si la app tiene las notificaciones habilitadas.
- **Respuesta.** Al iniciar o reanudar el cronómetro fuera del hilo principal, la respuesta espera esa lectura (unos
  2,7 s; 4 s como mucho). Si la 53 no está, lo dice («Ojo: Android no tiene su notificación activa a los 2,5 s…») y
  manda al Centro de salud. Si `notify()` falló, dice el error. Desde el hilo principal no espera.
- **Centro de salud › Métricas y registros › «Notificación del cronómetro».** La última publicación con su resultado,
  la última pasada si fue otra (por ejemplo, una cancelación) y la lectura de las activas de esa publicación.
- **«Probar variantes».** Publica, una por vez y con IDs de prueba (9530 en adelante), la notificación del cronómetro
  cambiando una sola diferencia con la del temporizador, lee a los 2,5 s si quedó activa, la cancela y sigue. Al final
  cancela todas las de prueba. Los botones de las de prueba no hacen nada.

  | Variante | Qué cambia |
  | --- | --- |
  | Igual que la del cronómetro | Nada salvo el ID; publicada dos veces con 150 ms, como hasta la 1.60.0 |
  | 1 | Publicada una sola vez |
  | 2 | Con `setTimeoutAfter` (10 min) |
  | 3 | Cuenta hacia abajo (`setWhen` en el futuro + `setChronometerCountDown`) |
  | 4 | Con `Notification.ProgressStyle` (solo Android 16; antes, «no aplica») |
  | 5 | Con 3 acciones |
  | 5 | Publicada justo después de otra en la misma pasada (como la 52 después de la 53) |
  | Control | La de un temporizador, como la 52 |

  Lectura: si la copia «igual» queda activa y la 53 real no, Android acepta esa forma y lo que falla es la 53 o su
  publicación real (mirar «Última publicación»); si solo quedan activas algunas variantes, esa diferencia es la causa;
  si no queda ninguna, ni la del temporizador, el problema no es la forma de la notificación.

**Lo que mostró el teléfono (1.60.5).** En el moto g todas las variantes quedaron activas, incluida la copia idéntica
con otro ID: Android acepta la notificación del cronómetro. El registro decía «Todavía no se publicó» y cada pasada
«sin plan: no hay cronómetro en «Ahora»»; la orden respondía «El cronómetro está en cero». La orden de iniciar llegaba
como consulta y el cronómetro nunca arrancaba. Desde la 1.60.5 el cronómetro no tiene consultas: toda orden que no sea
pausar, seguir o poner en cero (con tiempo) lo inicia (`StopwatchCommands`), venga por la gramática, la IA o una frase
aprendida.
