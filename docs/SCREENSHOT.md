# Una captura con tu pedido, directo a ChatGPT

Desde 1.75.0, la captura y tu consulta van a la **app oficial de ChatGPT para Android** (`com.openai.chatgpt`), no
al agente por Slack: Doto no puede leer imágenes adjuntas en Slack y ChatGPT sí. No hay otro proveedor, ni OCR, ni
servidor intermedio: es un intent nativo de Android. Los pedidos sin captura siguen exactamente igual (ejecución
local, Decisiones y el agente por Slack), y los demás adjuntos también siguen yendo al agente.

## Cómo se usa

1. Abrí la pill y tocá el icono de captura.
2. Escribí o dictá qué querés saber de la imagen. El dictado usa Gemini Transcribe Live como cualquier pedido
   (antes quedaba apagado con una captura); el texto definitivo queda en la caja para que lo revises y edites. Nunca
   se ejecuta como orden del teléfono.
3. Tocá **Enviar a ChatGPT**. La pill muestra «Preparando consulta…» y «Abriendo ChatGPT…», y se cierra cuando
   ChatGPT se abrió. Eso no quiere decir que el mensaje se haya enviado.

Insto abre ChatGPT con un `ACTION_SEND` explícito al paquete: `image/jpeg`, la imagen original en `EXTRA_STREAM`
(una URI del `FileProvider` de Insto, también en `ClipData`, con `FLAG_GRANT_READ_URI_PERMISSION`) y la consulta en
`EXTRA_TEXT`.

## El texto y el envío automático

No se sabe si toda versión de ChatGPT toma `EXTRA_TEXT` junto con una imagen. Por eso, con la Accesibilidad de
Insto activa, Insto mira la pantalla de ChatGPT hasta 12 s después de abrirla:

- Si la caja de ChatGPT tiene tu consulta, no la toca.
- Si está vacía, espera un momento (por si el texto llega tarde) y la escribe **una sola vez** con la acción de
  Accesibilidad del propio campo.
- Si tiene **otro** texto (un borrador, por ejemplo), no lo pisa ni envía nada: copia tu consulta al portapapeles y
  te avisa.
- Con **Enviar automáticamente en ChatGPT** activo (Ajustes → Activación → Captura de pantalla; activo de fábrica),
  toca Enviar solo si comprobó todo: ChatGPT es la app en primer plano, hay una sola caja y tiene exactamente tu
  consulta, se ve la imagen adjunta, y hay un único botón Enviar habilitado. Usa la acción de clic del botón, nunca
  coordenadas. Termina el intento **antes** de tocar: nunca toca dos veces. Si después no puede confirmar que la
  caja se vació, avisa que no pudo confirmarlo y no repite.
- Si algo no se puede comprobar (la imagen todavía se sube, otro diseño de pantalla), deja el mensaje preparado:
  «Consulta preparada en ChatGPT. Revisala y tocá Enviar.»
- Si tocás ChatGPT mientras Insto espera, Insto se retira sin aviso. Si ya había visto tu consulta en la caja,
  Actividad la deja «Preparado, sin enviar»; si todavía no la había visto, queda «ChatGPT abierto» (sin verificar).

Sin la Accesibilidad conectada, la consulta va al portapapeles (marcada como sensible) y un aviso lo dice, porque
ChatGPT podría no haber tomado el texto.

## Errores

Si ChatGPT no está instalado o no acepta imágenes, o Android no lo deja abrir, la pill queda con la consulta y la
captura para reintentar («No se pudo abrir ChatGPT…»). Nunca se manda en silencio a Slack.

## Privacidad

Con Android 11 o posterior y la Accesibilidad de Insto activa, Insto pide una captura de la pantalla antes de mostrar
la pill. Espera hasta 350 ms desde la invocación, incluida la comprobación de privacidad. Cada invocación admite una
captura del display principal. Android aplica sus protecciones de captura. Insto descarta pantallas con campos
sensibles visibles que Android informa a Accesibilidad y las que muestran una app excluida, y conserva el icono
deshabilitado si la captura no está disponible. Si al enviar la pantalla está bloqueada o empezó otra invocación,
la captura se descarta y no se abre ChatGPT. Si ChatGPT no está instalado, el Centro de salud lo marca en «Captura
de pantalla para ChatGPT».

En **Configuración → Activación → Captura de pantalla** podés apagar la captura automática, el envío automático en
ChatGPT y elegir las apps excluidas. Si la captura queda sin usar, se libera al ejecutar un comando normal, cerrar la
pill, iniciar otra invocación, apagar la pantalla o llegar a los dos minutos. Tocar de nuevo el icono seleccionado
también descarta la captura y su pedido.

El JPEG se escribe únicamente al enviar, en la caché privada de Insto (`instinct_screenshots/captura-chatgpt-*.jpg`).
No se borra al cerrarse la pill, porque ChatGPT puede leerlo después: el permiso de lectura se da al paquete de
ChatGPT y se revoca, con el archivo, a los 15 minutos (también tras reiniciar Insto, al arrancar). Si el envío falla
o se cancela, se borra enseguida. Insto no registra la imagen, la consulta ni lo que lee de la pantalla de ChatGPT.
