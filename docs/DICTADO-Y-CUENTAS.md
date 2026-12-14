# Dictado y cuentas

## Dictado (lápiz)

El lápiz está en la fila de herramientas del panel, junto a adjuntar y a la captura de pantalla, en la pill y en Insto
Main. **Desde 1.86.0 el desgrabador vive solo en Insto Main** (ver [«Desde la pill»](#desde-la-pill-186)): en la pill
el lápiz es un acceso directo.

- **Tocar el lápiz** (en Insto Main) empieza a dictar. La tarjeta «Dictado» muestra lo transcripto hasta el momento, en el orden en
  que se dijo, y si te está escuchando.
- **Tocarlo de nuevo** (o «Terminar») termina: la frase en curso no se pierde, se esperan las transcripciones
  pendientes y queda el texto completo, seleccionable, con **Copiar** (al portapapeles) y **Cerrar**.
- «Descartar» mientras dictás tira todo; «Cerrar» sobre el texto terminado, también. Si Insto Main sale de la
  pantalla (otra app, Ajustes), el dictado termina y el texto queda para leerlo al volver. Cerrar la pill ya no tira
  un texto terminado: es de Insto Main (un dictado que todavía escucha sí se cierra: nunca queda un micrófono abierto).
- **Editar** o escribir una instrucción para **IA**: el compositor de abajo se hace a un lado, así el teclado queda
  debajo de la tarjeta; «Guardar» o «Aplicar» están en el encabezado y el texto se desplaza dentro de lo que queda.
  Sin alturas fijas: solo el inset del teclado (`imePadding` de la página).
- Mientras dictás, el micrófono del panel y adjuntar quedan en espera: el lápiz tiene el micrófono.

Cómo funciona (`speech/DictationController.kt`): usa la misma captura del panel (`FloatingVoiceCapture`: AudioRecord,
WebRTC VAD, AAC) y la misma cadena de transcripción elegida en **Voz e IA → Transcripción** (Gemini Transcribe 1 →
Groq → Vosk, según el ajuste). Cada pausa cierra una frase (`VoiceSessionPolicy`), que se transcribe en segundo plano
mientras el micrófono vuelve a abrirse para la siguiente. Un silencio largo solo reabre el micrófono. Una frase que
no se pudo transcribir se cuenta y se avisa; el resto del texto se conserva. El audio de cada frase se borra al
transcribirla. Nada se interpreta, ejecuta ni envía al agente.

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
