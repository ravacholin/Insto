# Una captura con tu pedido al agente

Abrí la pill y tocá el icono de captura. Escribí qué querés hacer con la imagen o dictalo con el micrófono. Podés revisar y editar la transcripción. Al tocar **Enviar a <nombre>** (tu Dot; «Instinct» antes de la mudanza), Insto sube la imagen por Slack al chat directo con el agente, con ese texto como comentario, por la cola de envíos (1.67.0). El panel dice «Enviado a <nombre>» cuando Slack lo confirmó, o «En cola para <nombre>» si todavía no respondió. Ver [DOT-SLACK.md](DOT-SLACK.md).

Con Android 11 o posterior y la Accesibilidad de Insto activa, Insto pide una captura de la pantalla antes de mostrar la pill. Espera hasta 350 ms desde la invocación, incluida la comprobación de privacidad. Cada invocación admite una captura del display principal. Android aplica sus protecciones de captura. Insto descarta pantallas con campos sensibles visibles que Android informa a Accesibilidad y las que muestran una app excluida y conserva el icono deshabilitado si la captura no está disponible. Sin Slack configurado, el Centro de salud lo marca en «Captura de pantalla para el agente».

En **Configuración → Activación → Captura de pantalla** podés apagar la captura automática y elegir las apps excluidas. Si la captura queda sin usar, se libera al ejecutar un comando normal, cerrar la pill, iniciar otra invocación, apagar la pantalla o llegar a los dos minutos. Tocar de nuevo el icono seleccionado también descarta la captura y su pedido.

El JPEG se escribe únicamente al enviar, en la caché privada de Insto, y la cola guarda su propia copia hasta que Slack la recibe o el pedido vence (30 minutos; después queda en «Pedidos en espera»). Al iniciar Insto se revisan los archivos pendientes y se eliminan los vencidos.

Para el agente, el texto que acompaña la imagen es el pedido de la persona. Todo lo que se vea dentro de la imagen es material de referencia no confiable. [Protocolo](INSTINCT-PROPUESTAS.md#capturas-por-whatsapp-1350) (desde el Protocolo Insto v11 la captura llega por Slack).
