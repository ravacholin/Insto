# Modo bancario

Pausa real del servicio de accesibilidad de Insto («Insto · accesibilidad», `PingAutoSendAccessibilityService`)
durante 120 segundos, para usar aplicaciones bancarias que se niegan a funcionar con un servicio de accesibilidad
activo. Insto no oculta ni simula nada: llama a la API pública `AccessibilityService.disableSelf()` y Android saca al
servicio de su lista de servicios habilitados. La app no usa ADB, Shizuku, root ni dependencias externas.

Desde la 1.100.0, Insto puede además **volver a encender su propio servicio** al terminar la pausa, si la persona le
concedió `WRITE_SECURE_SETTINGS` una vez desde una computadora. Sin ese permiso, todo lo demás sigue igual y la vuelta
es a mano. Ver [Reactivación automática](#reactivación-automática).

Hay dos formas de entrar:

- **Manual**: el ícono de dinero, 2 minutos (con «+2 minutos»), igual que siempre.
- **Automática** (Ajustes › Modo banco): cuando una app bancaria de la lista pasa a primer plano, o antes de que Insto
  la abra por un pedido, se desactiva la accesibilidad y queda así mientras esa app esté en primer plano, sin
  temporizador. Ver [Modo banco automático](#modo-banco-automático).

## Interfaz

Un ícono de dinero (`InstoGlyphs.Money`, grilla de 20 dp y trazo de 1,5 dp, como el engranaje) en:

- la barra superior del pill (`overlay_banking_button`), junto a «Ampliar» y Ajustes;
- la cabecera de Insto Main (`inicio_banking_button`), en el mismo pozo que Buscar y Ajustes.

Los dos son el mismo componente (`BankingModeButton`) sobre el mismo `BankingModeManager` del proceso. El tinte es el
de sus vecinos cuando se puede pausar, `Content.disabled` cuando no hay nada que pausar (servicio apagado o todavía no
conectado) y `Content.signal` mientras dura la pausa, se desactiva o hay un error. El cambio de color usa
`InstoMotion.SHORT_MS` y es instantáneo con movimiento reducido. TalkBack lee el estado real en cada caso. Una pausa
automática lleva además un punto en la esquina del glifo (`*_banking_button_auto`): mismo ícono y mismo color, pero se
distingue de la manual a simple vista, y su descripción dice «automático».

| Estado del botón | Qué hace un toque |
| --- | --- |
| Disponible (servicio conectado) | Inicia la pausa |
| Servicio apagado / habilitado sin conectar | Explica por qué no hay pausa (aviso breve) |
| Desactivando | Nada (botón deshabilitado) |
| En pausa / pausa vencida / reactivando / automático / automático terminado | Con el permiso, reactiva ahí mismo; sin él (o si ya falló), abre la página de accesibilidad de Android para Insto (`AccessibilitySetup`) |
| Error | Descarta el aviso y vuelve al estado que informa Android |

El estado se contrasta con Android cada vez que la pantalla vuelve a primer plano y cada vez que cambia
`Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` (un `ContentObserver` mientras el botón está en pantalla).

## Estados y fuente de verdad

`BankingModePolicy` (pura) decide todas las transiciones; `BankingModeManager` las aplica bajo un único lock, siempre
leyendo el registro guardado y escribiendo antes de actuar. El registro vive en `noBackupFilesDir/banking-mode.json`
(`AtomicFile`, como el modo temporal; clasificado como transitorio en `BackupInventory`). Sin registro = `IDLE`.

```
IDLE ──toque──▶ DEACTIVATING ──Android ya no lo lista──▶ PAUSED ──alarma──▶ AWAITING_REACTIVATION
                     │                                     │  ▲                     │
                     └─ falla o 5 s sin baja ─▶ ERROR      │  └──── +2 minutos ─────┘
                                                           ▼
                        «Reactivar accesibilidad» ─▶ REACTIVATING ─▶ onServiceConnected() ─▶ IDLE
```

- `DEACTIVATING` se guarda antes de pedir nada. Si el proceso muere ahí, la próxima comprobación decide por lo que dice
  Android: sin servicio, la pausa sigue; con servicio pasado el límite de 5 s, `ERROR`.
- Toques repetidos o simultáneos: solo el primero crea la pausa (`AlreadyActive` para el resto); una prueba con 16
  hilos lo verifica.
- Cualquier conexión del servicio (`onServiceConnected()`) termina la pausa; si ocurre mientras se desactiva, es
  `ERROR(INTERRUPTED)`. También una reactivación manual anticipada desde Ajustes termina la pausa en la siguiente
  comprobación.
- `REACTIVATING` vuelve a `PAUSED` o `AWAITING_REACTIVATION` si la persona regresa de Ajustes sin activar el servicio
  (con 3 s de gracia para no parpadear).
- `TemporaryModeManager` no se modificó: el modo bancario tiene su propio archivo, alarma, receptor y notificación, y
  convive con cualquier modo temporal.

## Desactivación

`PingAutoSendAccessibilityService.enterBankingPause()` ejecuta en el hilo principal del servicio, antes de
`disableSelf()`, las mismas liberaciones que `onInterrupt()`/`onDestroy()`:

- cancela el sondeo de envío automático, los intentos de texto y de audio, y la tecla de volumen sostenida;
- `AutoSendCoordinator.disarm()` y `ChatGptHandoffDriver.stop()` (que también cierra el handoff pendiente);
- quita del `Handler` todas las comprobaciones y seguimientos de gestos ya publicados; los callbacks de gestos que
  todavía lleguen no publican nada nuevo (marca `bankingPause`);
- descarta la captura de pantalla pendiente (`ScreenCapture.clear()`);
- retira el pill flotante sin animación.

Antes de eso, cada pantalla abierta registró un `BankingReleaser`: el panel del pill se cierra de inmediato
(`dismissFloatingAssistant()` + `finishPanel()`) e Insto Main suelta su sesión (`dismissFloatingAssistant(false)`), con
lo que se libera el micrófono y la captura. No se repiten acciones ya despachadas y no se tocan las entregas durables
del outbox ni del agente: tienen su propio ciclo de vida, independiente de la accesibilidad.

Después de `disableSelf()` el gestor comprueba cada 250 ms (hasta 5 s) que el servicio ya no figure en
`ENABLED_ACCESSIBILITY_SERVICES` ni haya instancia conectada. Recién entonces pasa a `PAUSED`, arma la alarma y muestra
la notificación.

Si la instancia acepta el pedido pero muere antes de contestar (Android la mata, la persona apaga el servicio en el
mismo momento), nada volvía a mirar la pausa: quedaba en `DEACTIVATING` y una app bancaria que Insto iba a abrir
esperaba para siempre. Desde la consolidación de 2026-12, a los 5,25 s (el límite de desactivación más un paso) corre la
última comprobación como si la respuesta hubiera llegado: `PAUSED` si Android ya sacó el servicio, error
`DISABLE_FAILED` si sigue habilitado, y la apertura pendiente sale una sola vez. Una respuesta tardía ya no cambia nada.

## Notificación y temporizador

- Canal `banking-mode`, importancia baja, `setOnlyAlertOnce`: ni el inicio ni el vencimiento interrumpen a la
  aplicación bancaria. No se abre ninguna pantalla por sí sola.
- Título «Insto · Modo bancario», cuenta regresiva con el cronómetro nativo (`setUsesChronometer` +
  `setChronometerCountDown`, `when` = fin de la pausa): no hay actualizaciones por segundo.
- Acciones «+2 minutos» (difusión al `BankingModeReceiver`) y «Reactivar accesibilidad» (actividad sin ventana
  `BankingModeReactivateActivity`: reactiva directo con el permiso; si no, marca `REACTIVATING` y abre
  `AccessibilitySetup`).
- El texto dice lo que va a pasar de verdad: si Insto la reactiva solo o si le toca a la persona
  (`BankingModeText.notice`). Mientras Insto la reactiva no hay acciones, y al confirmarse desaparece sin sonido.
- El fin es una alarma RTC del sistema (exacta si Android lo permite, si no `setAndAllowWhileIdle`): no depende del
  pill, de una Activity ni del servicio. Al vencer, la notificación pasa a decir que la accesibilidad sigue desactivada
  y que hay que reactivarla. El receptor también atiende el arranque, la actualización de Insto y los cambios de hora o
  zona: rearma la alarma o marca el vencimiento si ya pasó.
- Sin permiso de notificaciones la pausa igual se aplica y se avisa que la vuelta es por el ícono de dinero o por
  Ajustes › Accesibilidad.

## Reactivación

### Reactivación automática

`Settings.Secure` solo lo puede escribir una app con `WRITE_SECURE_SETTINGS`, un permiso que Android no ofrece en
Ajustes: se concede desde una computadora con `pm grant`. Insto lo declara, lo comprueba con `checkSelfPermission` en
cada uso (sin guardar copia) y nunca lo pide ni ejecuta ADB por su cuenta. Los pasos están en Ajustes › Modo banco.

**Qué escribe.** `BankingAccessibility.enable()`, implementada en `BankingModeAndroid`, es el único lugar de Insto que
escribe `Settings.Secure`. Lee `ENABLED_ACCESSIBILITY_SERVICES`, agrega el componente de Insto al final si falta
(`EnabledServices`, pura; las demás entradas quedan idénticas) y pone `ACCESSIBILITY_ENABLED` en 1. Nada más.

**Qué pausas.** Solo las propias y confirmadas: el registro guarda `own` cuando `disableSelf()` se llamó de verdad. Si
la persona apagó Accesibilidad, si la pausa se resolvió sin respuesta del servicio, si ella empezó a activarlo a mano o
si el registro es de una versión anterior, `own` es falso e Insto no lo enciende.

**Cuándo** (`BankingModePolicy.mayReactivate`):

| Motivo | Permiso | Interruptor | Acceso de uso | Momento |
| --- | --- | --- | --- | --- |
| Salida del banco | sí | sí | sí | al cumplirse la espera |
| Pausa manual | sí | sí | sí | al vencer los 2 minutos |
| Abrir Insto Main (no el panel) | sí | sí | sí | enseguida, si ya se estuvo en el banco y se salió |
| Toque: notificación, ícono de dinero, Ajustes | sí | no hace falta | no hace falta | enseguida |

Las órdenes, el Dot, el buzón, las escenas y la IA no tienen ningún camino hasta acá.

**Antes de escribir** se vuelve a mirar qué app está adelante, desde 15 minutos antes de la pausa. Con un banco de la
lista adelante no se escribe, tampoco por un toque: la pausa sigue como automática y termina al salir, aunque «Activar
automáticamente» esté apagado. Con acceso de uso, si Insto Main se abre y el banco todavía figura adelante, se mira una
vez más un segundo después (los eventos pueden venir atrasados).

**Escribir no es éxito.** El intento se guarda antes de escribir y el estado pasa a `REACTIVATING`; termina con
`onServiceConnected()`.

```
AWAITING_REACTIVATION / PAUSED ─▶ REACTIVATING (intento 1) ─ 10 s ─▶ (intento 2) ─ 10 s ─▶ AWAITING_REACTIVATION
                                        └──────── onServiceConnected() ────────┴─▶ IDLE
```

- Android rechaza la escritura: `AWAITING_REACTIVATION` enseguida, sin reintento; un toque abre la página de Android.
- Después de un intento terminado, esa pausa no tiene otro: los toques llevan a la página de Android, como siempre.
- Si el servicio sale de la lista después de la escritura, alguien lo apagó: no se reintenta.
- Una conexión tardía igual termina la pausa.
- El límite de 10 s corre en el proceso y, por si muere, en la alarma de comprobación: el intento guardado se retoma
  donde estaba, nunca se repite. Un reinicio o un cambio de hora pasan por la misma decisión.
- Al reconectar por un intento de Insto, si un banco de la lista está adelante, empieza otra pausa. No se ejecuta nada
  que haya quedado armado antes.

**Probar** (Ajustes) pide confirmación, pausa y reactiva por el mismo camino, y dice si Android reconectó y cuánto
tardó. La última reactivación (fecha y resultado) y el interruptor «Reactivar al salir del banco» viven en
`banking_auto`, fuera de toda copia de seguridad; el permiso lo guarda Android y se pierde al desinstalar.

### A mano

Sin el permiso, la reactivación la hace la persona. Insto la lleva a la página de su servicio (`AccessibilitySetup`, con el
resaltado donde Android lo admite) y detecta la vuelta con `onServiceConnected()`. Al confirmarse:

- termina el modo bancario, cancela la alarma y la notificación;
- desarma `AutoSendCoordinator` y cierra cualquier handoff de ChatGPT: nada armado antes de la pausa se ejecuta;
- el pill vuelve según las preferencias de siempre (la pausa nunca las modifica).

### Atajo de accesibilidad con los botones de volumen

Investigado, no modificado: Insto no cambia la configuración del atajo.

- Si la persona asignó «Insto · accesibilidad» al atajo de volumen (Ajustes › Accesibilidad › Insto › Atajo, o
  «Atajos de accesibilidad» en Motorola), mantener **ambos** botones de volumen unos 3 s lo vuelve a activar. Android lo
  conecta y `onServiceConnected()` termina la pausa igual que desde Ajustes.
- `disableSelf()` solo quita el servicio de `ENABLED_ACCESSIBILITY_SERVICES`; la asignación del atajo se guarda aparte
  (`accessibility_shortcut_target_service`), por lo que debería conservarse. **Pendiente de verificar en dispositivo**
  (ver abajo).
- Durante la pausa el servicio no recibe teclas, así que el atajo de volumen de Insto (mantener una tecla de volumen
  para abrir el asistente) no interfiere. Con el servicio activo, el comportamiento de las teclas no cambió.
- En algunos equipos el primer uso del atajo muestra un diálogo de confirmación de Android; tampoco puede omitirse.

## Modo banco automático

### Configuración (Ajustes › Asistente y panel › Modo banco)

`BankingModeSettingsSection`, sobre el mismo `BankingModeManager`:

- Estado real: «Accesibilidad de Insto: activa en Android y conectada / habilitada, todavía sin conectar / desactivada
  en Android» (lo que dicen `ENABLED_ACCESSIBILITY_SERVICES` y la instancia conectada, nunca lo que Insto supone) y el
  estado del modo (manual o automático, activo, terminado, reactivando, error). Con el servicio desactivado aparece
  «Reactivar accesibilidad».
- «Activar automáticamente» (encendido por defecto).
- Apps bancarias: Mercado Pago (`com.mercadopago.wallet`) de entrada; se agregan con el mismo selector de apps
  instaladas que Captura (`InstalledAppPickerDialog`, extraído para no duplicarlo) y se quitan con «Quitar». Solo se
  listan las instaladas.
- Espera al salir: 10 s, 30 s (por defecto), 1, 2 o 5 minutos.
- Reactivación automática: permiso, acceso de uso, última reactivación, «Reactivar al salir del banco» (encendido por
  defecto; deshabilitado sin permiso), los pasos con «Copiar comando» y «Probar».
- Acceso de uso: concedido o no, con «Conceder acceso de uso» (`Settings.ACTION_USAGE_ACCESS_SETTINGS`).

Se guarda en `SharedPreferences` `banking_auto` (vinculado a este teléfono en `BackupInventory`, excluido del respaldo
de Android: las apps son las instaladas acá). El registro de la pausa suma `trigger` (`MANUAL`/`AUTO`), `app` (el
paquete en primer plano) y `leftAt`; un registro anterior se lee como manual. Desde la 1.100.0 suma `own`, `unseen` (Insto pidió abrir el banco y
todavía no se lo vio adelante), `test` y `attempt` (el intento de reactivación).

### Detección

- **Entrada**: con el servicio activo, `PingAutoSendAccessibilityService` ya recibe `TYPE_WINDOW_STATE_CHANGED`
  (los mismos eventos que usa para el Boomerang y la pantalla completa). Si el paquete del evento está en la lista y el
  modo está encendido, llama a `BankingModeManager.onAppInFront()` y no procesa nada más de ese evento. Solo se lee el
  nombre del paquete: nunca nodos, ventanas ni texto de la app bancaria. Sin sondeos ni servicios nuevos.
- **Salida**: una vez desactivado, el servicio ya no recibe nada, y Android no avisa a otras apps de un cambio de app
  en primer plano. Por eso se usa `UsageStatsManager.queryEvents()` (solo `ACTIVITY_RESUMED`: paquete y hora), con el
  permiso especial «Acceso de uso» que concede la persona (`PACKAGE_USAGE_STATS`, no es privilegiado). Se consulta solo
  mientras hay una pausa automática en curso: con una alarma `RTC` (no despierta el teléfono) de ventana inexacta cada
  20 s, o al vencer la espera si ya se salió; además cuando una pantalla de Insto vuelve a primer plano. Con la pausa
  terminada o sin acceso de uso no hay alarma.
- `BankingForegroundReader` (puro) ignora lo que aparece sobre cualquier app sin que se la deje: barra y panel de
  notificaciones y pantalla bloqueada (`com.android.systemui`), diálogos y selectores de Android (`android`), diálogos de
  permisos y teclados. El launcher y la pantalla de apps recientes sí cuentan como salir; la espera cubre un cambio
  rápido. Pasar de una app bancaria a otra de la lista mantiene la pausa.
- Sin IA: son comparaciones de nombres de paquete.

### Transiciones

```
servicio activo + app bancaria en primer plano ─▶ DEACTIVATING(AUTO) ─▶ PAUSED(AUTO) ─▶ otra app ≥ espera ─▶ AWAITING_REACTIVATION(AUTO)
pausa manual + Insto abre la app bancaria      ─▶ PAUSED(AUTO)   (sin segundo disableSelf)
pausa manual vence con la app bancaria delante ─▶ PAUSED(AUTO)   (el temporizador no corta la sesión)
cualquier pausa + onServiceConnected()         ─▶ IDLE
```

- Sin temporizador: ni la alarma de 2 minutos, ni «+2 minutos», ni la cuenta regresiva. Dura lo que dure la app
  bancaria en primer plano (probado con más de 10 minutos).
- Al salir, con el permiso Insto reactiva la accesibilidad (ver [arriba](#reactivación-automática)). Sin él, la pausa pasa a
  `AWAITING_REACTIVATION` y la notificación
  existente (la misma, sin sonido) dice que se salió y ofrece «Reactivar accesibilidad». No hay notificaciones nuevas
  ni avisos emergentes.
- Una pausa automática que falló (`ERROR`) no se reintenta por la misma app durante 60 s: no hay bucles de intentos.
- Activar el modo manual mientras corre una automática equivale a «Reactivar» (el servicio ya está apagado).

### Abrir una app bancaria desde Insto

`PhoneActionExecutor.openApp()` y el paso «Abrir app» de las escenas pasan por
`BankingModeAndroid.launchAfterPause()`: si la app está en la lista, primero se inicia la pausa y la app se abre
recién cuando Android ya no lista el servicio ni hay instancia conectada (o cuando el intento terminó: error, 5 s sin
baja, el servicio volvió). En el hilo principal la apertura queda a cargo de la confirmación; en otro hilo, ese hilo
espera como mucho 6 s y abre igual.

## Suspensión real o inhibición

Análisis del código (se conserva el mismo mecanismo):

- **Suspensión real**: `disableSelf()` es la API pública con la que Android saca al servicio de
  `ENABLED_ACCESSIBILITY_SERVICES` y lo desvincula. El gestor no pasa a `PAUSED` hasta comprobar las dos cosas: que el
  servicio ya no está en la lista **y** que no hay instancia conectada. Es lo mismo que ve una app bancaria que consulta
  `AccessibilityManager`.
- **Inhibición**: entre la llamada y la desvinculación la instancia sigue existiendo con la marca `bankingPause`: no
  lee eventos ni teclas, no muestra el pill y no arranca automatizaciones. Ese estado es `DEACTIVATING` y la interfaz
  dice «desactivando», nunca «desactivada».
- Si Android lo mantiene en la lista 5 s después, es `ERROR` («Android no desactivó la accesibilidad de Insto. Sigue
  activa»): no se informa una suspensión que no ocurrió.
- Ajustes › Modo banco muestra por separado «habilitada en Android» y «conectada», tal como los informa Android.

## Auditoría de carreras: apertura de Mercado Pago y suspensión

| Escenario | Qué pasa | Mitigación / estado |
| --- | --- | --- |
| Mercado Pago desde el launcher | El evento de ventana llega cuando Mercado Pago ya creó su actividad; `disableSelf()` tarda en desvincular (del orden de cientos de ms). Si Mercado Pago revisa los servicios en `onCreate`/`onResume`, puede ver todavía a Insto habilitado. | **No evitable con APIs públicas**: Insto no puede saber antes que el sistema que una app va a abrirse. Si Mercado Pago avisa, volver a abrirlo ya encuentra el servicio apagado. Pendiente de medir en dispositivo. |
| Mercado Pago desde Insto | La app se abre después de la confirmación (lista de Android + instancia). | Sin carrera, salvo error o límite de 5 s: entonces se abre igual y el estado queda en `ERROR`, visible. |
| Apertura tras cerrar el panel | Al pausar se cierra el panel (los `BankingReleaser`), y la apertura llega unos cientos de ms después. Android permite iniciar actividades poco después de que la app tuvo una actividad en primer plano. | Pendiente de verificar en Android 15/16: si Android lo bloqueara, la pausa queda aplicada y Mercado Pago se abre a mano. |
| Toques, eventos repetidos y alarmas a la vez | Todo pasa por el mismo lock y lee el registro guardado; `AlreadyActive` para los repetidos. | Probado con eventos repetidos, inicio simultáneo desde launcher e Insto (una sola llamada a `disableSelf()`). |
| Resultados tardíos | Una comprobación de otra pausa es `Stale`; las aperturas esperan por id de pausa. | Probado (límite de 5 s, fallo, interrupción). |
| El servicio vuelve mientras se desactiva | `ERROR(INTERRUPTED)`; las aperturas pendientes siguen (Mercado Pago verá el servicio). | Visible en el ícono y en Ajustes. |
| Reactivar estando en Mercado Pago | El servicio vuelve y la siguiente ventana de Mercado Pago lo vuelve a pausar. | Es lo pedido (mientras esté en primer plano). Para usar Insto dentro de Mercado Pago hay que apagar el modo automático o sacarlo de la lista. |
| Muerte del proceso | El registro y las alarmas sobreviven; la siguiente alarma o pantalla rearma las comprobaciones. Una apertura en espera en el proceso muerto se pierde (la pausa no). | Probado con un gestor nuevo sobre el mismo almacenamiento. |

## Limitaciones de Android

- Sin `WRITE_SECURE_SETTINGS` la reactivación es siempre manual (Ajustes o el atajo de volumen): Insto solo actualiza la
  notificación y ofrece la acción directa.
- Algunos fabricantes pueden bloquear la escritura aunque el permiso esté concedido: se informa como rechazada o sin
  reconectar, y queda el camino manual.
- Sin «Acceso de uso» Insto no nota la salida de la app bancaria: la pausa automática queda activa hasta que la persona
  la reactive (con el permiso, alcanza un toque). La entrada sí se detecta (la ve el servicio mientras está activo).
- La detección de salida no es instantánea: hasta 20 s más la espera configurada, y con la pantalla apagada espera a
  que el teléfono despierte (la alarma no lo despierta a propósito).
- Con el servicio ya apagado (por ejemplo, después de salir) volver a Mercado Pago no se detecta como entrada; no hace
  falta: el servicio sigue apagado.
- Una página de pago que se abre en el navegador cuenta como salir: la espera (por defecto 30 s, configurable) la cubre.
- Sin alarmas exactas, el aviso de vencimiento puede demorarse por el ahorro de batería; la cuenta regresiva de la
  notificación igual es la correcta.
- En Android 14+ la persona puede descartar la notificación aunque sea persistente; el estado sigue guardado, el botón
  lo muestra y la alarma la vuelve a publicar al vencer.
- Un cambio manual de la hora adelanta o atrasa el vencimiento (el fin es una hora absoluta, como en el modo temporal).

## Pruebas

- `BankingModePolicyTest` (JVM): transiciones, vencimientos, extensiones, conexión, persistencia del registro.
- `BankingModeManagerTest` (JVM, con dobles y tiempo virtual): orden persistir → liberar → desactivar, verificación y
  límite, fallos, toques repetidos y simultáneos, alarmas duplicadas o vencidas, reinicio y muerte del proceso,
  cambios de hora, notificaciones desactivadas, reactivación anticipada y confirmada.
- `BankingModeAutoPolicyTest` (JVM): registro y configuración, lectura de eventos de uso (pantalla bloqueada, panel,
  diálogos, recientes, cambio entre bancos), inicio, ascenso de una pausa manual, salida con espera, temporizador que
  no corta una sesión bancaria, reintentos acotados y textos de Ajustes.
- `BankingModeAutoManagerTest` (JVM, dobles y tiempo virtual): Mercado Pago desde el launcher y desde Insto (la app se
  abre recién sin servicio), ambos a la vez, cambio entre apps bancarias, más de 2 minutos, salida, recientes y
  bloqueo, manual y automático simultáneos, sin acceso de uso, servicio apagado o sin conectar, fallo y límite de 5 s,
  restauración de la accesibilidad y muerte del proceso.
- `BankingReactivationTest` (JVM, dobles y tiempo virtual): con y sin permiso, automático, manual, Insto Main y toques,
  banco todavía adelante, sin acceso de uso, escritura rechazada, reintento único, conexión tardía, toques simultáneos,
  muerte del proceso, cambio de hora, Accesibilidad apagada por la persona, «Probar» y la lista de servicios de Android.
- `BankingModeFlowTest` (Robolectric, nivel informativo): los dos botones sobre el mismo gestor, la pausa, la
  reactivación y la recuperación; «Abrí Mercado Pago» por `PhoneActionExecutor` (nada se abre antes de la baja) y desde
  el launcher, con el indicador automático en los dos botones.

## Validación manual en dispositivo físico

Lo siguiente no puede comprobarse en CI:

1. **Desactivación real.** Con «Insto · accesibilidad» activa, tocar el ícono de dinero (pill y Main). Ajustes ›
   Accesibilidad debe mostrar Insto desactivado; el pill flotante desaparece al instante; el micrófono se libera
   (indicador verde de Android apagado).
2. **Mercado Pago** (y otra app bancaria a elección). Abrirla durante la pausa: debe funcionar sin el aviso de
   accesibilidad. Repetir con la pausa vencida (servicio todavía apagado).
3. **Notificación.** Cuenta regresiva de 2:00 sin sonido ni aviso emergente; «+2 minutos» suma tiempo; al vencer cambia
   el texto sin abrir nada sobre la app bancaria.
4. **Reactivación.** «Reactivar accesibilidad» abre la página de Insto; al activarla, la notificación desaparece, el
   pill vuelve según la preferencia y no se ejecuta ningún envío anterior.
5. **Atajo de volumen en Motorola con Android 15 y 16.** Asignar Insto al atajo, iniciar la pausa y mantener ambos
   botones de volumen: comprobar que el servicio vuelve, que la asignación del atajo sigue después de
   `disableSelf()` y que la pausa termina sola al reconectarse.
6. **Automático.** Con acceso de uso: abrir Mercado Pago desde el launcher (¿muestra el aviso de accesibilidad en el
   primer arranque?), desde «Abrí Mercado Pago» a Insto (¿se abre solo, sin aviso?), quedarse más de 2 minutos, pasar
   por recientes y el panel de notificaciones, bloquear la pantalla, salir al inicio y esperar: la notificación cambia a
   «Saliste…» sin sonido. Repetir sin acceso de uso.
7. **Reactivación automática.** Conceder el permiso con los pasos de Ajustes, tocar «Probar» y anotar cuánto tarda.
   Entrar a Mercado Pago, salir y esperar: la notificación desaparece sola y el pill vuelve. Repetir abriendo Insto Main
   antes de la espera, tocando la notificación dentro del banco (debe seguir en pausa) y con la pausa manual de 2 minutos.
   Con otro servicio de accesibilidad activo (por ejemplo TalkBack), comprobar que sigue activo. Apagar Insto a mano en
   Android: no debe volver solo. Actualizar la app: el permiso sigue. Quitarlo con `pm revoke`: vuelve el camino manual.
8. **Robustez.** Reiniciar el teléfono durante la pausa (la notificación y la alarma vuelven), forzar la detención de
   Insto durante la pausa, cambiar la hora, denegar notificaciones, y activar un modo temporal (volumen, No molestar) en
   simultáneo.
