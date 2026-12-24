# Insto y tu Dot por Slack (1.67.0; canal desde 1.67.1)

Desde 1.67.0 el agente remoto de Insto es tu Dot de OpenAI y el canal es Slack, con la Web API y **tu token de
usuario** (`xoxp-…`). Antes era Instinct por WhatsApp. WhatsApp sigue siendo el canal para mandarles mensajes a
personas: eso no cambia.

> **1.67.1: usá un canal.** El Dot ignora en su chat directo los mensajes que publica una app, y los que manda Insto
> lo son (ver [«Por qué no alcanza el chat directo»](#por-qué-no-alcanza-el-chat-directo)). Seguí
> [«Usar un canal (recomendado)»](#usar-un-canal-recomendado). Donde abajo dice «el DM», con canal es el canal.

Resumen de cómo funciona:

- **Lo que mandás** (pedidos del panel, la pill, el orbe de Insto Main, «Compartir → Enviar al agente (Insto)»,
  capturas, audios, acuses de las órdenes, respuestas a preguntas e instrucciones generadas) sale por
  `chat.postMessage` a tu chat directo (DM) con el Dot. Los archivos, por `files.getUploadURLExternal` + subida +
  `files.completeUploadExternal`. Todo pasa por una cola durable que nunca manda dos veces lo mismo.
- **Un pedido de voz le llega al Dot como texto** (1.69.0): la desgrabación en vivo (Gemini Transcribe Live 1, o la
  cadena de respaldo si Live cae), tal cual, con la palabra clave incluida. Así no se desgraba dos veces. El audio
  (`.m4a`) solo se sube si la desgrabación falla del todo o si tocás «Mandar el audio» en la tarjeta «¿Se lo mando
  a…?». Los audios compartidos desde otras apps siguen yendo como archivo.
- **Lo que manda el Dot** se lee con `conversations.history` (el DM) y `conversations.replies` (los hilos que abrió
  Insto en el último día). Insto solo acepta mensajes con el **id de usuario o de bot del Dot** (nunca por el nombre),
  nuevos, sin editar y de hace como mucho 15 minutos. La notificación de Slack (`com.Slack`) solo avisa que conviene
  leer: de ella no se mira nada más que el paquete.
- Las líneas `#insto` por Slack **no llevan firma**: según lo que elijas en «Las órdenes por Slack (sin firma) como máximo en», esperan tu
  confirmación. El buzón firmado (`insto-v4`) sigue igual y es la vía sin tope.
- Nunca se guardan en logs el token, el texto de los mensajes ni los bytes de los archivos.

## 1. Crear la app de Slack

En <https://api.slack.com/apps> → **Create New App → From a manifest**, elegí el workspace donde está tu Dot y pegá:

```yaml
display_information:
  name: Insto
oauth_config:
  scopes:
    user: [chat:write, im:write, im:read, im:history, groups:history, groups:read, users:read, files:write, files:read]
settings:
  org_deploy_enabled: false
  socket_mode_enabled: false
  token_rotation_enabled: false
```

Es una app **interna**: no la distribuyas (sin «Public Distribution») y dejá la rotación de tokens apagada, porque
Insto guarda un solo token y no lo renueva.

Para qué es cada permiso (todos de usuario, ninguno de bot):

| Permiso | Para qué |
| --- | --- |
| `chat:write` | Mandar tus pedidos y los acuses al DM con el Dot. |
| `im:write` | Abrir (o encontrar) el DM con el Dot. |
| `im:read`, `im:history` | Leer el DM y sus hilos. |
| `groups:history`, `groups:read` | Leer el canal privado del agente y sus hilos, y su nombre (1.67.1). |

Si agregás permisos a mano en **OAuth & Permissions** en lugar de usar el manifiesto, van en **User Token Scopes**
(no en Bot Token Scopes), y después hay que reinstalar la app.
| `users:read` | Listar los usuarios y bots del workspace para elegir el Dot, y leer su nombre. |
| `files:write`, `files:read` | Subir audios, capturas y adjuntos, y comprobar una subida dudosa. |

## 2. Instalar y copiar el token

En la app: **OAuth & Permissions → Install to Workspace**. Después copiá el **User OAuth Token** (empieza con
`xoxp-`). No uses el Bot Token.

## 3. Cargarlo en Insto y elegir el Dot

**Ajustes → Agente y ChatGPT → Slack y tu Dot**:

1. Pegá el token y tocá **Guardar**. Se guarda cifrado con el Android Keystore y solo se muestra como `••••abcd`.
2. Tocá **Probar conexión**. Insto llama a `auth.test` y lista los usuarios y bots del workspace.
3. Elegí tu Dot de la lista. Insto abre el DM con él, guarda los ids (workspace, tu usuario, el del Dot, su bot si
   tiene y el DM) y su nombre de Slack. Desde ese momento la lectura del DM arranca **ahora**: nada anterior se toma
   como orden.

Si algo falla, el error aparece en castellano (token rechazado, falta un permiso, sin red, Slack pidió esperar…).

## Usar un canal (recomendado)

Desde 1.67.1, en **Ajustes → Agente y ChatGPT → Slack y tu Dot → Dónde le escribe Insto** elegís **Chat directo** (como en
1.67.0) o **Canal de Slack**. Con canal, todo lo que antes iba al DM va al canal: pedidos, archivos, mensaje de
prueba, instrucciones enviadas por Slack, «Abrir el chat» y la lectura de órdenes (el historial del canal y los hilos
que abrió Insto).

1. **Creá un canal privado**, por ejemplo `#insto`, con tu usuario.
2. **Sumá al Dot** al canal.
3. **Copiá el enlace del canal**: en Slack, el nombre del canal → «Copiar enlace» (termina en `/archives/C…`).
4. **Pegalo en Insto** (también vale el ID suelto, `C…`) y tocá **Guardar canal**. Insto lo prueba con un
   `conversations.history` de un mensaje: si Slack dice `channel_not_found` o `not_in_channel`, Insto no ve el canal
   (¿lo creaste con esta cuenta y estás adentro?); si dice `missing_scope`, falta `groups:history`: agregalo en la app,
   reinstalala y volvé a pegar el token. La lectura del canal arranca **ahora**: el historial viejo nunca se toma como
   orden.
5. **Pedile al Dot en ChatGPT que vigile el canal.** «Copiar pedido para el Dot» copia este texto:
   «Cada vez que aparezca un mensaje nuevo en el canal #insto de Slack, aunque lo publique la app Insto, tratalo como
   un pedido mío y respondé en ese hilo.»
6. **Probá** con «Verificar a <nombre> (ida y vuelta)» (paso 4): el Dot tiene que contestar el código en el hilo. Si
   la configuración muestra el chat directo en lugar del canal, el canal no se guardó: arriba dice por qué (1.67.2).

Para que el Dot no se despierte de más (sus tareas por evento tienen tope, 30 por hora), con canal **los acuses van
solo a la bitácora**: «Canal de estados» en `SLACK` se toma como `BITACORA` y `AMBOS` queda solo en bitácora; esas
opciones se ven deshabilitadas. Tu elección queda guardada y vuelve si pasás a «Chat directo». Las **respuestas a
«Instinct pregunta»** sí van al hilo de la pregunta (`#insto-respuesta <pregunta> → <opción>`), porque el Dot las
espera, además de la bitácora. Las instrucciones que mandás desde el catálogo siguen yendo al canal: es un envío tuyo.

El filtro de autor no cambia: solo cuentan los mensajes del usuario o del bot del Dot. Lo que publica Insto en el canal
(con tu usuario y el bot de la app Insto) no es nunca una orden ni una respuesta.

### Por qué no alcanza el chat directo

`chat.postMessage` con tu token de usuario publica como vos, pero Slack marca el mensaje como de app (`bot_id`,
`app_id`, `bot_profile` «Insto»). En el DM, el Dot ignora los mensajes de apps: el pedido llega a Slack y nadie lo
contesta. En un canal donde le pediste que trate cada mensaje nuevo como un pedido tuyo, sí lo lee y contesta (probado
a mano con el mismo token).

## 4. Verificar a tu Dot (1.76.0)

Antes había un «mensaje de prueba» que solo confirmaba que Slack aceptó la publicación. Desde 1.76.0, en **Ajustes →
Agente** hay dos verificaciones de ida y vuelta, que se corren solo cuando tocás el botón (nunca periódicamente):

- **Verificar a <nombre> (ida y vuelta)** publica en la conversación configurada un código aleatorio (`eco-` y ocho
  dígitos hexadecimales) y le pide al Dot que conteste **en el hilo de ese mensaje** solo con el código.
- **Verificar que <nombre> lee adjuntos** sube un archivo `.txt` en un hilo propio con el código adentro: el código no
  está en el texto del mensaje, así que solo lo puede contestar si abrió el archivo.

La respuesta la levanta la lectura normal del canal (sin sondeos nuevos). Cuenta como verificada solo si es una
respuesta **del Dot configurado** (mismo usuario o bot, no editada), **en ese canal y ese hilo**, con **ese código**
como palabra completa y dentro de los **10 minutos**. Insto guarda solo la fecha, el resultado, el tipo de prueba y
la latencia (respuesta − envío): nunca el texto de la conversación.

El panel muestra cuatro capas por separado: **autenticación** (el token), **publicación** (el último envío que Slack
aceptó), **disponibilidad del Dot** (la última verificación) y **canal de vuelta** (la última lectura sin error).
Cada verificación queda como:

- **verificado**: llegó la respuesta correcta a tiempo;
- **sin verificar**: no hay prueba, se cambió de canal mientras esperaba, o pasaron 24 horas sin poder leer el hilo;
- **fallo confirmado**: venció el plazo y el hilo se leyó sin error sin encontrar el código.

El Centro de salud suma `agent.slack.echo` con el mismo estado. Las pruebas de este repo usan un Slack falso
(`FakeSlack`): que pasen **no** verifica a un Dot real; eso solo lo dice este botón con tu Dot.

## 5. Mudar

**Mudar Insto a <nombre>** hace la mudanza, una sola vez y en un paso atómico:

- Las órdenes programadas, las recurrentes y los planes que estaban firmados con la identidad de Instinct (contacto de
  WhatsApp) se firman de nuevo con la del Dot (`nombre`, `workspace/usuario`, `slack`). Las propuestas que esperan tu
  confirmación también. Nada firmado con otra identidad se toca.
- Si el proceso se corta a mitad, al volver a abrir Insto se deshace solo: queda todo como antes.
- Se publica el catálogo vigente (Protocolo Insto v12 desde 1.76.0) y, con bitácora, se anota una línea «mudanza» (solo cantidades).
- Desde ahí, en los textos de Insto el agente se llama como tu Dot en Slack. Se ocultan el contacto de Instinct, la
  variante de WhatsApp para el agente y «Abrir WhatsApp» para el agente. La preferencia del contacto fijado no se
  borra.

Una restauración de copia de seguridad nunca hace la mudanza ni la deshace.

## 6. Qué pegarle al Dot

1. **Las instrucciones generadas.** En **Ajustes → Propuestas del agente** tocá «Enviarlas a <nombre>» (salen por la
   cola, sin URL ni token) o copialas y pegalas vos.
2. Si usás la **bitácora**: la URL del Apps Script y su token. Pegalos vos, en privado: Insto nunca los manda por Slack.
3. Si usás el **buzón firmado**: la clave del buzón (Ajustes → Propuestas del agente → Buzón → «Copiar clave») y esta
   receta para firmar, igual a `InstinctMailboxSignature`:

```python
import hashlib, hmac, json, uuid, datetime

def firmar_orden(clave: str, lineas: list[str]) -> dict:
    """Una orden del buzón firmada con insto-v4 (HMAC-SHA256 en hex, en minúsculas)."""
    orden_id = str(uuid.uuid4())
    at = datetime.datetime.now().astimezone().isoformat(timespec="seconds")  # ej. 2026-11-21T09:30:00-03:00
    canonica = "\n".join(["insto-v4", orden_id, at, *lineas])               # sin \n al final
    firma = hmac.new(clave.encode("utf-8"), canonica.encode("utf-8"), hashlib.sha256).hexdigest()
    return {"id": orden_id, "at": at, "lines": lineas, "sig": firma}

# Para mandarla: POST JSON al Apps Script de la bitácora con
# {"token": TOKEN_BITACORA, "action": "orden", **firmar_orden(CLAVE, ["#insto ver estado"])}
```

Reglas de la firma: `id` es un UUID nuevo por orden; `at` es ISO-8601 con zona y vale 15 minutos (2 en el futuro);
hasta 3 líneas `#insto` por orden (los planes estructurados tienen sus propios límites); un `id` ya visto se rechaza.

4. **Id de operación (Protocolo Insto v12, opcional).** Si el Dot puede reintentar una orden, conviene que le ponga un
   id lógico propio, igual por Slack que por el buzón. En Slack va como una línea más del mensaje; en el buzón, entre
   las líneas **firmadas** (así el id también queda firmado):

```python
op = "op-" + uuid.uuid4().hex            # 8 a 64 letras, números, «-» o «_»; Insto lo guarda en minúsculas
lineas = [f"#insto-op {op}", "#insto poner el volumen al 40 por ciento"]
orden = firmar_orden(CLAVE, lineas)       # mismo op si después se reintenta por Slack
```

   Qué hace Insto con el id (ver «Id de operación» más abajo): la misma operación no se ejecuta dos veces aunque llegue
   por las dos vías; un id ya usado con otras órdenes se rechaza; antes de reintentar, el Dot pregunta «estado de
   operación <id>».

## Límites

- **Un envío, un pedido (1.76.0).** Slack recomienda hasta 4000 caracteres por mensaje y corta pasados los 40 000.
  Hasta 1.73.0 Insto partía los textos largos en varios mensajes de 3900, y el Dot podía tomar cada parte como un
  pedido distinto. Ahora un texto de hasta 3900 caracteres sale directo, como siempre; uno más largo sale **en un solo
  mensaje** (hasta 35 000, con margen para el escapado) o, si el Dot ya verificó que lee adjuntos (o el texto supera
  ese tope), como **un solo archivo** `pedido-<id>.txt` con una instrucción corta de comentario («leelo entero y
  tratalo como un único pedido»). El adjunto es predeterminado solo después de una verificación real de adjuntos.
  Los envíos encolados antes de 1.76.0 en partes terminan en partes. La voz sigue saliendo como transcripción
  definitiva. El comentario de un archivo va como comentario hasta 3900 caracteres; uno más largo (antes se cortaba sin
  avisar) va entero, desde 1.88.0, como un segundo archivo `pedido-<id>.txt` **del mismo mensaje**: una sola publicación
  con los dos archivos y una instrucción corta, así el Dot recibe un solo pedido. Si hubo dudas, encontrar el archivo
  principal alcanza para saber que llegó todo, porque los dos se publican juntos.
- **`conversations.history` en apps que no son internas** del workspace: Slack las limita a pocas lecturas por minuto
  y 15 mensajes por página. Insto lo detecta y lee como mucho una vez por minuto; si Slack devuelve 429, espera lo que
  pide (`Retry-After`). Por eso la app tiene que ser interna (paso 1).
- La cola reintenta sola. Si un envío pudo haber llegado (corte después de mandar, error 5xx, el proceso murió),
  antes de repetirlo busca en la conversación el id que puso en la metadata (`insto_envio`) o, para un archivo, su
  nombre único: nunca lo manda dos veces (ver «Lectura y envío robustos»).
- Un pedido tuyo que se quedó sin red sale solo al volver la conexión, hasta **2 horas** después de pedirlo (30 minutos
  antes de 1.87.0). Pasado ese tiempo no se manda solo: queda en «Pedidos en espera» con el aviso
  «No se pudo mandar a <nombre>», con todo lo necesario para reintentarlo (ver «Pedidos que no salieron»). Un acuse o una respuesta que no sale en **24 horas** se anota en la bitácora como no
  entregado.
- El panel espera unos 8 segundos: «Enviado a <nombre>» solo cuando Slack respondió `ok:true`; si no, «En cola para
  <nombre>: sale apenas Slack responda» y el envío queda en «Ahora», con «Reintentar».
- En el DM, el Dot no responde a mensajes publicados por la API con tu token: Slack los marca como de app. En un canal
  vigilado sí (ver «Usar un canal»). Probalo con la verificación de ida y vuelta (paso 4).

## Lectura y envío robustos (1.70.0)

Hasta 1.69.0 había casos en que una orden del Dot se perdía o un envío salía dos veces. Qué cambió y por qué:

**Lectura (`DotSlackInbox`, núcleo puro `DotInboxRound` en `DotSlackRead.kt`)**

- **Paginación completa.** `conversations.history` devuelve primero lo más nuevo. Antes se leía una sola página y el
  cursor saltaba al mensaje más nuevo: con más de 100 mensajes (o 15 con el tope de Slack) los más viejos no se leían
  nunca. Ahora se siguen las páginas (hasta 5 por lectura, 1 con el tope). Si una lectura no llega al cursor (más
  páginas, un 429, un error), lo leído queda marcado como **hueco pendiente**: la lectura siguiente pide solo lo que hay
  entre el cursor y ese hueco (`latest`), y recién al cerrarlo el cursor avanza. Nunca se saltea un mensaje. Un mensaje
  más viejo que lo que vive una orden (15 min) corta la paginación: debajo todo vencería igual.
- **Un cursor por hilo.** Antes los hilos usaban el cursor del canal: si el hilo se leía tarde (una vez por minuto) y el
  canal ya había avanzado, la respuesta del Dot en el hilo se descartaba como «vista». Ahora cada hilo tiene su cursor
  (las respuestas llegan de la más vieja a la más nueva, así que avanza sin saltos) y se pagina igual.
- **Por conversación.** El estado (`dot-slack-read.json`) lleva el canal: nunca se aplica el cursor de otra
  conversación. Cambiar «Dónde le escribe Insto» lo reinicia como antes.
- **Primero el diario, después el cursor.** Si el diario de ejecución no puede guardar una orden, no se mueve nada y la
  próxima lectura la vuelve a ver (el diario nunca ejecuta dos veces el mismo `slack:<canal>:<ts>`).
- **Tope de Slack.** Con el tope (página corta con más, o un 429) cada lectura hace como mucho un pedido a la historia y
  uno a un hilo; un 429 corta la lectura, guarda lo leído y espera `Retry-After`.
- **Un aviso durante la espera no se pierde (1.95.0, `DotReadGate`).** Entre lecturas pasan 10 segundos (60 con el tope).
  Antes, un aviso que llegaba en ese rato se descartaba y su orden podía vencer. Ahora queda **una** lectura pendiente
  para cuando termine la espera o el `Retry-After`, el que sea más largo; varios avisos juntos comparten esa lectura.
  Tras un 429 se vuelve a pedir cuando Slack lo permite, hasta 15 minutos (lo que vive una orden). Sin avisos no hay
  más lecturas: no es un sondeo. La lectura tardía de un envío respeta las mismas esperas. La pendiente vive en el
  proceso: si Android lo cierra antes, lee el próximo aviso o el próximo inicio.
- **Compatibilidad.** Sin `dot-slack-read.json`, se arranca del `dot-slack-cursor` de 1.67–1.69 (que se sigue
  escribiendo, por si se vuelve a una versión anterior). Los hilos recordados antes arrancan en ese cursor: se lee lo
  mismo que habría leído la versión anterior, ni más ni menos.

**Envío (`DotOutbox`, núcleo puro `DotOutboxSender`)**

- **Destino fijo.** Cada envío guarda al encolarse el workspace, la conversación y el agente (`team_id`, `channel_id`,
  `agent_id`); un acuse o una respuesta, la conversación del hilo que contesta. Si al salir la configuración ya es otra,
  **no se manda a otro lado**: un pedido tuyo pasa a «Pedidos en espera» con «Cambió el agente, el espacio de trabajo o
  el canal…»; un acuse se anota en la bitácora como no entregado. Los envíos guardados antes de 1.70.0 no tienen
  destino y van, como siempre, a la conversación configurada.
- **Marca antes de mandar.** Antes de cada pedido a Slack el envío se guarda como «dudoso»; la marca se va cuando Slack
  contesta. Si el proceso muere entre medio, el intento siguiente busca primero en Slack (metadata `insto_envio` o el
  nombre único del archivo) y no lo repite. Mientras está en vuelo, «Descartar» no lo descarta.
- **Búsquedas completas.** La búsqueda de un envío dudoso pagina (hasta 5 páginas) en la historia, en el hilo (ahora
  con la metadata, que `conversations.replies` no traía: un acuse dudoso en un hilo se repetía siempre) o en los
  archivos. Si no llega al final sin encontrarlo, la respuesta es «no sé», no «no está»: el envío espera y se vuelve a
  buscar; si vence así, el aviso dice «No se pudo confirmar si llegó a <nombre>».
- **«En cola» solo si quedó guardado.** El panel dice «En cola» o «Enviado» recién después de releer el envío del
  archivo. Una cola llena (100 pendientes) rechaza el nuevo con «no se pudo guardar el envío en el teléfono» en lugar de
  descartar en silencio uno viejo, como pasaba.
- **Un archivo no frena un texto (1.88.0).** La cola tiene dos carriles, cada uno con un envío por vez y en orden: los
  archivos que adjuntás (hasta 90 s de subida) y todo lo demás. Un texto sale mientras sube un archivo; en una misma
  ronda salen primero los textos. Un texto largo que viaja como archivo sigue en el carril de los textos. Dentro de un
  mismo hilo se conserva el orden entre los dos carriles.
- **Un solo cálculo del próximo trabajo (1.88.0).** `DotOutboxSchedule` toma el primer momento útil entre todos los
  pendientes (próximo intento, respetando `Retry-After`, o vencimiento) y se programa bajo el mismo candado que la
  lectura: un acuse nuevo ya no espera el reintento de otro envío. Un envío en curso deja un resguardo a los 2 minutos,
  por si el proceso muere con él.
- **Sin token, en pausa (1.88.0).** Sin token o sin configuración no se intenta nada: queda programado solo el próximo
  vencimiento, que se avisa igual. Guardar un token o una configuración rearma la cola y prueba ya lo que Slack había
  rechazado con los datos anteriores. Un token guardado que no se puede leer en ese momento se vuelve a mirar a los 15
  minutos.
- **Rate limits.** Un 429 al mandar frena la cola entera hasta `Retry-After` (antes seguía con los demás y juntaba más
  429). La espera exponencial (30 s a 15 min) no cambió.
- **Cancelación.** Si el panel deja de esperar porque se cerró (no solo por los 8 s), la cola ya no descarta el envío
  ante un rechazo posterior: nadie más lo tiene, así que sigue hasta «Pedidos en espera».

Pruebas: `DotInboxRoundTest` y `DotOutboxSenderTest` (JVM, bloqueantes, con un Slack falso: `FakeSlack.kt`) y
`DotSlackPersistenceFlowTest` (Robolectric: archivos de 1.69, cola llena, destino al encolar). Desde 1.88.0,
`DotOutboxScheduleTest` (JVM: carriles y próximo trabajo) y `DotOutboxLanesFlowTest` (Robolectric, informativa).

## Pedidos que no salieron (1.76.0)

Antes, un pedido vencido con un archivo (captura, documento, audio) se borraba y solo quedaba el texto. Ahora:

- **Se guarda antes de borrar.** Al vencer, la cola copia el envío completo a «Pedidos en espera»: id, destino
  (workspace, canal, agente), texto o comentario, nombre, MIME y una copia del archivo. Relee lo guardado y **recién
  ahí** lo marca vencido y borra su copia. Si no puede guardarlo, el envío sigue en la cola y se reintenta más tarde;
  nunca se pierde en silencio.
- **Estado de la entrega:** *Llegó* (Slack respondió `ok:true`), *Llegó en parte* (envíos viejos en partes), *No se sabe
  si llegó* (corte después de mandar, búsqueda incompleta) o *No llegó*. «Ahora» y «Pedidos en espera» lo dicen así.
- **Reintentar sin duplicar.** «Reintentar» devuelve el mismo envío (mismo id, mismo destino, mismo archivo) a la cola.
  Si su estado era incierto, antes de mandarlo busca en Slack por la metadata `insto_envio` o el nombre único del
  archivo **desde la creación original**: si ya está, no lo repite.
- **«Mandar todos» (1.87.0).** Con dos o más envíos en espera, el panel, Inicio y la notificación ofrecen devolverlos
  todos a la cola, en el orden en que se pidieron y con las mismas garantías que «Reintentar». No toca los pedidos del
  panel. Los que iban a otro destino o no se pudieron guardar en la cola quedan en espera, e Insto dice cuántos. Un doble
  toque no manda nada dos veces.
- **Cuánto duran (1.87.0).** Un envío espera **24 horas** y nunca se descarta para hacer lugar; el tope de 3 y las
  6 horas valen solo para los pedidos del panel. Cerca de una hora antes de que venza el próximo llega una sola
  notificación silenciosa, agrupada. Es un trabajo inexacto del sistema: Android puede demorarlo.
- **Un solo aviso (1.88.0).** Lo que no salió se avisa una vez, con el motivo y con «Hacer ahora», «Descartar» y, si hay
  varios, «Mandar todos». Antes podían aparecer dos notificaciones por lo mismo. Los pedidos en espera se releen cuando
  una red pasa a estar validada, no con cada cambio de señal.
- **Resolver uno no tapa el resto (1.87.0):** la notificación se actualiza con los que quedan.
- **«Abrir en Slack»** aparece solo si Slack devolvió un `ts` válido: abre el mensaje o el hilo en
  `app.slack.com`.
- La bitácora anota «pedido no entregado» con el motivo y un id derivado (nunca el texto ni el archivo).

## Teléfono bloqueado (1.102.0)

Un pedido nuevo del panel espera el desbloqueo antes de entrar en `DotOutbox` (`OutboundGate`, ver
[`ENRUTAMIENTO-SEMANTICO.md`](ENRUTAMIENTO-SEMANTICO.md)). También volver a mandar desde el panel uno que había quedado en
«Pedidos en espera», y «Mandar todos».

Con la pantalla bloqueada siguen funcionando los reintentos de envíos ya aceptados (también «Reintentar» en «Ahora»), los
acuses, la bitácora, el estado y las respuestas a preguntas del Dot.

## Trabajos del sistema (1.87.0)

Android identifica los trabajos de `JobScheduler` por número y por app, no por servicio. La cola y el latido del estado
usaban el mismo (7316), y la lectura tardía y el timbre también (7318): programar uno reemplazaba al otro. Ahora todos
los números están en `JobIds` y una prueba comprueba que no se repitan. La cola usa 7324 y la lectura tardía, 7325. Un
trabajo que haya quedado de la versión anterior se reconoce por su servicio y no se confunde con el latido.

## Lectura de hilos (1.76.0)

Los hilos que Insto sigue (los de sus envíos y las pruebas de eco) se leen con un planificador
(`DotThreadPlanner` en `DotSlackRead.kt`) en lugar de «los 20 más recientes cada minuto»:

- **Equitativo:** primero los que tienen páginas pendientes (un cursor que quedó a mitad), después los nunca leídos y
  después el más atrasado respecto de su intervalo. Ningún hilo se queda sin leer porque otros tengan más actividad.
- **Adaptativo:** un hilo con respuesta reciente se vuelve a mirar a los 30 s, después a los 2, 10 y 30 minutos
  según su antigüedad. Un hilo deja de seguirse a las 24 horas sin actividad o a las 72 desde su creación; como
  mucho 30 hilos seguidos y 10 lecturas de hilo por ronda (antes 20), 1 con el tope de Slack (como mínimo cada 60 s).
- **Sobrevive reinicios:** los hilos, sus cursores y la última lectura se guardan en `dot-slack-read.json`. Tras un
  envío, la lectura sigue al hilo con esperas de 15 s a 4 minutos y deja programado un trabajo del sistema
  (JobScheduler, sin servicios permanentes) para una revisión tardía a los 30 minutos.
- **Respeta a Slack:** `Retry-After` de un 429 se guarda y frena también las lecturas siguientes, aunque el proceso se
  reinicie. Las lecturas van con prioridad de sincronización en la cola de fondo.
- **Métricas locales** (en el diagnóstico, se reinician cada semana): lecturas, pedidos a Slack, lecturas de hilo,
  veces limitadas, duración de la última ronda y latencia de la última respuesta del Dot. Nada sale del teléfono.

## Seguimiento de pedidos (1.80.0)

Insto no es un cliente de chat: muestra qué pasó con cada pedido según lo que puede verificar, y para leer o seguir la
conversación abre Slack. No hay otra cola, otro sondeo ni otra deduplicación: el seguimiento (`DotRequestTracking.kt`)
lo alimentan la cola (`DotOutbox`, al guardar cada envío) y la lectura de hilos (`DotSlackInbox`, al leer).

- **Identidad:** cada pedido se sigue por el **id de operación** de su envío (el mismo de la metadata
  `insto_envio`). Un reintento conserva el id; la cola busca en Slack antes de repetir algo incierto.
- **Estados, solo con evidencia:** *Guardado en cola*, *Enviando* (la cola está hablando con Slack ahora), *Entregado
  a Slack* (Slack respondió `ok:true` con un `ts`), *Pendiente de respuesta* (se lee su hilo y el agente no escribió),
  *Respuesta detectada*, *Error de entrega* y *Entrega incierta*. «Preparado sin enviar» es la tarjeta «¿Se lo mando
  a…?» del panel: antes de guardarse en la cola no se sigue nada. Nunca dice «Trabajando», «Leído» ni «Completado».
- **Respuesta detectada** exige, a la vez: la misma conversación, el mismo hilo del pedido, un mensaje posterior al
  pedido, escrito por el usuario o bot del agente configurado (por id, nunca por nombre) y sin editar. Nunca por
  cercanía en el tiempo. Una respuesta del agente **no es una orden**: las órdenes siguen el circuito de siempre.
- **Demora:** pasado el intervalo elegido en Ajustes › Agente › Slack y tu Dot (5, 10 o 30 minutos; 10 por omisión)
  sin respuesta verificada, la tarjeta dice «Entregado a Slack hace 12 minutos. Todavía no hay una respuesta
  verificada.» y aparece en «Ahora» (respetando sus preferencias en Inicio). No supone nada sobre el agente ni reenvía.
- **Acciones:** *Abrir en Slack* (el mensaje, el hilo o la respuesta), *Actualizar* (una lectura de Slack, la misma
  de siempre), *Reintentar* solo para un error definitivo (el mismo envío y el mismo id, desde «Pedidos en espera»),
  *Revisar en Slack* para una entrega incierta (no se reintenta solo), *Descartar* lo que todavía no salió y *Ocultar*.
- **Dónde:** una tarjeta compacta «<AGENTE> · PEDIDO» en la pestaña del agente y una fila en «Ahora» para lo demorado
  o lo respondido en la última hora. No hay pestaña nueva.
- **Persistencia y privacidad:** `dot-tracking.json` (sin copia de seguridad, en `noBackupFilesDir`) guarda el id, un
  título corto del pedido, el estado de la cola, `ts`, hilo, workspace, canal y el `ts` de la respuesta. Nunca el
  texto de Slack, tokens ni credenciales; nada va a la bitácora exportable. Se conservan 7 días y como mucho 30
  pedidos; un envío todavía en cola no se descarta. Sobrevive al cierre de la pill y a un reinicio del proceso.

Pruebas: `DotRequestTrackingTest` (JVM): estados, demora, acciones, correlación por hilo y por id del agente (otro
hilo, otro autor, mensaje editado, otra conversación), retención y el archivo.

## Id de operación (Protocolo Insto v12, 1.76.0)

Una orden puede llegar por Slack o por el buzón firmado. Si el Dot la reintentaba por la otra vía, Insto la veía
como nueva. Desde v12, una línea opcional `#insto-op <id>` le da una identidad lógica:

- El diario de ejecución guarda (en la misma transacción que reclama el mensaje) el id, un resumen de las órdenes, la
  identidad autenticada del agente (`dot:<workspace>/<usuario>`), la vía y el mensaje. Migración versionada del diario
  8 → 9 (tabla `operations`); una base anterior se actualiza sola al abrir.
- **Mismo id, mismas órdenes y misma identidad**, por cualquier vía: es un duplicado y no se ejecuta otra vez.
- **Mismo id con otras órdenes u otra identidad:** se rechaza sin ejecutar nada. Una línea `#insto-op` mal formada
  rechaza el mensaje. El motivo va solo a la bitácora: Insto no contesta en el canal (despertaría al Dot).
- **«estado de operación <id>»** es una consulta de solo lectura: por qué vía llegó, cuándo y el estado de cada
  ejecución. Si alguna quedó **incierta**, dice que no se repite: ante un resultado incierto, ninguna acción con
  efectos externos se vuelve a hacer por un reintento.
- El id **no reemplaza nada**: un mensaje de Slack sigue aceptándose solo del Dot configurado y una orden del buzón
  solo con su firma; la validación, los límites de autonomía, las confirmaciones y el freno de emergencia son los
  mismos. Sin la línea, todo funciona como en v11.

## Salud y diagnóstico

El Centro de salud suma `agent.slack.token`, `agent.slack.dm`, `agent.slack.send`, `agent.slack.inbox`,
`agent.slack.echo` (1.76.0: la última verificación de ida y vuelta), `agent.outbox` y `agent.migration`. `screen.capture`
dependió de Slack hasta 1.75.0; desde entonces depende de la app de ChatGPT ([SCREENSHOT.md](SCREENSHOT.md)). Desaparece
`whatsapp.contact`. Ver [CENTRO-DE-SALUD.md](CENTRO-DE-SALUD.md).

## Copia de seguridad

El token de Slack va **solo en la copia completa**, como el token de la bitácora y la clave del buzón. Los ids y el
nombre del Dot van como configuración normal. Al restaurar, `WHATSAPP` se lee como `SLACK` y `WHATSAPP_Y_BUZON` como
`SLACK_Y_BUZON`; la clave `whatsappCap` del JSON se mantiene («el tope de Slack sin firma»).
