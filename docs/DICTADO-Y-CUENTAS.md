# Dictado y cuentas

## Dictado (lápiz)

El lápiz está en la fila de herramientas del panel, junto a adjuntar y a la captura de pantalla, en la pill y en Insto
Main. **Desde 1.86.0 el desgrabador vive solo en Insto Main** (ver [«Desde la pill»](#desde-la-pill-186)): en la pill
el lápiz es un acceso directo.

- **Tocar el lápiz** (en Insto Main) empieza a dictar. La tarjeta «Dictado» muestra lo transcripto hasta el momento, en el orden en
  que se dijo, y si te está escuchando.
- **Tocarlo de nuevo** (o «Terminar») termina: la frase en curso no se pierde, se esperan las transcripciones
  pendientes y queda el texto completo, seleccionable, con **Copiar** (al portapapeles) y **Cerrar**.
- «Descartar», confirmado, borra el texto y los audios. «Cerrar» sobre el texto terminado vuelve a Inicio sin preguntar:
  queda en [«Últimos dictados»](#nada-se-pierde-11130). Si Insto Main sale de la pantalla (otra app, Ajustes, pantalla
  apagada), el dictado termina y al volver dice por qué. Cerrar el asistente o abrir Modo banco detiene el dictado y
  guarda lo dicho: nunca queda un micrófono abierto.
- **Editar** o escribir una instrucción para **IA**: el compositor de abajo se hace a un lado, así el teclado queda
  debajo de la tarjeta; «Guardar» o «Aplicar» están en el encabezado y el texto se desplaza dentro de lo que queda.
  Sin alturas fijas: solo el inset del teclado (`imePadding` de la página).
- Mientras dictás, el micrófono del panel y adjuntar quedan en espera: el lápiz tiene el micrófono.

Cómo funciona (`speech/DictationController.kt`): usa el mismo dispositivo, reglas y codificador del panel (AudioRecord,
WebRTC VAD, AAC; `audio/DictationMicrophone.kt`) y la misma cadena de transcripción elegida en **Voz e IA → Transcripción** (Gemini Transcribe 1 →
Groq → Vosk, según el ajuste). Cada pausa cierra una frase (`VoiceSessionPolicy`), que se transcribe en segundo plano
mientras el micrófono, abierto durante todo el dictado, sigue con la siguiente
([`VOICE-CAPTURE.md`](VOICE-CAPTURE.md#el-micrófono-del-dictado-11130)). Nada se interpreta, ejecuta ni envía al agente.

## Nada se pierde (1.113.0)

`speech/DictationStore.kt` guarda cada dictado en `noBackupFilesDir`: `dictations.json` con la fecha, el texto, las frases en
orden, el destinatario si es una respuesta y el estado; `dictation_audio/` con los audios que todavía no tienen texto.
`DictationRecord` tiene los cambios, puros; el almacén los escribe en una sola cola, así una escritura vieja nunca pisa a una
nueva.

- **El audio** de una frase pasa al almacén antes de transcribirse. Se borra solo cuando su texto, o un resultado vacío
  legítimo, ya está escrito. Una falla, una cancelación o la muerte del proceso lo conservan.
- **«Reintentar»** aparece en la tarjeta con cuántas partes faltan. Usa la cadena de siempre (`files::transcribe`), solo con un
  toque y una vez por vez. El texto va a su lugar; si ya lo editaste o lo trabajó la «IA», va al final y se avisa.
- **Un resultado tardío** completa el registro de su dictado, nunca el que está en pantalla si es otro.
- **El lápiz o «respondele a X»** sobre un texto terminado lo dejan guardado y empiezan otro. Si el anterior no se pudo
  escribir, no se empieza.
- **La pantalla** queda encendida (`FLAG_KEEP_SCREEN_ON`, `ui/DictationAwake.kt`) con Insto Main visible y el dictado
  escuchando o finalizando, y se suelta a los 2 minutos sin voz.
- **«Últimos dictados»** está en la pestaña Notas, solo si hay alguno (`ui/RecentDictations.kt`). Después de una muerte del
  proceso avisa una vez que hay un dictado recuperado y ofrece abrirlo. No abre el micrófono ni envía nada.
- **Límites:** 20 dictados y 30 días; audios sin texto, 7 días y 50 MB. El dictado en curso o en pantalla nunca se descarta. Si
  se va un audio, el dictado dice que esa parte se perdió.
- Nada de esto viaja en una copia ni va a la bitácora, las métricas o el Centro de salud.

**Textos largos.** Una nota admite 20.000 caracteres (`NotesBook.MAX_NOTE_CHARS`) con sus párrafos y su puntuación, y todas
juntas 4 MB, para que la copia completa siga entrando en 8 MB. Un mensaje de WhatsApp admite 20.000; los demás campos de un pedido
siguen en 2.000. Una respuesta de más de 2.000 va por el envío común, que comprueba el cuadro entero antes de tocar «Enviar».
Lo que no entra no se recorta: se dice y el dictado queda como estaba.

Pruebas: `DictationStoreTest`, `DictationControllerTest`, `DictationMicrophoneTest`, `DictationAwakeTest`,
`RecentDictationsTest`, `LongNotesTest` y `LongMessageTest`.

## Desde la pill (1.86.0)

La pill no tiene lugar para trabajar un texto largo, editarlo o escribirle una instrucción a la IA con el teclado
abierto. Por eso dejó de alojar el desgrabador:

**Pill → lápiz → Insto Main → desgrabador escuchando.**

1. El lápiz de la pill no graba: pide el traspaso de la sesión a Insto Main (el mismo de «Ampliar») con una orden
   tipada, `MainActivity.EXTRA_DICTATION` = `DictationHandoff.Order` (`START` el lápiz; `OPEN` un dictado que ya
   escucha). El Intent usa `CLEAR_TOP | SINGLE_TOP`: si Insto Main está abierto se reusa esa instancia (y se cierran
   Ajustes si estaban abiertos); si no, se abre directo en la página del desgrabador, sin pasar por Inicio.
2. Insto Main guarda la orden en el `MainViewModel` del proceso (`DictationHandoff`) y la consume **una vez**, cuando
   está `RESUMED`. La decide por el estado real del único `DictationController`:
   - escuchando, terminando o con un texto por leer → lo muestra (nunca otra sesión ni un texto encima);
   - sin dictado y con micrófono → empieza a escuchar;
   - sin permiso → lo pide **una vez**, en Main; concedido, empieza (solo si sigue sin dictado); denegado, lo dice y no
     graba nada.
3. La pill se cierra cuando el traspaso salió. Si Insto Main no pudo abrirse (o se canceló el desbloqueo), la orden se
   descarta, nada grabó y la pill lo dice. Si un dictado ya escuchaba (por ejemplo «respondele a Juan»), deja de
   escuchar y el texto queda para Main: nunca un micrófono abierto donde no se ve.
4. Repetir el toque mientras el traspaso está en camino no hace nada; una orden repetida antes de consumirse no suma
   otra; una recreación de la actividad o la restauración tras la muerte del proceso no vuelven a tomarla.
5. Un dictado que empieza en la pill («respondele a Juan» sin texto) pasa a Main enseguida (`OPEN`). Abrir la pill con
   un texto por leer no la lleva a Main: la pill sigue siendo el asistente, y el lápiz abre ese texto.
6. «Atrás» en el desgrabador sale como en cualquier app (no vuelve a la pill, que lo devolvería a Main).

Lo que no cambió: los motores (Gemini Live, Transcribe, Groq, local), la cadena de respaldo, la detección de voz, la
recuperación de fragmentos, la IA sobre el texto, los destinos y la entrega. La captura de órdenes por voz de la pill
sigue igual: el desgrabador es otra cosa (dictado de textos largos).

Pruebas: `DictationHandoffTest` (JVM), `DictationHandoffFlowTest` (con el controlador real: una sola apertura del
micrófono, el texto terminado no se pisa, permiso denegado y concedido, traspaso fallido), `DictationCardTest`
(«Guardar» en el encabezado y el compositor a un lado). Capturas en
[`screenshots/desgrabador`](screenshots/desgrabador/README.md).

**A validar en un teléfono** (Robolectric no dibuja el teclado ni abre otra actividad): el traspaso real con Insto
Main cerrado, abierto y con Ajustes encima; el permiso del micrófono la primera vez; el teclado al editar y al
escribir la instrucción en Android 15 y 16, en pantalla chica y con letra grande; minimizar y volver; «Atrás».

## Cuentas

`phone/MathQuery.kt` resuelve en el teléfono, sin modelo ni red, un pedido que es **entero** una cuenta:

| Ejemplo | Resultado |
| --- | --- |
| «¿Cuánto es 25 por 4?», «25x4», «25 × 4» | 100 |
| «Calculá 120 dividido 7», «8 entre 2», «100/3» | 17,142857143 · 4 · 33,333333333 |
| «2 elevado a la 10», «2^10», «2 a la quinta», «9 al cuadrado» | 1.024 · 32 · 81 |
| «Raíz cuadrada de 144», «√144», «raíz cúbica de 27» | 12 · 3 |
| «El 15 % de 2300», «15 por ciento de 2300» | 345 |
| «2300 más el 10 %» (como una calculadora) | 2.530 |
| «dos más dos», «tres coma cinco por dos» | 4 · 7 |

- Números con la convención argentina: «3,5» es decimal y «1.500» es mil quinientos. Resultado con punto de miles
  y coma decimal; números enormes o diminutos en notación científica.
- Respeta la precedencia y los paréntesis. División por cero o raíz de un negativo: lo dice, sin resultado.
- Solo toma el pedido si todo es una cuenta (con «cuánto es», «calculá», «resolvé»… opcionales): «poné un timer de 5
  minutos» o «subí el volumen al 50 %» siguen su camino de siempre. Con una acción pendiente de confirmar no se
  interpreta como cuenta.
- La respuesta es una tarjeta «Cuenta» (resultado grande, la cuenta debajo) y se lee en voz alta si así está
  configurado.
