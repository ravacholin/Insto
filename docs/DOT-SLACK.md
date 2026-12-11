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

**Ajustes → Agente → Slack y tu Dot**:

1. Pegá el token y tocá **Guardar**. Se guarda cifrado con el Android Keystore y solo se muestra como `••••abcd`.
2. Tocá **Probar conexión**. Insto llama a `auth.test` y lista los usuarios y bots del workspace.
3. Elegí tu Dot de la lista. Insto abre el DM con él, guarda los ids (workspace, tu usuario, el del Dot, su bot si
   tiene y el DM) y su nombre de Slack. Desde ese momento la lectura del DM arranca **ahora**: nada anterior se toma
   como orden.

Si algo falla, el error aparece en castellano (token rechazado, falta un permiso, sin red, Slack pidió esperar…).

## Usar un canal (recomendado)

Desde 1.67.1, en **Ajustes → Agente → Slack y tu Dot → Dónde le escribe Insto** elegís **Chat directo** (como en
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
6. **Probá** con «Mandar un mensaje de prueba al canal #…»: el Dot tendría que contestar en el hilo. Si el botón dice
   «al chat directo», el canal no se guardó: arriba dice por qué (1.67.2).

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

## 4. Mensaje de prueba

**Mandar un mensaje de prueba** publica en el DM: «Prueba de Insto: si me leés, respondé con una palabra». Que el
mensaje aparezca en Slack confirma el envío; si el Dot contesta, sabés que lee lo que llega por la API.

## 5. Mudar

**Mudar Insto a <nombre>** hace la mudanza, una sola vez y en un paso atómico:

- Las órdenes programadas, las recurrentes y los planes que estaban firmados con la identidad de Instinct (contacto de
  WhatsApp) se firman de nuevo con la del Dot (`nombre`, `workspace/usuario`, `slack`). Las propuestas que esperan tu
  confirmación también. Nada firmado con otra identidad se toca.
- Si el proceso se corta a mitad, al volver a abrir Insto se deshace solo: queda todo como antes.
- Se publica el catálogo nuevo (Protocolo Insto v11) y, con bitácora, se anota una línea «mudanza» (solo cantidades).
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

## Límites

- **4000 caracteres por mensaje de Slack.** Insto corta los textos largos en partes de hasta 3900, entre renglones, y
  las manda en orden. Un comentario de archivo va hasta 3900.
- **`conversations.history` en apps que no son internas** del workspace: Slack las limita a pocas lecturas por minuto
  y 15 mensajes por página. Insto lo detecta y lee como mucho una vez por minuto; si Slack devuelve 429, espera lo que
  pide (`Retry-After`). Por eso la app tiene que ser interna (paso 1).
- La cola reintenta sola. Si un envío pudo haber llegado (corte después de mandar, error 5xx), antes de repetirlo
  busca en el DM el id que puso en la metadata (`insto_envio`) o, para un archivo, su nombre único: nunca lo manda dos
  veces.
- Un pedido tuyo que no sale en **30 minutos** no se manda más tarde solo: queda en «Pedidos en espera» con el aviso
  «No se pudo mandar a <nombre>». Un acuse o una respuesta que no sale en **24 horas** se anota en la bitácora como no
  entregado.
- El panel espera unos 8 segundos: «Enviado a <nombre>» solo cuando Slack respondió `ok:true`; si no, «En cola para
  <nombre>: sale apenas Slack responda» y el envío queda en «Ahora», con «Reintentar».
- En el DM, el Dot no responde a mensajes publicados por la API con tu token: Slack los marca como de app. En un canal
  vigilado sí (ver «Usar un canal»). Probalo con el mensaje de prueba.

## Respuestas en Insto

Desde 1.68.0, lo que el Dot te contesta en Slack también se ve en Insto: en la tarjeta del panel, en la pestaña del
agente de Inicio y en «Ahora». Slack te sigue avisando como siempre; Insto no lee notificaciones ni las silencia, y no
mantiene una conexión abierta con Slack (ni Socket Mode ni Events API): lee solo mientras espera una respuesta o en las
lecturas que ya hacía (notificación de Slack, timbre, abrir Insto, las ventanas después de cada envío). Estas lecturas
son las mismas de las órdenes: una sola lectura sirve para las dos cosas. **Las respuestas solo se muestran:** una
línea `#insto` dentro de una respuesta se ejecuta únicamente por el buzón, como en 1.67.0, y una edición nunca ejecuta
nada.

**Qué cuenta como respuesta.** Un mensaje del Dot (mismo filtro de autor que las órdenes, sin subtipos de sistema)
después de un pedido de texto tuyo desde el panel abierto. Los acuses, las instrucciones y lo que compartís desde otra
app no abren una espera. Se asigna así:

1. En el hilo de un pedido: a ese pedido.
2. Fuera del hilo: a tu último pedido anterior, si pasaron menos de 30 minutos y no le escribiste otra cosa en el
   medio.
3. Si no: queda suelto. No aparece en el panel; en Inicio se ve como «<nombre> te escribió».

Varias respuestas a un pedido se juntan en orden. Si el Dot edita un mensaje, Insto muestra el texto nuevo («editado»);
si lo borra, desaparece. Casos ambiguos: con dos pedidos seguidos fuera de hilo, una respuesta fuera del hilo va al
último. Las respuestas viejas (más de 24 horas desde el pedido) no se buscan.

**Qué se muestra.** El mismo desescape que las órdenes (`&amp;`, `&lt;`, `&gt;`, enlaces `<url|texto>`, menciones con
el nombre visible), sin las líneas `#insto`. Si había órdenes, al final «También: <resumen>», con el mismo resumen que
Insto usa en Inicio. Si después de sacar las órdenes no queda texto, no se muestra nada. Formato: negrita, cursiva,
tachado, código en línea y en bloque, listas y enlaces (se abren en el navegador). Los archivos e imágenes son una fila
«Adjunto: <nombre>» con «Abrir en Slack» (enlace `slack://…` o `chat.getPermalink`): Insto no descarga nada. La
tarjeta muestra hasta unas 12 líneas sin cortar palabras; «Ver todo» abre la conversación en Inicio.

**Espera en vivo.** Con el panel o Inicio abiertos después de un pedido, Insto lee cada 3 segundos los primeros 20 y
después cada 5, hasta 75 segundos; cada respuesta nueva estira la espera 20 segundos, con un tope de 3 minutos. La
tarjeta dice «Esperando a <nombre>…» y, si no llega nada, «<nombre> todavía no contestó. Te queda en Inicio». Cerrar el
panel, hacer otro pedido o bloquear el teléfono corta la espera (la respuesta se junta después). Si Slack limita la
lectura de la app (una por minuto), no hay espera en vivo: «Te aviso acá cuando conteste». Si el Dot contesta en el
hilo mientras escribís otro pedido, aparece el chip «<nombre> respondió». Los tiempos están juntos en
`DotReplyTimings` y salen de los números de `agent.replies`.

**Seguir la conversación.** Con una respuesta en pantalla, lo que escribís o decís (seguimiento por voz incluido) va al
mismo hilo, con la misma espera. «Nuevo tema» manda lo siguiente fuera del hilo. En Inicio, la conversación completa
tiene su campo para contestar en el hilo.

**Voz.** Respeta «Leer respuestas en voz alta»: hasta 3 oraciones o unos 350 caracteres, y «El resto está en pantalla»
si hay más. No lee enlaces, bloques de código ni la línea «También…». Las respuestas que llegan después esperan su
turno.

**Tarde.** Una respuesta que llega cuando Insto ya no espera queda en la pestaña del agente de Inicio y en «Ahora»
(«<nombre> respondió · hace X min», 2 horas). Por defecto Insto no avisa (ya avisa Slack). «Avisarme con Insto cuando
conteste tarde» (Ajustes → Agente → Slack y tu Dot, apagado) suma una notificación propia por respuesta; para no
recibir dos avisos, silenciá el chat del Dot en Slack.

**Privacidad.** Con el teléfono bloqueado, la tarjeta y las notificaciones dicen solo «<nombre> respondió», salvo que
actives «Mostrar el contenido del agente con el teléfono bloqueado» (el switch que antes se llamaba «Mostrar preguntas
en la pantalla bloqueada»). Las conversaciones se guardan solo en el almacenamiento sin copia del teléfono
(`dot-conversations.json`, escritura atómica, las últimas 20 o 7 días); nunca en la bitácora, los registros, el
Centro de salud, el Laboratorio ni la copia de seguridad, y el texto del Dot nunca entra en el historial de
aprendizaje, las frases aprendidas ni las sugerencias de hábitos. «Borrar conversaciones guardadas» las borra del
teléfono (en Slack quedan).

**Lo que no se ve.** Lo que el Dot dice en la app de ChatGPT o en llamadas; no hay indicador de «escribiendo».

## Salud y diagnóstico

El Centro de salud suma `agent.slack.token`, `agent.slack.dm`, `agent.slack.send`, `agent.slack.inbox`,
`agent.outbox`, `agent.migration` y (1.68.0) `agent.replies`: la última respuesta, el tiempo de respuesta del Dot
(p50/p95 de las últimas 50, en segundos), el porcentaje en el hilo y si hay espera en vivo. Solo números. `screen.capture` ahora depende de que Slack esté configurado y desaparece
`whatsapp.contact`. Ver [CENTRO-DE-SALUD.md](CENTRO-DE-SALUD.md).

## Copia de seguridad

El token de Slack va **solo en la copia completa**, como el token de la bitácora y la clave del buzón. Los ids y el
nombre del Dot van como configuración normal. Al restaurar, `WHATSAPP` se lee como `SLACK` y `WHATSAPP_Y_BUZON` como
`SLACK_Y_BUZON`; la clave `whatsappCap` del JSON se mantiene («el tope de Slack sin firma»).
