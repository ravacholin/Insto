# Modo bancario

Pausa real del servicio de accesibilidad de Insto («Insto · accesibilidad», `PingAutoSendAccessibilityService`)
durante 120 segundos, para usar aplicaciones bancarias que se niegan a funcionar con un servicio de accesibilidad
activo. Insto no oculta ni simula nada: llama a la API pública `AccessibilityService.disableSelf()` y Android saca al
servicio de su lista de servicios habilitados. No usa ADB, Shizuku, root, permisos privilegiados ni dependencias
externas, y no tiene listas de aplicaciones bancarias ni detecta qué aplicación está en pantalla.

## Interfaz

Un ícono de dinero (`InstoGlyphs.Money`, grilla de 20 dp y trazo de 1,5 dp, como el engranaje) en:

- la barra superior del pill (`overlay_banking_button`), junto a «Ampliar» y Ajustes;
- la cabecera de Insto Main (`inicio_banking_button`), en el mismo pozo que Buscar y Ajustes.

Los dos son el mismo componente (`BankingModeButton`) sobre el mismo `BankingModeManager` del proceso. El tinte es el
de sus vecinos cuando se puede pausar, `Content.disabled` cuando no hay nada que pausar (servicio apagado o todavía no
conectado) y `Content.signal` mientras dura la pausa, se desactiva o hay un error. El cambio de color usa
`InstoMotion.SHORT_MS` y es instantáneo con movimiento reducido. TalkBack lee el estado real en cada caso.

| Estado del botón | Qué hace un toque |
| --- | --- |
| Disponible (servicio conectado) | Inicia la pausa |
| Servicio apagado / habilitado sin conectar | Explica por qué no hay pausa (aviso breve) |
| Desactivando | Nada (botón deshabilitado) |
| En pausa / pausa vencida / reactivando | Abre la página de accesibilidad de Android para Insto (`AccessibilitySetup`) |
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

## Notificación y temporizador

- Canal `banking-mode`, importancia baja, `setOnlyAlertOnce`: ni el inicio ni el vencimiento interrumpen a la
  aplicación bancaria. No se abre ninguna pantalla por sí sola.
- Título «Insto · Modo bancario», cuenta regresiva con el cronómetro nativo (`setUsesChronometer` +
  `setChronometerCountDown`, `when` = fin de la pausa): no hay actualizaciones por segundo.
- Acciones «+2 minutos» (difusión al `BankingModeReceiver`) y «Reactivar accesibilidad» (actividad sin ventana
  `BankingModeReactivateActivity`, que marca `REACTIVATING` y abre `AccessibilitySetup`).
- El fin es una alarma RTC del sistema (exacta si Android lo permite, si no `setAndAllowWhileIdle`): no depende del
  pill, de una Activity ni del servicio. Al vencer, la notificación pasa a decir que la accesibilidad sigue desactivada
  y que hay que reactivarla. El receptor también atiende el arranque, la actualización de Insto y los cambios de hora o
  zona: rearma la alarma o marca el vencimiento si ya pasó.
- Sin permiso de notificaciones la pausa igual se aplica y se avisa que la vuelta es por el ícono de dinero o por
  Ajustes › Accesibilidad.

## Reactivación

Android no permite que una aplicación vuelva a habilitar su propio servicio de accesibilidad con APIs públicas: la
reactivación siempre la hace la persona. Insto la lleva a la página de su servicio (`AccessibilitySetup`, con el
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

## Limitaciones de Android

- La reactivación es siempre manual (Ajustes o el atajo de volumen). Insto no promete restaurarla sola.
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
- `BankingModeFlowTest` (Robolectric, nivel informativo): los dos botones sobre el mismo gestor, la pausa, la
  reactivación y la recuperación.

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
6. **Robustez.** Reiniciar el teléfono durante la pausa (la notificación y la alarma vuelven), forzar la detención de
   Insto durante la pausa, cambiar la hora, denegar notificaciones, y activar un modo temporal (volumen, No molestar) en
   simultáneo.
