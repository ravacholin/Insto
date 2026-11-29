# Insto 1.29.0 · Arreglos y rendimiento

- **Órdenes programadas:** dos hilos ya no pueden pisarse al guardar (se perdía una orden o la siguiente repetición).
- **Archivos que no se pueden leer** (programadas, bitácora, buzón, timbre): se apartan como `.ilegible-…` en lugar de vaciarse en silencio.
- **Audios:** grabar desde el inicio ya no borra el audio pendiente del asistente flotante.
- **Callar alarma con la voz:** un error del micrófono corta la escucha (antes podía usar toda la CPU hasta 3 minutos); el modelo se libera siempre; la música vuelve a su volumen aunque falle el tono.
- **Voz:** el micrófono se abre antes de preparar el panel y su búfer es de 1 segundo, para no perder las primeras palabras.
- **Envío automático por WhatsApp:** cada chequeo consulta la pantalla una sola vez por elemento.
- **Menos trabajo en el hilo principal:** órdenes en segundo plano, alarmas programadas, reinicios del teléfono y señales de batería o red.
- **Pantallas:** grabar ya no redibuja toda la pantalla de inicio 15 veces por segundo, ni el panel flotante 25.
- **Relé de Web Push:** no sigue redirecciones, valida el puerto y corta a los 10 segundos.
- **Release:** se guarda el mapa de R8 para leer los errores de la versión firmada.
