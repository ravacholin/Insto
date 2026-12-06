# Insto 1.38.1 · Cinco correcciones

Versión Android 53. La bitácora y el buzón pueden seguir usando su versión actual de Apps Script.

## Audio de la pantalla principal: solo se envía solo al chat y el archivo correctos

- Antes, el audio grabado desde la pantalla principal armaba el envío automático **sin destinatario ni archivo esperado**: durante la ventana de armado, Insto podía tocar Enviar en cualquier chat de WhatsApp.
- Ahora se verifica igual que el panel flotante: el nombre y el número del contacto, y esta grabación exacta. La grabación se guarda como `instinct_main_*.m4a`, el formato que la vista previa de WhatsApp permite reconocer (la limpieza de una hora de la pantalla principal y la de 24 h de la captura flotante no se pisan).
- **Sin la Accesibilidad conectada** (o si el teléfono tuvo que grabar en AMR), el audio se abre en WhatsApp sin armar nada, como antes, y el aviso dice que hay que tocar Enviar.
- Se eliminó el armado «legacy»: el servicio nunca toca Enviar sin un número armado, y la comprobación del contenido no aprueba nada cuando no hay texto ni archivo esperados. `AutoSendCoordinator.arm` rechaza ese armado.

## Modo temporal tras reiniciar

- Un reinicio durante un modo temporal («No molestar por una hora») ya no le quita la propiedad: al vencer, si el valor sigue siendo el que aplicó Insto, se restaura; si alguien lo cambió, se conserva ese cambio, como siempre.
- El registro dice lo que pasó: «estado anterior restaurado» o «se conservó el cambio manual», decidido en el mismo momento en que se termina el modo.

## Corrección por voz del modo temporal

- «No molestar por media hora» → «no, mejor una hora» cambia **el mismo modo**: su hora de fin (y el porcentaje, si es volumen multimedia), con la alarma reprogramada y el aviso visible mostrando la nueva hora. Pasa por la misma confirmación.
- El modo anterior no se termina antes de confirmar ni se crea otro: si se cancela o algo falla, sigue como estaba. Si el modo ya terminó, es otro o se cambió a mano, se avisa y no se toca nada.

## WhatsApp a contactos de la agenda con el código de país

- Al elegir un contacto para WhatsApp (pedidos por voz y el contacto de Instinct o de manejo elegido de la agenda), el número se pasa a formato internacional: primero el E.164 que calcula Android y, si falta, el país de la SIM o la red.
- Argentina: se agrega el 9 de WhatsApp solo cuando el número es un celular (el «15» local o un 9 ya puesto); los fijos y los números de otros países quedan como vienen. Si no se puede saber con seguridad, se usa el número tal cual y la confirmación lo muestra.
- Los contactos ya guardados no se reescriben, y las llamadas siguen marcando el número local.

## Brillo en porcentaje de la barra

- «Brillo al 50 %» deja la barra a la mitad: el porcentaje se convierte con la curva perceptual que usa la barra de Android 9 en adelante, en lugar de escribirlo lineal (que dejaba la barra cerca del 80 %). 0 % y 100 % siguen siendo el mínimo y el máximo. La corrección por voz y las frases aprendidas siguen guardando el porcentaje.
