# Dictado y cuentas

## Dictado (lápiz)

El lápiz está en la fila de herramientas del panel, junto a adjuntar y a la captura de pantalla, así que aparece igual
en la pill y en Insto Main (los dos dibujan `AssistOverlayScreen`).

- **Tocar el lápiz** empieza a dictar. La tarjeta «Dictado» muestra lo transcripto hasta el momento, en el orden en
  que se dijo, y si te está escuchando.
- **Tocarlo de nuevo** (o «Terminar») termina: la frase en curso no se pierde, se esperan las transcripciones
  pendientes y queda el texto completo, seleccionable, con **Copiar** (al portapapeles) y **Cerrar**.
- «Descartar» mientras dictás, o cerrar el asistente, tira todo. Si el panel sale de la pantalla (otra app, Ajustes),
  el dictado termina y el texto queda para copiarlo al volver.
- Mientras dictás, el micrófono del panel y adjuntar quedan en espera: el lápiz tiene el micrófono.

Cómo funciona (`speech/DictationController.kt`): usa la misma captura del panel (`FloatingVoiceCapture`: AudioRecord,
WebRTC VAD, AAC) y la misma cadena de transcripción elegida en **Voz e IA → Transcripción** (Gemini Transcribe 1 →
Groq → Vosk, según el ajuste). Cada pausa cierra una frase (`VoiceSessionPolicy`), que se transcribe en segundo plano
mientras el micrófono vuelve a abrirse para la siguiente. Un silencio largo solo reabre el micrófono. Una frase que
no se pudo transcribir se cuenta y se avisa; el resto del texto se conserva. El audio de cada frase se borra al
transcribirla. Nada se interpreta, ejecuta ni envía al agente.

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
