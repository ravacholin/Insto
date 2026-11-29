# Insto 1.34.0 · Instinct con ojos

Protocolo Insto v9, código de versión 46.

- **Mandale a Instinct lo que estás mirando, por la bitácora.** Decí «mandale esto a Instinct» o «pasale la captura a Instinct», o tocá **Mandar a Instinct** en la tarjeta «Mirando» o en la de respuesta. Con la bitácora configurada, el texto de la pantalla y, si querés, la imagen van a la planilla y a una carpeta de Drive, no al chat de WhatsApp. Instinct te contesta como siempre: con un aviso («avisarme») o una pregunta.
- **Vista previa antes de enviar** (activada por defecto): «Destino: Instinct (bitácora)», el texto exacto, la miniatura y la casilla **Incluir imagen**, con Enviar y Cancelar. Si marcaste una zona, sale solo esa zona. Se puede apagar en Configuración → Activación → Insto mira → Mandar a Instinct.
- **Lo de la pantalla es un dato, no una orden.** Tus palabras van separadas del contenido, con un aviso fijo para Instinct. Ninguna línea que empiece con «#insto» sale tal cual: se marca con «›» (también por WhatsApp), y se quitan los caracteres invisibles que podrían esconderla.
- **La imagen respeta las reglas de la fase 3** (nada con contraseñas visibles ni de las apps que Insto no mira) y se achica por pasos hasta 1 MB; si no entra, va solo el texto y te lo dice.
- **Un solo intento y nada en el disco del teléfono.** Si falla (sin red, token rechazado, demasiado grande, tiempo agotado, sin configuración), el pedido queda en el panel para reintentar con el mismo id.
- **Avisarle a Instinct por WhatsApp que dejé una pantalla** (activado por defecto): un mensaje corto con el id y tu pedido, sin nada de la pantalla. Apagalo si Instinct revisa la planilla solo.
- **Sin bitácora** sigue el camino de antes, por WhatsApp y solo con texto, con un aviso de cómo configurarla.
- **Para actualizar:** pegá el `instinct-bitacora.gs` nuevo (conservá tu token), implementá una versión nueva y autorizá Drive la primera vez. Copiá otra vez las instrucciones para Instinct (v9). El script es compatible con las versiones anteriores de Insto.

[Cómo funciona](../SCREEN-CONTEXT.md#mandar-a-instinct-fase-5-instinct-con-ojos) · [Pantallas para Instinct](../INSTINCT-PROPUESTAS.md#pantallas-para-instinct-1340)
