# Insto 1.31.0 · Preguntarle a la pantalla

- **La respuesta aparece en el panel:** «resumime esto», «traducilo», «qué dice» o «¿de qué trata?» sobre la pantalla se responden en el propio panel flotante, que ya no se cierra. Sin WhatsApp, sin Instinct y sin vista previa en cada pedido. La tarjeta tiene scroll y botones **Copiar** y **Cerrar**; mientras responde, el panel dice «Consultando a Groq con el texto de <app>…».
- **Seguimiento:** después de una respuesta podés preguntar «¿y cuánto sale?» sobre la misma pantalla. Insto recuerda hasta tres turnos, solo en memoria, y los olvida al cerrar el panel o quitar la pantalla.
- **Traducciones:** al idioma que pidas («traducilo al inglés»); si no decís cuál, al castellano rioplatense.
- **Instinct, solo si lo nombrás:** «mandale esto a Instinct» o «preguntale a Instinct qué dice esto» conservan el envío anterior, con la vista previa de lo que sale del teléfono.
- **Sin pantalla:** si pedís «resumime esto» desde la pastilla o con «Usar texto de la pantalla» apagado, Insto dice «No veo la pantalla. Abrime con el gesto del asistente» y ya no lo manda a Instinct.
- **Privacidad:** el texto de la pantalla sale hacia Groq, con tu clave de Groq, después de aceptar un aviso la primera vez. En Configuración → Activación → Insto mira podés revocar ese consentimiento y activar «Preguntar antes de enviar la pantalla». Ni el texto ni la respuesta van a registros, copias de seguridad ni métricas.
- **Voz:** si el pedido fue por voz, Insto lee la respuesta en voz alta (con una voz en castellano instalada) y ofrece **Frenar**. Se apaga con «Leer respuestas en voz alta».
- **Errores claros:** sin clave de Groq, el pedido espera y se reintenta al guardarla. Con la clave rechazada, sin cuota, sin red o si Groq tarda, el panel lo dice y ofrece **Reintentar** sin perder el pedido. Cerrar o pausar el panel cancela la consulta, y una respuesta tardía no se muestra.
- Los chips y las acciones locales (llamar, agendar, copiar, abrir un enlace) no cambian. No hay permisos nuevos, capturas de imagen ni cambios en Accesibilidad.

[Cambios de esta versión](https://github.com/ravacholin/Insto/pull/107)
