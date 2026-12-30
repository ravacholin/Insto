# Catálogo de intents locales de Insto

El catálogo reúne `LocalIntentRegistry`, `LocalIntentPhrases`, `NativeActionParameters` y `ExtendedLocalIntents`. Las órdenes completas se reconocen localmente con verbos en infinitivo, tuteo o voseo y fórmulas como «¿podés…?» o «quiero que…». Los pedidos que requieren interpretación adicional pueden usar Gemini con revisión. El fallo de Gemini no bloquea las consultas a Instinct.

Podés decir «Modo silenciar», «Cuenta atrás de cinco minutos», «Más volumen», «Siguiente canción» o «Guíame hasta Córdoba en bici». Con «Modo silencio por veinte minutos», Insto programa la restauración del ajuste anterior. También admite «Silenciar teléfono hasta las 11 am» y «Poné No molestar hasta las 23:30». Si omitís el día, se toma la próxima vez que ocurra esa hora. La hora de restauración se conserva durante la confirmación.

Desde la 1.99.0, con **«IA primero»** (el valor por defecto en Modelos de IA), el teléfono resuelve solo los pedidos que lee completos: una orden, con todos sus datos y sin palabras sin usar. Los datos faltantes, las lecturas a medias y lo que este catálogo no admite los interpreta un modelo en una llamada; ver [INTERPRETACION-HIBRIDA.md](INTERPRETACION-HIBRIDA.md). Sin conexión, sin clave o en «Solo local», este catálogo lee todo como siempre. Los dos párrafos que siguen describen **Clásica**.

Los pedidos completos y los datos faltantes identificados se resuelven en el teléfono. Cuando hace falta interpretar un pedido ya reconocido, recuperar datos de una referencia o completar un borrador activo, Insto pasa directamente a la extracción estructurada. La clasificación se usa para los pedidos de intención todavía indeterminada.

Con Gemini Decisions activado, Groq puede verificar una categoría o interpretar el pedido como respaldo ante fallos del proveedor principal, respuestas incompatibles o una categoría incierta con evaluación de seguridad afirmativa. Usa la clave de **IA → Groq** y el modelo `openai/gpt-oss-20b`. Ambos proveedores deben conservar los pasos y datos ya reconocidos. Los planes propuestos pasan por revisión antes de ejecutar.

Las frases aprendidas, las estructuras con un parámetro (hora, duración o porcentaje) y el contexto operativo breve entre órdenes se consultan después de este catálogo y antes de Gemini; ver [Estructuras aprendidas y contexto operativo](LOCAL-LEARNING.md).

Las [órdenes de Instinct](INSTINCT-PROPUESTAS.md) (`#insto <orden>`, desde 1.13.0) usan este mismo catálogo y nada más: cada línea pasa por `RequestSafetyPolicy`, `PhoneCommandParser` y `SemanticCommandGuard`, sin frases ni estructuras aprendidas, contexto operativo, Gemini ni Groq. Solo se aceptan alarmas, temporizadores, volumen, linterna, silencio/vibrar/No molestar, multimedia, abrir una app, ver alarmas o temporizadores, búsquedas de música, Spotify o YouTube y eventos de calendario con su confirmación. Llamadas, mensajes, archivos, lugares guardados, rutinas y planes de varios pasos están prohibidos aunque el catálogo los entienda. Las permitidas se ejecutan sin preguntar y con un aviso posterior, salvo los casos en que esperan confirmación.

Una capacidad sin integración se reconoce y explica su limitación localmente. No se anuncia como implementada ni se ejecuta una alternativa. `instinct` y `unsupported` son salidas de derivación y no acciones Android.

### Eventos de todo el día y recordatorios que se repiten (1.114.0)

Se leen en el teléfono, sin IA:

- **Eventos:** «agendá rodaje del 10 al 14 de enero», «desde el 10 hasta el 14 de enero», «del 28 de enero al 3 de febrero», «agendá feria mañana todo el día». Sin hora, son de todo el día los títulos que empiezan con cumpleaños, aniversario, feriado, vacaciones, viaje, rodaje o festival; con otro título se pregunta. Un rango con hora también se pregunta (`EventDays`).
- **Recordatorios:** «el 5 de cada mes a las 10 de la mañana pagar el alquiler», «todos los meses el 5», «el último día de cada mes», «todos los días a las 9 y a las 21», «cada 8 horas desde las 8 de la mañana», «cada 2 horas de 9 a 21». Los intervalos son de 1, 2, 3, 4, 6, 8 o 12 horas (`ReminderRhythm`).
- **No se guardan, y se dice cuál:** «durante 7 días», «hasta el viernes», «cada 15 días», «cada dos semanas», «el primer lunes de cada mes», «cada 5 horas». «Recordame en 8 horas» sigue siendo un temporizador.

Total de entradas: 96.

## `timer` · CLOCK

Crear temporizador con duración y etiqueta opcional.

- Equivalentes: poné un timer de diez minutos / temporizador de diez minutos
- Parámetros: seconds (entero 1..2147483647, obligatorio): valor explícito del usuario; label (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_SET_TIMER
- Resultado: Solicitud entregada al Reloj
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `alarm` · CLOCK

Crear alarma con hora, período y repetición opcional; no omitir fechas.

- Equivalentes: poné una alarma a las ocho de la mañana / despertame a las ocho de la mañana
- Parámetros: hour (entero 0..23, obligatorio): valor explícito del usuario; minute (entero 0..59, obligatorio): valor explícito del usuario; days (días 1..7, opcional): valor explícito del usuario; date (fecha local sin repetición, opcional; se crea solo si esa hora llega antes ese día): valor explícito del usuario; label (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_SET_ALARM
- Resultado: Solicitud entregada al Reloj; fechas especiales requieren soporte explícito
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `alarms_show` · CLOCK

Consultar alarmas.

- Equivalentes: mostrá mis alarmas / abrí las alarmas
- Parámetros: ninguno
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_SHOW_ALARMS
- Resultado: Consultar alarmas
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `timers_show` · CLOCK

Consultar temporizadores.

- Equivalentes: mostrá los timers / ver temporizadores
- Parámetros: ninguno
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_SHOW_TIMERS
- Resultado: Consultar temporizadores
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `alarm_snooze` · CLOCK

Posponer la alarma que está sonando con la duración predeterminada del Reloj.

- Equivalentes: posponé la alarma / dame unos minutos más con la alarma
- Parámetros: ninguno
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_SNOOZE_ALARM
- Resultado: Solicitud de posposición entregada al Reloj
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `timer_dismiss` · CLOCK

Descartar temporizador mediante la interfaz del Reloj; sin seleccionar otro temporizador.

- Equivalentes: cancelá un temporizador / descartá el timer
- Parámetros: ninguno
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_DISMISS_TIMER
- Resultado: Solicitud entregada al Reloj con interfaz visible
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `stopwatch_start` · CLOCK

iniciar el cronómetro.

- Equivalentes: iniciar el cronómetro / quiero iniciar el cronómetro
- Parámetros: ninguno
- Permisos: accesibilidad si el Reloj no exporta la acción
- Ejecución: NativeStopwatchController y accesibilidad autorizada
- Resultado: iniciar el cronómetro
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `stopwatch_pause` · CLOCK

pausar el cronómetro.

- Equivalentes: pausar el cronómetro / quiero pausar el cronómetro
- Parámetros: ninguno
- Permisos: accesibilidad si el Reloj no exporta la acción
- Ejecución: NativeStopwatchController y accesibilidad autorizada
- Resultado: pausar el cronómetro
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `stopwatch_resume` · CLOCK

continuar el cronómetro.

- Equivalentes: continuar el cronómetro / quiero continuar el cronómetro
- Parámetros: ninguno
- Permisos: accesibilidad si el Reloj no exporta la acción
- Ejecución: NativeStopwatchController y accesibilidad autorizada
- Resultado: continuar el cronómetro
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `stopwatch_reset` · CLOCK

reiniciar el cronómetro.

- Equivalentes: reiniciar el cronómetro / quiero reiniciar el cronómetro
- Parámetros: ninguno
- Permisos: accesibilidad si el Reloj no exporta la acción
- Ejecución: NativeStopwatchController y accesibilidad autorizada
- Resultado: reiniciar el cronómetro
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `stopwatch_show` · CLOCK

Consultar el cronómetro (1.106.0): «¿cuánto lleva?», «¿cómo va?», «ver» y «mostrame el cronómetro» responden sin iniciarlo ni cambiar nada. «Cronómetro», «poné» y «abrí el cronómetro» lo inician.

- Equivalentes: mostrar el cronómetro / quiero mostrar el cronómetro
- Parámetros: ninguno
- Permisos: accesibilidad si el Reloj no exporta la acción
- Ejecución: NativeStopwatchController y accesibilidad autorizada
- Resultado: mostrar el cronómetro
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `alarm_update` · CLOCK

Modificar una alarma existente.

- Equivalentes: modificar una alarma existente / quiero modificar una alarma existente
- Parámetros: selector (texto, obligatorio): valor explícito del usuario; changes (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: Integración específica de Reloj; Android no ofrece CRUD universal
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Reconocí el pedido, pero este Reloj no tiene una integración verificada para esa operación. Podés pedir abrir las alarmas o los temporizadores.

## `timer_update` · CLOCK

Modificar un temporizador existente.

- Equivalentes: modificar un temporizador existente / quiero modificar un temporizador existente
- Parámetros: selector (texto, obligatorio): valor explícito del usuario; changes (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: Integración específica de Reloj; Android no ofrece CRUD universal
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Reconocí el pedido, pero este Reloj no tiene una integración verificada para esa operación. Podés pedir abrir las alarmas o los temporizadores.

## `timer_pause` · CLOCK

Pausar un temporizador.

- Equivalentes: pausar un temporizador / quiero pausar un temporizador
- Parámetros: selector (texto, obligatorio): valor explícito del usuario; changes (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: Integración específica de Reloj; Android no ofrece CRUD universal
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Reconocí el pedido, pero este Reloj no tiene una integración verificada para esa operación. Podés pedir abrir las alarmas o los temporizadores.

## `timer_resume` · CLOCK

Reanudar un temporizador.

- Equivalentes: reanudar un temporizador / quiero reanudar un temporizador
- Parámetros: selector (texto, obligatorio): valor explícito del usuario; changes (texto, opcional): valor explícito del usuario
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: Integración específica de Reloj; Android no ofrece CRUD universal
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Reconocí el pedido, pero este Reloj no tiene una integración verificada para esa operación. Podés pedir abrir las alarmas o los temporizadores.

## `calendar` · CALENDAR

Crear evento con título, fecha, hora y duración.

- Equivalentes: agendá reunión mañana a las 17:00 / creá reunión mañana a las 17:00
- Parámetros: title (texto, obligatorio): valor explícito del usuario; beginMillis (fecha futura en zona del teléfono, obligatorio): valor explícito del usuario; endMillis (fecha posterior al inicio, opcional): duración predeterminada de una hora si no se indica otra; allDay (sí o no, opcional): todo el día, con las fechas en medianoche UTC y el fin en el día siguiente al último
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_INSERT CalendarContract.Events
- Resultado: Borrador entregado a Calendario para revisión y guardado
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `calendar_agenda` · CALENDAR

Abrir la agenda actual sin filtros de fecha adicionales.

- Equivalentes: abrí mi agenda / mostrá el calendario
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_MAIN/CATEGORY_APP_CALENDAR
- Resultado: Calendario abierto; no se afirma haber leído eventos
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `dial` · CALLS

Preparar llamada a contacto o número en el marcador.

- Equivalentes: llamá a Ana / marcá el número de Ana
- Parámetros: target (texto, obligatorio): valor explícito del usuario
- Permisos: android.permission.READ_CONTACTS para buscar nombres
- Ejecución: Intent.ACTION_DIAL y ContactsContract
- Resultado: Número preparado; el usuario inicia la llamada en Teléfono
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `dialer_open` · CALLS

Abrir marcador sin destinatario.

- Equivalentes: abrí el marcador / abrí el teclado del teléfono
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_DIAL
- Resultado: Abrir marcador sin destinatario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `alarm_dismiss` · CLOCK

Descartar alarma por etiqueta explícita sin elegir otra por defecto.

- Equivalentes: cancelá la alarma llamada Trabajo / descartá la alarma con nombre Trabajo
- Parámetros: label (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: com.android.alarm.permission.SET_ALARM
- Ejecución: AlarmClock.ACTION_DISMISS_ALARM con búsqueda por etiqueta e interfaz visible
- Resultado: Solicitud para la etiqueta exacta entregada al Reloj; revisar allí la selección
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `brightness_set` · ANDROID

Fijar porcentaje del brillo de pantalla.

- Equivalentes: poné el brillo al cuarenta por ciento / ajustá el brillo al 40%
- Parámetros: percent (entero 0..100, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: android.permission.WRITE_SETTINGS (acceso especial)
- Ejecución: Settings.System.SCREEN_BRIGHTNESS
- Resultado: Brillo manual aplicado con acceso especial
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `contact_search` · CONTACTS

Buscar contacto por nombre.

- Equivalentes: buscá el contacto José Pérez / encontrá el contacto José Pérez
- Parámetros: name (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: sin acceso especial adicional
- Ejecución: ContactsContract / Intent.ACTION_SEARCH
- Resultado: Búsqueda entregada a Contactos
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `contact_phones` · CONTACTS

Consultar teléfonos de un contacto.

- Equivalentes: qué teléfono tiene José Pérez / decime el teléfono de José Pérez
- Parámetros: name (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: android.permission.READ_CONTACTS
- Ejecución: ContactsContract.CommonDataKinds.Phone
- Resultado: Solo números realmente encontrados; selección si hay homónimos
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `app_settings` · APPLICATIONS

Abrir configuración de una aplicación.

- Equivalentes: abrí ajustes de Spotify / abrí configuración de Spotify
- Parámetros: app (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: sin acceso especial adicional
- Ejecución: Settings.ACTION_APPLICATION_DETAILS_SETTINGS
- Resultado: Ajustes de la aplicación elegida abiertos
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `message_open` · MESSAGING

Abrir conversación SMS para un número explícito.

- Equivalentes: abrí el chat SMS con +541112345678 / abrí SMS con +541112345678
- Parámetros: number (teléfono 3..15 dígitos, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_SENDTO smsto:
- Resultado: Conversación preparada en app SMS; sin envío automático
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `message_draft` · MESSAGING

Redactar SMS para un número explícito sin enviarlo.

- Equivalentes: redactá SMS a +541112345678 que diga Estoy llegando / prepará SMS para +541112345678 que diga Estoy llegando
- Parámetros: number (teléfono 3..15 dígitos, obligatorio): dato explícito; sin completar valores ausentes; body (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_SENDTO con sms_body
- Resultado: Borrador preparado; el usuario revisa y envía en SMS
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `text_share` · APPLICATIONS

Compartir texto explícito con una aplicación elegida por el usuario.

- Equivalentes: compartí el texto Estoy llegando / compartir texto Estoy llegando
- Parámetros: text (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: sin acceso especial adicional
- Ejecución: Intent.ACTION_SEND text/plain con chooser
- Resultado: Selector de aplicación abierto; contenido entregado, no envío confirmado
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `files_browse` · FILES

Abrir el administrador de archivos sin operar sobre un archivo por defecto.

- Equivalentes: abrí mis archivos / abrí el administrador de archivos
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: DocumentsContract root con Intent.ACTION_VIEW
- Resultado: Administrador de archivos abierto para intervención del usuario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `notification_list` · NOTIFICATIONS

Consultar notificaciones activas con acceso explícito.

- Equivalentes: mostrá mis notificaciones / qué notificaciones tengo
- Parámetros: ninguno
- Permisos: acceso especial a notificaciones de Insto (separado del acceso multimedia). La lectura pasiva de órdenes de Instinct es otro opt-in, apagado por defecto; ver [órdenes de Instinct](INSTINCT-PROPUESTAS.md)
- Ejecución: NotificationListenerService.getActiveNotifications
- Resultado: Lista real de notificaciones activas; sin enviar su contenido a Gemini
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `notification_open` · NOTIFICATIONS

Abrir una notificación identificada por título.

- Equivalentes: abrí la notificación Reunión / quiero abrir la notificación Reunión
- Parámetros: title (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: acceso especial a notificaciones de Insto
- Ejecución: NotificationListenerService y PendingIntent original
- Resultado: Se ejecuta el PendingIntent de una notificación inequívoca
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `notification_dismiss` · NOTIFICATIONS

Descartar una notificación identificada por título.

- Equivalentes: descartá la notificación Reunión / quiero descartar la notificación Reunión
- Parámetros: title (texto, obligatorio): dato explícito; sin completar valores ausentes
- Permisos: acceso especial a notificaciones de Insto
- Ejecución: NotificationListenerService y PendingIntent original
- Resultado: Se descarta solamente la notificación elegida si es cancelable
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `app_open` · APPLICATIONS

Abrir una aplicación instalada.

- Equivalentes: abrí Spotify / iniciá Spotify
- Parámetros: name (texto, obligatorio): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: PackageManager: launcher exportado
- Resultado: Aplicación abierta o selección de coincidencias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `youtube` · APPLICATIONS

Buscar contenido en YouTube.

- Equivalentes: buscá jazz en YouTube / buscá en YouTube jazz
- Parámetros: query (texto, obligatorio): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: Búsqueda pública de YouTube
- Resultado: Búsqueda abierta, no reproducción garantizada
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `torch_on` · ANDROID

Encender linterna ahora sin duración ni condiciones.

- Equivalentes: encendé la linterna / iluminá con la linterna
- Parámetros: ninguno
- Permisos: android.permission.CAMERA
- Ejecución: CameraManager.setTorchMode
- Resultado: Encender linterna ahora sin duración ni condiciones
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `torch_off` · ANDROID

Apagar linterna ahora.

- Equivalentes: apagá la linterna / dejá de iluminar con la linterna
- Parámetros: ninguno
- Permisos: android.permission.CAMERA
- Ejecución: CameraManager.setTorchMode
- Resultado: Apagar linterna ahora
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `volume_up` · ANDROID

Subir volumen multimedia un paso.

- Equivalentes: subí el volumen / más fuerte el sonido
- Parámetros: ninguno
- Permisos: android.permission.MODIFY_AUDIO_SETTINGS
- Ejecución: AudioManager.adjustStreamVolume
- Resultado: Subir volumen multimedia un paso
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `volume_down` · ANDROID

Bajar volumen multimedia un paso.

- Equivalentes: bajá el volumen / menos fuerte el sonido
- Parámetros: ninguno
- Permisos: android.permission.MODIFY_AUDIO_SETTINGS
- Ejecución: AudioManager.adjustStreamVolume
- Resultado: Bajar volumen multimedia un paso
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `volume_set` · ANDROID

Fijar porcentaje del volumen multimedia.

- Equivalentes: poné el volumen al 40 por ciento / ajustá el volumen al cuarenta por ciento
- Parámetros: percent (entero 0..100, obligatorio): valor explícito del usuario
- Permisos: android.permission.MODIFY_AUDIO_SETTINGS
- Ejecución: AudioManager.setStreamVolume
- Resultado: Fijar porcentaje del volumen multimedia
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `settings_wifi` · ANDROID

Abrir ajustes de wifi, sin prometer cambiar el estado.

- Equivalentes: abrí ajustes de wifi / mostrá configuración de wifi
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings activity/panel
- Resultado: Panel abierto para intervención del usuario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `settings_bluetooth` · ANDROID

Abrir ajustes de bluetooth, sin prometer cambiar el estado.

- Equivalentes: abrí ajustes de bluetooth / mostrá configuración de bluetooth
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings activity/panel
- Resultado: Panel abierto para intervención del usuario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `settings_internet` · ANDROID

Abrir ajustes de internet, sin prometer cambiar el estado.

- Equivalentes: abrí ajustes de internet / mostrá configuración de internet
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings activity/panel
- Resultado: Panel abierto para intervención del usuario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `settings_open` · DEVICE

Abrir ajustes de ajustes, sin prometer cambiar el estado.

- Equivalentes: abrí ajustes de ajustes / mostrá configuración de ajustes
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings activity/panel
- Resultado: Panel abierto para intervención del usuario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `wifi_on` · ANDROID

Activar Wi-Fi.

- Equivalentes: activar wi-fi / quiero activar wi-fi
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Conmutación restringida a sistema/device owner en Android moderno
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Android no permite a esta app cambiar ese estado directamente. No cambié la conectividad. Podés pedir abrir los ajustes correspondientes.

## `wifi_off` · ANDROID

Desactivar Wi-Fi.

- Equivalentes: desactivar wi-fi / quiero desactivar wi-fi
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Conmutación restringida a sistema/device owner en Android moderno
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Android no permite a esta app cambiar ese estado directamente. No cambié la conectividad. Podés pedir abrir los ajustes correspondientes.

## `bluetooth_on` · ANDROID

Activar Bluetooth.

- Equivalentes: activar bluetooth / quiero activar bluetooth
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Conmutación restringida a sistema/device owner en Android moderno
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Android no permite a esta app cambiar ese estado directamente. No cambié la conectividad. Podés pedir abrir los ajustes correspondientes.

## `bluetooth_off` · ANDROID

Desactivar Bluetooth.

- Equivalentes: desactivar bluetooth / quiero desactivar bluetooth
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Conmutación restringida a sistema/device owner en Android moderno
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Android no permite a esta app cambiar ese estado directamente. No cambié la conectividad. Podés pedir abrir los ajustes correspondientes.

## `silent_on` · ANDROID

Silenciar llamadas y notificaciones.

- Equivalentes: silenciar / modo silenciar / poner en modo silencioso / dejá el teléfono en silencio
- Parámetros: ninguno
- Permisos: android.permission.ACCESS_NOTIFICATION_POLICY; android.permission.MODIFY_AUDIO_SETTINGS
- Ejecución: AudioManager.ringerMode
- Resultado: Silenciar llamadas y notificaciones
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `vibrate_on` · ANDROID

Activa el modo vibración con `modo vibrar` o `poner en vibrar`. Usa `AudioManager.ringerMode`. Android puede pedir acceso a No molestar al cambiar de modo.

## `silent_off` · ANDROID

Desactivar silencio de llamadas.

- Equivalentes: desactivar silencio de llamadas / quiero desactivar silencio de llamadas
- Parámetros: ninguno
- Permisos: android.permission.ACCESS_NOTIFICATION_POLICY; android.permission.MODIFY_AUDIO_SETTINGS
- Ejecución: AudioManager / NotificationManager con acceso de política
- Resultado: Desactivar silencio de llamadas
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `dnd_on` · ANDROID

Activar No molestar.

- Equivalentes: activar no molestar / quiero activar no molestar
- Parámetros: ninguno
- Permisos: android.permission.ACCESS_NOTIFICATION_POLICY
- Ejecución: AudioManager / NotificationManager con acceso de política
- Resultado: Activar No molestar
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `dnd_off` · ANDROID

Desactivar No molestar.

- Equivalentes: desactivar no molestar / quiero desactivar no molestar
- Parámetros: ninguno
- Permisos: android.permission.ACCESS_NOTIFICATION_POLICY
- Ejecución: AudioManager / NotificationManager con acceso de política
- Resultado: Desactivar No molestar
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_play` · MEDIA

Reanudar reproducción.

- Equivalentes: reanudar reproducción / quiero reanudar reproducción
- Parámetros: ninguno
- Permisos: acceso especial a sesiones multimedia
- Ejecución: MediaSession.TransportControls
- Resultado: Acción o estado de una sesión compatible; elegir si hay varias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_pause` · MEDIA

Pausar reproducción.

- Equivalentes: pausar reproducción / quiero pausar reproducción
- Parámetros: ninguno
- Permisos: acceso especial a sesiones multimedia
- Ejecución: MediaSession.TransportControls
- Resultado: Acción o estado de una sesión compatible; elegir si hay varias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_next` · MEDIA

Siguiente tema.

- Equivalentes: siguiente tema / quiero siguiente tema
- Parámetros: ninguno
- Permisos: acceso especial a sesiones multimedia
- Ejecución: MediaSession.TransportControls
- Resultado: Acción o estado de una sesión compatible; elegir si hay varias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_previous` · MEDIA

Tema anterior.

- Equivalentes: tema anterior / quiero tema anterior
- Parámetros: ninguno
- Permisos: acceso especial a sesiones multimedia
- Ejecución: MediaSession.TransportControls
- Resultado: Acción o estado de una sesión compatible; elegir si hay varias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_status` · MEDIA

Consultar qué está sonando.

- Equivalentes: consultar qué está sonando / quiero consultar qué está sonando
- Parámetros: ninguno
- Permisos: acceso especial a sesiones multimedia
- Ejecución: MediaSession.TransportControls
- Resultado: Acción o estado de una sesión compatible; elegir si hay varias
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `spotify` · MEDIA

Buscar contenido en Spotify.

- Equivalentes: buscar rebord en Spotify / buscá en Spotify jazz
- Parámetros: query (texto, obligatorio): consulta explícita del usuario
- Permisos: sin acceso especial adicional
- Ejecución: ACTION_VIEW https://open.spotify.com/search/ con consulta codificada como segmento de ruta; se prefiere com.spotify.music y se permite la misma URL pública si la app no la resuelve
- Resultado: Resultados de búsqueda abiertos; no se afirma reproducción
- Disponibilidad: adaptador implementado; depende de app, versión y handler disponible

## `music` · MEDIA

Solicitar la reproducción por título en una aplicación compatible.

- Equivalentes: reproducir De música ligera en Spotify / reproducir De música ligera en YouTube
- Parámetros: query (título, obligatorio) y app (Spotify o YouTube, opcional)
- Permisos: acceso a notificaciones si se usa la sesión multimedia
- Ejecución: `MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH` o `MediaSession`
- Resultado: Se envía el pedido de reproducción. Si la app elegida no admite ese control, se abre su búsqueda.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `media_stop`, `media_pause_spotify`, `media_stop_spotify`, `media_pause_youtube`, `media_stop_youtube` · MEDIA

`Pausar Spotify`, `pausar YouTube`, `parar Spotify` y `parar YouTube` controlan la sesión de la app nombrada. `Parar la música` elige la sesión si solo hay una reproduciendo. Si hay varias, Insto pide elegir una. El control requiere acceso a notificaciones. Cuando la app solo ofrece pausa, `parar` envía la orden de pausa.

## `navigate` · NAVIGATION

Iniciar ruta al destino con modo de viaje admitido.

- Equivalentes: llevame a Córdoba / navegá a Córdoba
- Parámetros: destination (texto, obligatorio): valor explícito del usuario; mode (DRIVING/WALKING/BICYCLING/TRANSIT, opcional): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: Maps directions
- Resultado: Ruta entregada a Maps
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `maps` · NAVIGATION

Buscar un lugar en el mapa.

- Equivalentes: buscá en Maps farmacias / buscá farmacias cerca de mí
- Parámetros: query (texto, obligatorio): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: Maps search
- Resultado: Buscar un lugar en el mapa
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `place_save` · NAVIGATION

Guardar dirección de casa o trabajo.

- Equivalentes: guardá mi casa en Avenida Colón 123 / mi casa es Avenida Colón 123
- Parámetros: alias (casa/trabajo, obligatorio): valor explícito del usuario; address (texto, obligatorio): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: SavedPlacesRepository
- Resultado: Guardar dirección de casa o trabajo
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `camera_photo` · CAMERA_RECORDING

Abrir cámara en modo foto sin disparar.

- Equivalentes: abrí la cámara / abrí la cámara de fotos
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
- Resultado: Abrir cámara en modo foto sin disparar
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `camera_video` · CAMERA_RECORDING

Abrir cámara en modo video sin iniciar grabación.

- Equivalentes: abrí cámara de video / abrí la cámara en modo video
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: MediaStore.INTENT_ACTION_VIDEO_CAMERA
- Resultado: Abrir cámara en modo video sin iniciar grabación
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `recorder_open` · CAMERA_RECORDING

Abrir grabadora para iniciar grabación con intervención del usuario.

- Equivalentes: abrí la grabadora / prepará una grabación de audio
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: MediaStore.Audio.Media.RECORD_SOUND_ACTION
- Resultado: Grabadora abierta; no se afirma grabación iniciada
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `recorder_stop` · CAMERA_RECORDING

Detener una grabación de audio.

- Equivalentes: detener una grabación de audio / quiero detener una grabación de audio
- Parámetros: ninguno
- Permisos: CAMERA/RECORD_AUDIO según captura
- Ejecución: Sesión de captura y URI de salida controlada por Insto
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Reconocí la captura, pero Insto no controla una sesión de grabación para esa acción. No inicié ni detuve ninguna captura. Podés pedir abrir cámara o grabadora.

## `battery` · DEVICE

Consultar porcentaje de batería.

- Equivalentes: cuánta batería queda / decime el nivel de batería
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: BatteryManager.BATTERY_PROPERTY_CAPACITY
- Resultado: Porcentaje real de batería o error si no disponible
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `accessibility_settings` · DEVICE

Abrir ajustes de accesibilidad.

- Equivalentes: abrí accesibilidad / mostrá configuración de accesibilidad
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings.ACTION_ACCESSIBILITY_SETTINGS
- Resultado: Abrir ajustes de accesibilidad
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `display_settings` · DEVICE

Abrir ajustes de pantalla.

- Equivalentes: abrí ajustes de pantalla / mostrá configuración de pantalla
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: Settings.ACTION_DISPLAY_SETTINGS
- Resultado: Abrir ajustes de pantalla
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `shortcut_run` · DEVICE

Ejecutar un acceso directo previamente integrado.

- Equivalentes: ejecutá mi acceso directo / activá mi atajo
- Parámetros: shortcutId (texto, obligatorio): valor explícito del usuario
- Permisos: sin acceso especial adicional
- Ejecución: ShortcutManager/launcher autorizado o integración exportada
- Resultado: Se informa la limitación local; no se cambia la acción ni se afirma éxito
- Disponibilidad: Ese acceso directo necesita una integración registrada. No ejecuté otro componente.

## `temporary_mode` · AUTOMATION

Aplicar modo temporal con duración explícita y restauración.

- Equivalentes: silenciá el teléfono durante una hora / poné no molestar durante una hora
- Parámetros: kind (MEDIA_VOLUME/SILENT/DND, obligatorio): valor explícito del usuario; seconds (entero 1..86400, obligatorio): valor explícito del usuario; percent (entero 0..100, opcional): valor explícito del usuario
- Permisos: android.permission.ACCESS_NOTIFICATION_POLICY; android.permission.MODIFY_AUDIO_SETTINGS para volumen/silencio; android.permission.POST_NOTIFICATIONS en Android 13+
- Ejecución: TemporaryModeManager y restauración con propiedad de ajustes
- Resultado: Modo aplicado solo con accesos y programación disponibles
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `temporary_mode_end` · AUTOMATION

Terminar el modo temporal y restaurar ahora.

- Equivalentes: terminá el modo y restaurá ahora / restaurá el volumen
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: TemporaryModeManager.end
- Resultado: Restauración del estado guardado si existe
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `call_direct` · CALLS

Iniciar llamada directa a un número explícito, con permiso y confirmación.

- Equivalentes: llamá directamente al +541112345678 / iniciá una llamada al +541112345678
- Parámetros: number (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: android.permission.CALL_PHONE
- Ejecución: Intent.ACTION_CALL tras confirmación local
- Resultado: Android inicia la llamada solicitada; no se afirma conexión
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `message_send` · MESSAGING

Enviar texto por la integración de WhatsApp a un número explícito, tras revisar destinatario y contenido.

- Equivalentes: mandá por WhatsApp a +541112345678 que diga Estoy llegando / enviá por WhatsApp a +541112345678 que diga Hola José
- Parámetros: number (texto, obligatorio): valor literal o selección explícita en Android; body (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: WhatsApp instalado y accesibilidad conectada/autorizada
- Ejecución: WhatsAppDispatcher con guardas de destinatario y texto existentes
- Resultado: Solicitud de envío entregada a WhatsApp; la automatización verifica destinatario y cuerpo. Sin otro destinatario por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_open` · FILES

Abrir un archivo con selección y permisos de Android.

- Equivalentes: abrir el archivo informe.pdf / abrir un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_search` · FILES

Buscar un archivo con selección y permisos de Android.

- Equivalentes: buscar el archivo informe.pdf / buscar un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_share` · FILES

Compartir un archivo con selección y permisos de Android.

- Equivalentes: compartir el archivo informe.pdf / compartir un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_delete` · FILES

Eliminar un archivo con selección y permisos de Android.

- Equivalentes: eliminar el archivo informe.pdf / eliminar un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_copy` · FILES

Copiar un archivo con selección y permisos de Android.

- Equivalentes: copiar el archivo informe.pdf / copiar un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_move` · FILES

Mover un archivo con selección y permisos de Android.

- Equivalentes: mover el archivo informe.pdf / mover un archivo
- Parámetros: name (texto, opcional): valor literal o selección explícita en Android
- Permisos: concesión de URI del Storage Access Framework
- Ejecución: ACTION_OPEN_DOCUMENT / OPEN_DOCUMENT_TREE y DocumentsContract
- Resultado: Selección nativa; se verifica nombre si se indicó, destino y confirmación antes de escribir. Eliminar no usa otro archivo por defecto.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `file_rename` · FILES

Renombrar un archivo con nombres exactos y selección Android.

- Equivalentes: renombrá el archivo "informe.pdf" a "final.pdf" / renombrar archivo "foto.jpg" a "viaje.jpg"
- Parámetros: name (texto, obligatorio): valor literal o selección explícita en Android; newName (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: concesión de URI de escritura
- Ejecución: ACTION_OPEN_DOCUMENT y DocumentsContract.renameDocument
- Resultado: Se verifica el archivo y se confirma el nombre antes de renombrar
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `calendar_query` · CALENDAR

Consultar eventos de un día exacto de la agenda.

- Equivalentes: qué tengo mañana / consultá mi agenda hoy
- Parámetros: day (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: android.permission.READ_CALENDAR
- Ejecución: CalendarContract.Instances con intervalo de día local
- Resultado: Eventos reales del día solicitado, solo con permiso
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `calendar_delete` · CALENDAR

Cancelar un evento guardado con título exacto, selección y confirmación.

- Equivalentes: cancelá el evento "Reunión" / eliminá el evento "Reunión"
- Parámetros: title (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: android.permission.READ_CALENDAR; android.permission.WRITE_CALENDAR
- Ejecución: CalendarContract.Events y selección explícita; recurrencias se revisan en Calendario
- Resultado: Solo se elimina el evento elegido y confirmado; nunca una serie recurrente por deducción
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `calendar_update` · CALENDAR

Modificar un evento elegido, o moverlo a fecha y hora completas.

- Equivalentes: editá el evento "Reunión" / mové el evento "Reunión" a mañana a las 17:00
- Parámetros: title (texto, obligatorio): valor literal o selección explícita en Android; newTime (texto, opcional): valor literal o selección explícita en Android
- Permisos: android.permission.READ_CALENDAR
- Ejecución: CalendarContract.Events para selección e Intent.ACTION_EDIT con cambios tipados
- Resultado: Editor de Calendario con evento exacto; conserva duración si no se indicó otra, requiere guardado en Calendario
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `routine_run` · AUTOMATION

Ejecutar una rutina local ya configurada.

- Equivalentes: ejecutá la rutina Estudio / activá mi rutina Estudio
- Parámetros: name (texto, obligatorio): valor literal o selección explícita en Android
- Permisos: sin acceso especial adicional
- Ejecución: ConfiguredRoutineStore y WorkflowRunner
- Resultado: Se revisan los pasos guardados antes de ejecutar, sin crear pasos a partir del pedido
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `camera_capture` · CAMERA_RECORDING

Capturar una foto mediante la aplicación nativa.

- Equivalentes: capturar una foto / quiero capturar una foto
- Parámetros: ninguno
- Permisos: android.permission.CAMERA
- Ejecución: ACTION_IMAGE_CAPTURE / ACTION_VIDEO_CAPTURE / RECORD_SOUND_ACTION con resultado y URI autorizada
- Resultado: Se abre la interfaz nativa para capturar; solo se informa archivo guardado cuando la app devuelve un resultado válido. Sin filtros ni ajustes adicionales.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `camera_record` · CAMERA_RECORDING

Capturar un video mediante la aplicación nativa.

- Equivalentes: capturar un video / quiero capturar un video
- Parámetros: ninguno
- Permisos: android.permission.CAMERA
- Ejecución: ACTION_IMAGE_CAPTURE / ACTION_VIDEO_CAPTURE / RECORD_SOUND_ACTION con resultado y URI autorizada
- Resultado: Se abre la interfaz nativa para capturar; solo se informa archivo guardado cuando la app devuelve un resultado válido. Sin filtros ni ajustes adicionales.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `recorder_start` · CAMERA_RECORDING

Capturar una grabación de audio mediante la aplicación nativa.

- Equivalentes: capturar una grabación de audio / quiero capturar una grabación de audio
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: ACTION_IMAGE_CAPTURE / ACTION_VIDEO_CAPTURE / RECORD_SOUND_ACTION con resultado y URI autorizada
- Resultado: Se abre la interfaz nativa para capturar; solo se informa archivo guardado cuando la app devuelve un resultado válido. Sin filtros ni ajustes adicionales.
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `routine_list` · AUTOMATION

Listar rutinas locales configuradas.

- Equivalentes: mostrá mis rutinas / qué rutinas tengo
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: ConfiguredRoutineStore con selección SAF e importación confirmada
- Resultado: Listar no ejecuta; importar reemplaza solo después de revisar las plantillas
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `routine_import` · AUTOMATION

Importar plantillas de rutinas revisadas desde JSON.

- Equivalentes: importá rutinas / configurá rutinas desde un archivo
- Parámetros: ninguno
- Permisos: sin acceso especial adicional
- Ejecución: ConfiguredRoutineStore con selección SAF e importación confirmada
- Resultado: Listar no ejecuta; importar reemplaza solo después de revisar las plantillas
- Disponibilidad: adaptador implementado; depende de app, versión y permisos

## `weather_temperature` · WEATHER

Consultar la temperatura y la sensación térmica medidas por el SMN en la estación de la localidad en uso (la habitual, la del teléfono o una nombrada). Ver [Clima del SMN](WEATHER-SMN.md).

- Equivalentes: qué temperatura hace / cuál es la sensación térmica / qué temperatura hace en Córdoba
- Parámetros: argument (`feels_like`, opcional): solo si se pregunta por la sensación térmica; content (lugar, opcional)
- Permisos: sin acceso especial adicional (red)
- Ejecución: datos abiertos del SMN «Estado del tiempo presente» (`zipopendata.php?dato=tiepre`), a pedido y sin token
- Resultado: valor publicado con la hora de medición; una medición de más de tres horas no se informa como actual
- Respaldo: Open-Meteo con las coordenadas del lugar, nombrado en la respuesta
- Disponibilidad: solo gramática local; no lo elige Gemini Decisions. Otro día o el pasado dan un aviso de alcance que remite al pronóstico de ese día

## `weather_rain` · WEATHER

Consultar la probabilidad de precipitaciones del SMN para la localidad en uso en las próximas seis horas. Ver [Clima del SMN](WEATHER-SMN.md).

- Equivalentes: va a llover / qué probabilidad de lluvia hay / va a llover en Rosario, Santa Fe
- Cuándo empieza y cuándo para (1.111.0, `start` y `stop`): cuándo llueve / llueve pronto (1.114.1) / está por llover / en cuánto llueve / cuánto falta para que llueva / en cuánto para de llover / falta mucho para que pare de llover. Responden Rainbow Weather, si hay clave, y Open-Meteo
- Parámetros: content (lugar, opcional). «¿Va a llover mañana?» es `weather_forecast`
- Permisos: sin acceso especial adicional (red)
- Ejecución: API `ws1` del SMN con la credencial anónima de su portada, a pedido; Open-Meteo con las coordenadas del lugar como respaldo nombrado
- Resultado: rangos publicados de hasta dos bloques del SMN que cubren la ventana; nunca promedios ni deducciones
- Disponibilidad: solo gramática local; no lo elige Gemini Decisions. **No verificado en vivo:** la portada del SMN respondió 403 de Cloudflare en la auditoría; si bloquea, Insto lo informa y no insiste

## `weather_forecast` · WEATHER

Consultar el pronóstico de hoy, de un día hasta 7 días después o del fin de semana (1.106.0) para la localidad en uso o una nombrada: mínima, máxima y cada parte del día. Ver [Clima del SMN](WEATHER-SMN.md#pronóstico-de-hoy-y-de-mañana).

- Equivalentes: pronóstico de hoy / pronóstico de mañana / qué tiempo hace hoy / cómo va a estar el tiempo mañana / va a llover mañana, con o sin «en {lugar}»
- Parámetros: argument (`today`, `tomorrow`, `weekend` o una fecha, obligatorio); content (lugar, opcional)
- Permisos: sin acceso especial adicional (red)
- Ejecución: en paralelo, API `ws1` del SMN (hasta 2,5 s) y el modelo numérico del SMN (`zipopendata.php?dato=pron5d`); Open-Meteo diario solo si ninguno cubre el día. Límite total de 6 s; después, el dato guardado de ese día o un aviso
- Resultado: tarjeta con «mín.–máx. °C», el día, la localidad, filas por parte del día (sin las ya terminadas hoy) y la fuente nombrada; una mínima ausente no se muestra ni se inventa
- Alias: «Pronóstico de hoy» y «Pronóstico de mañana» en **Ajustes → SMN y clima → Alias**
- Disponibilidad: solo gramática local; no lo elige Gemini Decisions. No lo activan «mañana a las 8 poneme una alarma» ni «lluvia de ideas»

## Horas, repeticiones y rangos dichos de otra forma (1.93.0)

Se resuelven en el teléfono, sin sumar entradas al catálogo, y pasan por `SemanticCommandGuard` como el resto:

- **Repetición de una alarma** (`WeekdayRepetition`, que también lee el control final): «todos los días», «de lunes a viernes», «los días de semana», «los lunes y miércoles», «los fines de semana», antes o después de la hora o antes del verbo. Hay una sola por pedido: «los lunes a las 7 y los martes a las 8» no crea nada.
- **Un solo día** («el sábado», «el próximo sábado»): el Reloj recibe una hora y no una fecha. La alarma se crea solo si la próxima vez que llega esa hora es ese día (`RelativeAlarm.nextDate`, la misma cuenta que hace el ejecutor). Si no, se explica.
- **Hora** (`ClockTime`, compartida por alarmas, agenda, modos y control final): minutos en cifras («8 y 10», «20 y 15»), «mediodía», «medianoche», «del mediodía» y «de la madrugada». «A las 8 y un timer de 10 minutos» sigue siendo las 8 y otra acción.
- **«Despertame» sin período**, con una hora de 4 a 11, es de la mañana. «Alarma a las 7», «despertame a las 3» y «despertame a las 12» preguntan. El control final acepta solo ese caso.
- **Eventos** (`CalendarRequestParser.read`, `ClockRange`): título, fecha y hora en cualquier orden, con un final («de 15 a 17», «a las 15 hasta las 17») y con lo que sigue a la hora dentro del título («reunión en Expanish»). El período del final vale para el comienzo («de 3 a 5 de la tarde»). Un rango invertido, incompleto o con las dos horas ambiguas se pregunta, y la respuesta conserva título y fecha. Lo que no se puede ubicar (otra fecha, una repetición) lleva a la pregunta habitual.
- **«El próximo martes» y «el martes que viene»** nunca son hoy, al crear, consultar, mover o cancelar. «El martes», dicho un martes con la hora ya pasada, es el siguiente al crear; en una consulta puede ser hoy.
- **`timer`:** «contame 10 minutos» y «contá 5 minutos», completos, y «(poné) otro timer de 10 minutos», que nunca toca los demás. «Contame 10 minutos de la historia de Roma» es una pregunta.
- **`dial`:** «ahora» y «ya» al final no son parte del nombre. «En 10 minutos» se explica: Insto no programa llamadas.
- **Volumen:** «de la música» es el multimedia. El del timbre, las alarmas, las llamadas y las notificaciones se explica sin cambiar nada. «De la tele» sigue siendo de Omniremote.

## Pedidos comunes sin forzar la lectura (1.90.0)

Ante la duda, Insto pregunta o consulta a la IA. Nunca ejecuta una lectura forzada.

- **«Cuánto (me) falta para…»:** es ruta con «llegar» o si nombra un lugar guardado, «lo de X», «casa», «el trabajo» o una
  dirección con altura o esquina. «Que suene/termine el timer» consulta el temporizador, con su nombre si lo dice. Lo
  demás no tiene respuesta local.
- **Agenda:** «qué es lo próximo que tengo en la agenda» y «qué es lo que sigue en mi agenda» son `calendar_query` con `next`.
- **WhatsApp:** «llamá a mamá por WhatsApp» explica que esas llamadas no están disponibles. No marca ni busca un contacto.
- **Volumen con un número:** «subí/bajá el volumen 10» o «en 10» cambia diez puntos, entre 0 y 100. «Al 10» y «a 10» fijan el
  valor. «Poné el volumen en 30» también lo fija. Android tiene pocos niveles de volumen (suelen ser 15): el cambio va al más
  cercano y es de un nivel como mínimo. «Subí el volumen 10 durante una hora» pide el nivel.
- **Volumen y brillo:** «un poco» y «un toque» valen en cualquier orden. El brillo acepta «al máximo», «al mínimo» y «a la mitad».
- **Brillo relativo:** «subí/bajá el brillo» cambia 20 puntos desde el brillo actual, entre 1 y 100. Si no se puede leer el
  actual, lo dice y no cambia nada.
- **Alarmas:** «menos cuarto», «menos diez» y «menos cinco» restan minutos, y el período es el de la hora resultante («12 menos cuarto
  de la noche» = 23:45). Sin período, pregunta. «Despertame en 20 minutos» y «una alarma para dentro de 8 horas» se redondean
  al minuto siguiente, con un máximo de 24 horas.
- **Avisos tras un tiempo:** «avisame / recordame / haceme acordar en 10 minutos (que saque la pizza)» es un `timer` con ese
  nombre. Los que exceden el máximo del temporizador siguen como antes. «Recordame a las 18…» y los avisos con fecha son
  recordatorios a una hora (1.94.0, al final de este documento).
- **Otras formas:** «sacá el (modo) silencio» (`silent_off`), «poné el celu en vibrador» (`vibrate_on`), «cuánta batería me
  queda» y «cómo estoy de batería» (`battery`), «pasá de canción» y «cambiá de tema» (`media_next`).

Lo que la persona enseñó a propósito para esas palabras se consulta antes y sigue ganando. Casos en `EverydayRequestsTest`.

## Reglas locales

Familias cerradas de pedidos que el catálogo no entiende. Están en `LocalRules.registry`, cada una con un identificador estable. Resuelven siempre en el teléfono, después del catálogo y antes de las frases aprendidas, con `RequestSafetyPolicy` antes y `SemanticCommandGuard` después. Hasta 1.90.0 estaban en prueba y había que activarlas; un respaldo con «Reglas activadas» se restaura igual y esa parte se ignora.

Una regla es un conjunto cerrado de formas verbales (voseo, tuteo, infinitivo y el subjuntivo de «quiero que…») seguido de un conjunto cerrado de finales, anclado en los dos extremos. Antes se quitan las muletillas («che», «dale», «a ver», «porfa», «por favor») y las fórmulas «¿podés…?» y «quiero que…». No hay expresiones abiertas. Si una forma coincide con dos reglas de acciones distintas, ninguna propone nada. Las negaciones, condiciones, preguntas, hipótesis y citas las rechaza `RequestSafetyPolicy` antes; el mismo verbo con otro objeto («seguí contando el cuento», «pará lo que estoy haciendo», «prepará algo de comer») no coincide.

| Regla | Familia | Acción |
| --- | --- | --- |
| `stopwatch.keep_counting` | «seguí / continuá contando el tiempo», «… con el conteo del tiempo» | Cronómetro: continuar |
| `stopwatch.stop_counting` | «dejá / pará de contar el tiempo (transcurrido)» | Cronómetro: pausar |
| `media.pause_what_plays` | «pausá / pará / detené / frená lo que estoy escuchando / lo que está sonando / lo que suena» | Multimedia: pausar |
| `camera.prepare_photo` | «prepará una foto con la cámara», «prepará la cámara para (sacar / tomar) una foto» | Abrir la cámara de fotos |

No hay ni habrá reglas de este tipo para llamadas, mensajes, archivos, lugares guardados, rutinas ni planes de varios pasos. Los eventos de calendario siguen pidiendo confirmación.

## Frases aprendidas

Una frase aprendida es un atajo: una frase tuya que Insto traduce a un comando
del catálogo. Hay dos maneras de sumarlas.

- **Automática.** Si Insto tuvo que interpretar un pedido de un solo paso con
  el modelo y confirmaste una ejecución exitosa, guarda la variante. Se admiten
  linterna, volumen, modo silencio o vibración, apertura de cámara o app,
  controles multimedia y cronómetro.
- **Manual.** En **IA → Frases aprendidas → Agregar frase**, o con la voz:
  «cuando diga luz, prendé la linterna» o «aprendé que modo estudio es ejecutá
  la rutina Estudio». La acción se escribe como un pedido que Insto ya entiende
  localmente. Además de lo anterior admite temporizadores, alarmas sin fecha,
  rutinas, navegación, búsquedas de música y video, ajustes, No molestar y las
  consultas del SMN (temperatura, lluvia y pronóstico, grupo
  «Clima (SMN)» del editor).

Las llamadas, los mensajes, los archivos y los cambios de calendario nunca se
asocian a una frase. Una coincidencia usa la ruta local con todos sus
controles. Las preguntas, las negaciones y las condiciones no coinciden. Los
comandos del catálogo tienen prioridad, así que no se puede enseñar una frase
que Insto ya entiende. Para corregir, decí «corregí esta frase: abrí YouTube»
o «olvidá esta frase». Las dos órdenes actúan sobre la última frase usada o
aprendida. La guía completa está en
[Insto · frases aprendidas](releases/Insto-frases-aprendidas.md).

## Accesos directos de aplicaciones

El intent local **execute_app_shortcut** utiliza el catálogo del dispositivo y se puede usar como paso de un workflow. Consultá la [guía de accesos directos](APP-SHORTCUTS.md).

## Pedidos encadenados, resumen del día y recordatorios por lugar (1.39.0)

Estas tres funciones se resuelven en el teléfono, antes de Gemini y sin sumar entradas al catálogo:

- **Pedidos encadenados** (`CompoundRequestParser`): dos o tres órdenes unidas por «y», «y después», «y también», «y además», «después» o «luego». Se corta solo donde después del conector viene un verbo de orden, y es una cadena solo si **cada** parte sola es una orden local de este catálogo (o una frase aprendida exacta; las estructuras aprendidas no) y pasa `RequestSafetyPolicy` y `SemanticCommandGuard`. Si no, el pedido entero sigue igual que antes. Pasos admitidos: alarmas, temporizadores, volumen, linterna, silencio/vibrar/No molestar y modos temporales, multimedia, abrir una app, navegar o buscar en el mapa, búsquedas de música, Spotify o YouTube, eventos de calendario, ajustes, la cámara y ver alarmas o temporizadores. Nunca llamadas, mensajes, archivos, borrados, rutinas, importaciones, Instinct, accesos directos ni el cronómetro. Los casos están en `IntentCoverageTest` (`chainCases`).
- **«¿Cómo viene el día?»** (`DayBriefingParser`): solo la frase completa («¿cómo viene el día?», «resumen del día», «¿qué me espera hoy?», «¿cómo viene mañana?», «resumen de mañana»). «¿Qué tengo hoy?» sigue siendo `calendar_agenda`. Cada resumen nombra los recordatorios con hora de su día (`TimeReminder.occurrence`): hoy, los que faltan; mañana, todos los de ese día, incluidos los que se repiten. Los de estado o lugar van en los dos, salvo que venzan antes de que empiece el día.
- **Recordatorios por lugar** (`UserReminderParser` con `PlaceRules`): «cuando llegue a casa», «cuando salga del trabajo», «cuando esté en casa». La condición `PLACE` es solo de los recordatorios de la persona: `ContextRuleSpec.parse` no la lee en una orden de Instinct.

## Notas y listas, seguimientos, apodos y Ajustes por voz (1.40.0)

Se resuelven en el teléfono, antes de Gemini, sin sumar entradas al catálogo y con `RequestSafetyPolicy` antes (negaciones, condiciones, hipótesis y preguntas que no son de lectura nunca ejecutan):

- **Notas y listas** (`NotesCommandParser`): «anotá leche en la lista del súper», «agregá pan y huevos a la lista del súper», «sumá yerba a la lista», «sacá la leche de la lista», «tachá el pan», «ya compré la yerba», «¿qué hay en la lista del súper?», «leeme la lista», «¿qué listas tengo?», «vaciá la lista del súper» (con confirmación), «anotá: llamar al contador», «anotá que el lunes viene el plomero», «¿qué anoté?», «mis notas». Entran 1000 notas sueltas (`NotesBook.MAX_NOTES`); con el libro lleno la nueva no se guarda, se avisa y ninguna se borra. «La lista» es la última usada, o el súper; «lista de compras» y «del supermercado» son el súper. Una frase con «agenda», «calendario», «evento», «turno», «cita», «alarma», «recordatorio» o «reunión» no es una nota. Agregar y sacar ítems pueden ir en un pedido encadenado («anotá pan y poné un timer de diez minutos»); vaciar y compartir, no. Nunca van a Instinct, a la bitácora ni al buzón, y «otra vez» no los repite.
- **Seguimientos con contexto** (`FollowUpResolver`, 2 minutos, en memoria): después del clima, «¿y mañana?», «¿y el finde?», «¿y en Rosario?»; después de la agenda, «¿y mañana?», «¿y el lunes?»; después de una lista, «agregá también café». Las correcciones («mejor a las 8», «que sean veinte») siguen siendo de `ActionCorrectionParser`, con confirmación. Sin contexto válido, la frase sigue el camino de siempre.
- **Apodos** (`ContactMemory.parseNickname`): «guardá a Juan Pérez como el contador», «mamá es María López», «la Colo es Carolina Gómez». «X es Y» cuenta solo con una palabra de familia o con «mi / el / la» y una o dos palabras. Después, «llamá a mamá» y «mandale a la Colo que llego tarde» usan el apodo antes que la agenda, siempre con la confirmación de siempre, que muestra el nombre completo y el número.
- **Ajustes por voz** (`SettingsIndex.parseVoice`): «abrí los ajustes del clima», «ajustes de Instinct», «configurá los lugares». Si nombra una sección, abre Ajustes en esa sección; si no, abre Ajustes con la búsqueda escrita. Lo que hoy abre los ajustes de Android («abrí los ajustes del wifi») sigue igual.
- **Frases que la IA resolvió:** con el chip «¿La próxima vez lo hago sin IA?» la frase pasa a [Frases aprendidas](LOCAL-LEARNING.md) como una frase de la persona.

## Catálogo de capacidades y franja «Ahora» por voz (1.44.0)

Se resuelven en el teléfono, antes de Gemini y sin sumar entradas al catálogo; solo la frase completa, como «¿cómo viene el día?»:

- **«¿Qué podés hacer?»** (`UserCapabilityCatalog.parseVoice`): «¿qué podés hacer?», «¿qué sabés hacer?», «ayuda» y «¿qué puedo pedirte?» abren la pantalla «Qué puede hacer Insto». «¿Qué podés hacer con las alarmas?», «… con las listas» o «… sobre el clima» la abren en esa categoría, si la palabra nombra una sola. Con «Leer respuestas en voz alta», lee los nombres de las categorías o tres ejemplos. «Ayudame a estudiar…» no coincide y sigue su camino. Cada ejemplo del catálogo pasa por su parser local en `UserCapabilityCatalogTest`.
- **«¿Qué tengo puesto?»** (`NowStrip.parseVoice`): «¿qué tengo puesto?», «¿qué está corriendo?», «¿qué dejé activo?» y «¿cuánto le falta al timer?» despliegan la franja «Ahora» del panel y leen hasta tres cosas (timers, modo temporal, pedidos en espera, recordatorios por lugar o estado). Sin nada andando: «No dejé nada corriendo.».

## Feriados (1.58.0)

Se resuelven en el teléfono, antes de Gemini y sin sumar entradas al catálogo; solo la frase completa (`HolidayQuestion.parse`):

- **«¿Cuándo es el próximo feriado?»**, «¿cuál es el próximo feriado?» (1.61.0: también «¿cuándo hay feriado?», «¿cuál es el siguiente feriado?», «¿qué feriado viene?», «¿cuánto falta para el próximo feriado?»): el primero desde hoy, con su tipo (inamovible o trasladable) y, si antes cae un día no laborable, ese día aparte.
- **«¿Mañana es feriado?»**, «¿hoy es feriado?», «¿pasado mañana es feriado?», **«¿el lunes es feriado?»** (el próximo lunes, sin contar hoy): sí, no, o «no es feriado, pero es día no laborable».
- **«¿Cuántos feriados quedan este año?»**: los feriados que quedan después de hoy, y los días no laborables aparte; la tarjeta los lista.
- **«¿Cuál es el próximo fin de semana largo?»**, «¿cuándo es el próximo finde largo?»: tres o más días seguidos entre fin de semana, feriados y días no laborables; si cuenta un día no laborable, lo dice.

La lista es la de ArgentinaDatos (`https://api.argentinadatos.com/v1/feriados/{año}`), pedida por el cliente HTTP único de la app (`ProviderHttp`) y guardada en el teléfono (`HolidayStore`: este año y el próximo, con escritura atómica). Se actualiza como mucho una vez por semana y enseguida cuando cambia el año. Sin conexión, responde con lo guardado y dice que la lista puede estar incompleta. La respuesta es una tarjeta del panel y se lee en voz alta si «Leer respuestas en voz alta» lo permite. «Inamovible» y «trasladable» son feriados; un «puente» o un «día no laborable» se nombra como tal, nunca como feriado.

El aviso de la víspera («Mañana es feriado (…) y tenés una alarma a las 7:00», con «Abrir Reloj» y «Ahora no») está en **Ajustes → Sugerencias proactivas → Feriados**, encendido de fábrica, a las 21:00 o a la hora elegida. Solo aparece si la próxima alarma que conoce Android cae mañana; nunca cambia la alarma y avisa una sola vez por feriado. El Centro de salud muestra la última actualización, la fuente y el último fallo.

El aviso inverso (1.61.0), **Ajustes → Sugerencias proactivas → Día laborable sin alarma**, apagado de fábrica y a la misma hora: «Mañana (martes 10 de noviembre) es día laborable y no tenés ninguna alarma puesta», con «Abrir Reloj» y «Ahora no» (`Holidays.missingAlarm`). Día laborable es de lunes a viernes y fuera de la lista (ni feriado, ni puente, ni día no laborable). Avisa si Android no conoce ninguna alarma o la próxima cae después de mañana; si la próxima es más tarde hoy no dice nada, porque no se sabe si hay otra mañana. Sin la lista del año de mañana tampoco avisa: mañana podría ser feriado. Nunca pone la alarma y avisa una sola vez por día.

Los dos avisos siguen la alarma (1.62.0). Cuando cambia la próxima alarma (`AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED`, recibido por `ProactiveReceiver`), se vuelven a mirar con `Holidays.stillValid`, solo si están en pantalla: el de día laborable se retira si ahora hay una alarma para ese día; el de feriado se retira si ya no hay alarma ese día y, si la alarma cambió de hora, dice la nueva. Si la próxima alarma es antes de ese día no se toca nada: no se sabe qué hay después. Nunca se publica un aviso nuevo por este camino ni se vuelve a avisar ese día. «Abrir Reloj» (y tocar el aviso) abre las alarmas del Reloj y cierra el aviso. Contadores en el Centro de salud: avisos retirados y avisos corregidos.

## Recordatorios a una hora (1.94.0)

`TimeReminderParser` se consulta en el panel después de `UserReminderParser` (los que dependen de un estado) y antes de las
cadenas. No suma entradas al catálogo ni llama a un modelo.

- **Verbos:** «recordame», «acordame», «haceme acordar (de)» y «avisame … que/de …». «Avisame a las 8 cómo salió Boca» pide
  información y sigue como antes.
- **Cuándo:** las palabras del momento van junto al verbo o al final. Lo del medio es parte del texto. Las horas las lee
  `ClockTime`, las fechas `CalendarSelectionParser` y las repeticiones `WeekdayRepetition`.
- **Lo que falta se pregunta:** «recordame comprar pan» pregunta cuándo; con el día y sin la hora, pregunta la hora; «a las 8»
  pregunta mañana o noche. La respuesta conserva el texto y el día. Con un evento a la vista, «recordame llevar los
  documentos» sigue siendo sobre ese evento.
- **Hora ya pasada:** sin día dicho, es mañana. Con «hoy», lo dice y no guarda nada.
- **Siempre confirma** con texto, día y hora. El texto solo se muestra: nunca se ejecuta como una orden.
- **Guardado y aviso:** `TimeReminderBook` guarda la fecha y la hora locales en `time-reminders.json` y arma una sola alarma,
  para el próximo. Se rearma al reiniciar, actualizar, cambiar la hora, la zona o el permiso de alarmas y al abrir Insto. Sin
  permiso de notificaciones no guarda. Sin alarmas exactas guarda y avisa que puede llegar con demora.
- **El agente** ve cuántos hay, nunca el texto.

Casos en `TimeReminderParserTest`, `TimeReminderBookTest` y `LocalCommandPipelineTest`.

### Atados a un evento (1.106.0)

«Recordame mandar la tarea 15 minutos antes de la clase con Juliana», «… cuando termine la clase con Juliana», «avisame media hora
antes de la clase». `EventReminderParser` los lee antes que `UserReminderParser`. «Cuando termine la reunión», sin nombre, sigue
siendo un recordatorio por estado.

- **Qué evento:** el próximo de los 60 días siguientes que coincide (`DeviceCalendar`, `CalendarTitles`). Si coinciden eventos
  con distinto nombre, pregunta cuál. Sin coincidencias, de todo el día o con el momento ya pasado, lo dice y no guarda nada.
  «Antes de cada clase» no está disponible: es para una sola ocurrencia.
- **Permiso y bloqueo:** pide leer el calendario recién ahí. Con el teléfono bloqueado sigue la regla de las consultas a la agenda.
- **Confirma** con el texto, el evento y la hora exacta.
- **Guardado:** es un `TimeReminder` con `EventAnchor` (evento, comienzo original de la ocurrencia, título, inicio o fin y
  minutos). La hora calculada queda guardada: suena aunque no se pueda leer el calendario.
- **Si el evento cambia:** `EventLocator` lo busca de nuevo al cambiar el calendario (`EventReminderJobService`), al abrir
  Insto, al reiniciar y antes de avisar. Una ocurrencia movida se encuentra por `ORIGINAL_ID` y `ORIGINAL_INSTANCE_TIME`. Si pasó
  a más tarde se reprograma sin mostrar nada. Un recordatorio ya avisado no vuelve.
- **Si se borró:** avisa a la hora que tenía y lo aclara. Sin permiso, o si la lectura falla, avisa como siempre y no dice que
  se borró.
- **«Recordarme en 10 min»** queda suelto del evento.
- **Copias:** viaja en la copia de Insto y en la de Android. El número del evento no viaja: se busca por título y hora y, si no
  está, conserva la hora fija. Un Insto anterior lo lee como un recordatorio a esa hora.
- **Modelo:** `reminder_event` en el contrato. Solo, nunca dentro de un plan: la tarjeta tiene que mostrar la hora.

Casos en `EventReminderTest` y `EventReminderFlowTest`.
