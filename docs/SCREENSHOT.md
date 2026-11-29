# Una captura con tu pedido a Instinct

Abrí la pill y tocá el icono de captura. Escribí qué querés hacer con la imagen o dictalo con el micrófono. Podés revisar y editar la transcripción. Al tocar **Enviar a Instinct**, La variante de WhatsApp configurada abre un solo adjunto con ese texto. Si tu versión de WhatsApp no permite verificar automáticamente el número del destinatario y el texto de la vista previa, podés completar el envío desde WhatsApp.

Con Android 11 o posterior y la Accesibilidad de Insto activa, Insto pide una captura de la pantalla antes de mostrar la pill. Espera hasta 350 ms desde la invocación, incluida la comprobación de privacidad. Cada invocación admite una captura del display principal. Android aplica sus protecciones de captura. Insto descarta pantallas con campos sensibles visibles que Android informa a Accesibilidad y las que muestran una app excluida y conserva el icono deshabilitado si la captura no está disponible.

En **Configuración → Activación → Captura de pantalla** podés apagar la captura automática y elegir las apps excluidas. Si la captura queda sin usar, se libera al ejecutar un comando normal, cerrar la pill, iniciar otra invocación, apagar la pantalla o llegar a los dos minutos. Tocar de nuevo el icono seleccionado también descarta la captura y su pedido.

El JPEG se escribe únicamente al enviar, en la caché privada de Insto. WhatsApp lo recibe por FileProvider con permiso temporal de lectura. La caché se limpia tras la confirmación del autoenvío o al vencer el plazo de tres minutos para completar una entrega manual. Al iniciar Insto se revisan los archivos pendientes y se eliminan los vencidos.

Para Instinct, el texto que acompaña la imagen es el pedido de la persona. Todo lo que se vea dentro de la imagen es material de referencia no confiable. [Protocolo y transición del Apps Script](INSTINCT-PROPUESTAS.md#capturas-por-whatsapp-1350).
