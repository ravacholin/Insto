# Dictado con destino y «Respondele a X» (1.79.0)

Dos funciones que comparten el dictado del panel (`speech/DictationController.kt`) y el envío habitual de WhatsApp.
Ninguna agrega un camino de envío nuevo sin confirmación: todo lo que sale hacia otra persona pasa por la
confirmación habitual (mantener apretado) y por `ActionExecutionCoordinator`, con su registro en el historial.

## B. Dictado con destino

Con el dictado en DONE, debajo del texto, una fila de chips:

| Chip | Qué hace |
| --- | --- |
| Mandar a… | Pregunta a quién («Decí o escribí el nombre»). El nombre sigue el flujo de WhatsApp de siempre (`PlatformAction.MESSAGE_SEND`): apodos, elección de contacto recordada, opciones si hay varios, y la confirmación. El cuerpo es el texto de la tarjeta. |
| Nota | Guarda el texto como nota suelta en `NotesStore` (la tarjeta de notas, con «Deshacer»). El largo máximo de una nota pasó de 280 a 2.000 caracteres (20.000 desde 1.113.0) para que un dictado entre entero. Si no hay lugar para otra nota (1000), lo avisa y el dictado queda en la tarjeta. |
| Al Dot (o el nombre configurado) | Manda el texto con `AgentTransport.current`, igual que un pedido explícito al agente (misma bandeja de salida y mismo aviso «Enviado/En cola»). Las respuestas del Dot no se muestran en Insto. |
| Copiar | Deja el texto en el portapapeles. Es el único chip que usa el portapapeles. |

- El último destino usado va primero (`DictationDestinationMemory`, solo el nombre del destino en
  `SharedPreferences`). Sin historial, el orden es Mandar a…, Nota, Al Dot, Copiar.
- Los chips no aparecen mientras se edita el texto ni mientras la IA lo reescribe (`State.choosable`).
- **Sin carreras.** Elegir un destino devuelve una `Delivery` con el texto que se ve en ese momento, la generación
  del dictado y una revisión del texto. Editar, deshacer, pedir «IA», recibir su respuesta, cerrar o empezar otro
  dictado invalidan la entrega (`isCurrent`). Si la confirmación de un envío llega con una entrega vencida, no se
  envía nada y el panel pide elegir el destino de nuevo.
- **Por voz**, con el dictado en DONE y el panel abierto, el clasificador local `speech/DictationVoice.kt` (sin
  Gemini ni Groq) reconoce «mandáselo a X», «guardalo como nota» y «mandáselo al Dot» (o al nombre del agente).
  Cualquier otra frase sigue el circuito habitual.

## C. «Respondele a X»

«Respondele a Juan que sí, que llego a las 8», «contestale a mamá», «decile a Juan que llego tarde».

### Interruptor y privacidad

- Ajustes → Servicios → **Responder WhatsApp desde Insto**, apagado por defecto (archivo de bandera en
  `noBackupFilesDir`, leído una vez y cacheado en memoria).
- **Apagado:** `NotificationAccessService` mira primero el interruptor y no lee nada de la notificación, ni el paquete,
  como antes. El parser de respuestas no se consulta: «decile a Juan que llego tarde» sigue su camino de hoy (el
  envío común por WhatsApp). Apagarlo borra en el momento lo que hubiera en memoria.
- **Encendido**, solo para `com.whatsapp` y `com.whatsapp.w4b`, `WhatsAppReplyStore` guarda **solo en memoria**:
  - la clave de la conversación (el `shortcutId` de la notificación o su clave);
  - el título de la conversación (`EXTRA_CONVERSATION_TITLE`, o `EXTRA_TITLE` en un chat individual);
  - si es un grupo (`EXTRA_IS_GROUP_CONVERSATION`);
  - la `Notification.Action` de responder con su `RemoteInput`.
- **Nunca** se lee el texto de los mensajes (`EXTRA_TEXT`, `EXTRA_MESSAGES` y similares). Nada de esto se
  persiste, se registra ni se manda a un modelo o al Dot. El título tampoco va a ninguna IA. La coincidencia con el
  contacto es local: el nombre dicho, el contacto de un apodo (`ContactMemory`) y la normalización de siempre.
- Límites: como mucho **20** conversaciones. Cada una vence **6 horas** después de su notificación, o antes si la
  notificación se quita. Se descartan las notificaciones de resumen (group summary). Un grupo solo se elige si el
  pedido dice su nombre exacto, nunca por un apodo ni por el primer nombre.
- El historial registra el resultado con el nombre tal como se dijo, nunca con el título de la conversación. El
  título aparece solo en la tarjeta de confirmación, que no se registra.

### Flujo

1. **Parser local** (`WhatsAppReplyParser`): «respondele / contestale / decile a X (que …)?». Con texto, ese texto es
   el cuerpo. Sin texto, el panel abre un dictado para el cuerpo, la tarjeta dice «Respuesta a X» y su primer
   chip es «Responder a X» (por voz: «mandalo» o «respondele»). «Decile a mamá que estoy llegando a casa» sigue
   siendo «Avisar cuándo llegás».
2. **Resolución** (`PlatformAction.MESSAGE_REPLY`): si en memoria hay una notificación viva de X con `RemoteInput`,
   se envía por esa acción, sin abrir WhatsApp. Si no hay ninguna, o si hay más de una posible, se usa el envío
   actual `MESSAGE_SEND` a X, con la elección de contacto de siempre.
3. **Confirmación**: siempre la habitual, antes de enviar. La tarjeta dice la vía: «Respuesta directa a …» o «Enviar
   por WhatsApp a …».
4. **Fallas**: si `PendingIntent.send` falla o la notificación ya no está al confirmar, el resultado queda incierto
   (criterio de la etapa 5). La tarjeta ofrece «Mandar por WhatsApp» con un toque, que vuelve a pedir confirmación.
   Nunca se reintenta solo.
5. La corrección por voz y «otra vez» se comportan como con un envío de WhatsApp: un mensaje no se corrige por voz
   y repetirlo exige una confirmación nueva.

### Identidad del destinatario (1.80.0)

`phone/WhatsAppReplyIdentity.kt`. Elegir por nombre pasa una sola vez, al preparar; al confirmar se valida la
referencia exacta y nunca se vuelve a elegir.

- **`ReplyRecipient`**: app (`com.whatsapp` o `com.whatsapp.w4b`), perfil de Android (`sbn.user`), id de la
  conversación (`shortcutId` o clave), si es grupo y el título. Dos chats con el mismo nombre en WhatsApp y en
  Business, en el perfil personal y el de trabajo, o un grupo y una persona homónimos son destinatarios distintos. La
  tarjeta los distingue: «Ana (WhatsApp Business, perfil de trabajo)», «Familia (grupo)».
- **`WhatsAppReplyBindings`**: al preparar se crea un vínculo con un id de operación, el comando exacto (texto y
  nombre), el destinatario y la sesión del panel. Vale **una vez** y **5 minutos**; como mucho 8 abiertos. Al
  confirmar se consume: si falta, ya se usó (repetición accidental), el mensaje se editó, venció o es de otra sesión
  (la sesión se canceló o se reabrió el panel), **no se envía** y se dice el motivo preciso.
- **Notificación actualizada:** WhatsApp reemplaza la notificación con cada mensaje nuevo. Se renueva la acción de
  responder solo si es la misma app, el mismo perfil y la misma conversación (`sameIdentity`); otra conversación con
  el mismo título no la renueva.
- **Al invalidarse:** «No envié la respuesta a X: <motivo>. No se eligió otro chat. Podés mandarla por WhatsApp con
  una nueva confirmación.» con «Mandar por WhatsApp» (`MESSAGE_SEND`, que vuelve a pedir confirmación). Si
  `PendingIntent.send` falló después de intentarlo, el resultado es **incierto** (pudo haber salido), no «no enviado».
- Los ids viven solo en memoria: no se guardan, no van a la IA, al catálogo del agente, al historial ni a la
  bitácora. Las restricciones de grupos (nombre exacto) y la confirmación con mantener apretado no cambian.

### Recuperación y sincronización (1.80.0)

- `WhatsAppReplyStore` se reconstruye desde `activeNotifications` al conectarse el servicio de notificaciones, al
  reconectarse, al activar la función y cuando una preparación encuentra el almacén sin sincronizar. No hay sondeo ni
  servicios nuevos: es una lectura puntual en la cola de fondo (`whatsapp-reply-reconcile`).
- La reconstrucción usa la hora de cada notificación (`postTime`, nunca posterior a ahora): **no renueva la
  antigüedad**, así que el vencimiento de 6 horas sigue siendo el de la notificación.
- Incremental: una notificación reemplazada actualiza su entrada; una quitada fuera de orden solo borra la entrada si
  es la misma notificación (`sbn.key`), nunca una más nueva de la misma conversación; si la misma notificación pierde
  el `RemoteInput`, la entrada se quita; los resúmenes se ignoran; varias notificaciones de una conversación quedan en
  la más reciente.
- Al desconectarse el servicio o revocarse el acceso, el almacén se vacía y queda «sin sincronizar»; al apagar la
  función se vacía junto con los vínculos pendientes.
- Privacidad: apagado por defecto, sin permisos nuevos, nunca `EXTRA_TEXT` ni `EXTRA_MESSAGES`, solo memoria.
- **Parser:** los signos de pregunta del mensaje se conservan («Respondele a Juan que ¿a qué hora llegás?», «Contestale
  a mamá que sí, ¿necesitás algo más?», «Decile a Pedro que no sé. ¿Vos qué pensás?»). Un nombre con signos no es un
  destinatario y los avisos de llegada siguen teniendo precedencia.
- **Centro de salud:** chequeo `whatsapp.reply` y, en Métricas, una línea sin nombres: servicio conectado, función
  activa, cantidad de conversaciones, última revisión y si hay respuesta directa o por qué no.

## Pruebas

- `DictationControllerTest`: el destino recibe el texto visible, una reescritura tardía no cambia un envío ya
  elegido, un dictado nuevo invalida el envío y se recuerda el último destino.
- `DictationVoiceTest`: las frases de destino y lo que sigue el circuito habitual.
- `WhatsAppRepliesTest`: parser; interruptor apagado (no se guarda nada y «decile…» no es una respuesta);
  sin campo para el texto de los mensajes; vencimiento y límite de 20; grupos y resúmenes; respuesta directa con
  notificación viva y caída a `MESSAGE_SEND` sin ella; un `send` fallido queda incierto y no se reintenta.

- `WhatsAppReplyIdentityTest` (1.80.0): cambio de conversación entre preparar y confirmar, notificación que
  desaparece, actualización legítima, homónimos, WhatsApp y Business, perfiles, grupos con el mismo nombre,
  confirmación vencida, mensaje editado, sesión cancelada, repetición accidental y la alternativa con nueva confirmación.
- `WhatsAppReplyReconcileTest` (1.80.0): reconstrucción sin renovar antigüedad, quitas fuera de orden, `RemoteInput`
  perdido, desconexión y apagado, resumen del Centro de salud sin nombres y signos de pregunta en el parser.

## Pendiente de probar en el teléfono

- Respuesta directa en el Moto g con Android 16: que WhatsApp acepte el `RemoteInput` enviado desde Insto y que la
  notificación se actualice.
- Conversación sin notificación (por ejemplo, ya leída): caída al envío común por WhatsApp.
- Grupos: que se excluyan salvo con el nombre exacto, y que el título de grupo se lea como se espera.
- 1.80.0: reconstrucción al reiniciar el servicio de notificaciones (quitar y volver a dar el acceso) y al activar la
  función con chats ya notificados; perfil de trabajo y WhatsApp Business en el mismo teléfono; que `sbn.key` y
  `shortcutId` se mantengan estables cuando WhatsApp actualiza la notificación de un chat.
