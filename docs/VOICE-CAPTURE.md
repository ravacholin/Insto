# Captura de voz y rectificaciones

## Captura

Sigue siendo `AudioRecord` (16 kHz, mono) → WebRTC VAD → AAC en M4A → Groq Whisper. No hay transcripción local,
modelos nuevos ni dependencias nuevas. Cambian el modo del VAD, quién aplica la histéresis y los tiempos de
`VoiceSessionPolicy`.

### Qué hacía 1.12.0 y por qué fallaba

- `VadWebRTC(..., Mode.VERY_AGGRESSIVE, speechDurationMs = 60, silenceDurationMs = 0)`. El suavizado de
  android-vad 2.0.10 (leído del bytecode de `isContinuousSpeech`) da «voz» solo tras más de 3 cuadros vocales
  seguidos, y cualquier cuadro no vocal lo reinicia. Con voz baja o ruido, las decisiones crudas parpadean y la
  salida suavizada queda en «silencio» aunque la persona esté hablando.
- Un único cuadro de voz suavizado empezaba la grabación: un golpe o un clic generaba un audio que se enviaba a
  Whisper.
- 900 ms de silencio final en tramos de menos de 4 s, medidos desde el último cuadro de voz suavizado.
- 300 ms de pre-roll.

### Cómo se midió

No hay teléfono en este entorno. Se usó el mismo algoritmo de WebRTC VAD (`py-webrtcvad 2.0.14`) sobre habla
real en español: dos lecturas de dominio público de LibriVox (Quiroga y d'Aulnoy), unos 20 minutos. Con
`scripts/voice/build-vad-traces.py` se armaron 186 sesiones de captura: silencio inicial, una orden breve
(0,5–1,8 s), larga (4–9 s) o con una vacilación de 600, 900 o 1200 ms en el medio, y silencio final; en cuatro
condiciones: tranquila, voz baja (−20 dB), voz baja con ruido y ruido. Además, solo silencio y ruidos breves
(clic, golpe, dos golpes, pitido de 200 ms, ráfaga de 250 ms). Cada sesión pasa por un VAD nuevo, como en la app.
`app/src/test/resources/vad-traces-es.json` guarda solo las decisiones por cuadro (sin audio) y
`VoiceCaptureTraceTest` ejecuta `VoiceSessionPolicy` sobre ellas y compara con la política anterior.

Datos medidos que fijan los valores:

| Medición | Valor |
| --- | --- |
| Voz detectada con voz baja y ruido, modo 3 / modo 2 | 20–23 % / 59–73 % |
| Frases con un hueco interno ≥ 900 ms en esa condición, modo 3 / modo 2 | 56–72 % / 3–39 % |
| Hueco máximo dentro de una orden breve o larga (modo 2, crudo) | 860 ms |
| Una pausa real de 600 ms medida por el VAD | 660–1040 ms |
| Una pausa real de 900 ms medida por el VAD | 940–1260 ms |
| Retardo del primer cuadro de voz respecto del comienzo real (modo 2) | p99 397 ms, máx. 460 ms |
| Voz total de clics y un golpe | 160–220 ms en total, rachas ≤ 120 ms |
| Voz total de dos golpes, pitidos y ráfagas | 280–420 ms (igual que una palabra corta) |

### Política nueva

`FloatingVoiceCapture` pide al VAD decisiones crudas (`speechDurationMs = 0`, `silenceDurationMs = 0`) en modo
`AGGRESSIVE`, y `VoiceSessionPolicy` aplica la histéresis:

| Constante | Valor | Por qué |
| --- | ---: | --- |
| `ONSET_VOICED_MS` | 160 ms | Supera clics y golpes sueltos; no descarta ninguna orden del corpus |
| `ONSET_GAP_MS` | 300 ms | Un candidato que se calla antes de confirmarse era ruido |
| `PREROLL_MS` | 500 ms | Cubre el retardo máximo medido (460 ms) |
| `SHORT_TRAILING_MS` (< 4 s) | 1100 ms | Cubre los huecos internos (≤ 860 ms) y vacilaciones de 600 ms (≤ 1040 ms) |
| `MEDIUM_TRAILING_MS` / `LONG_TRAILING_MS` | 1600 / 2400 ms | Sin cambios |
| `HESITATION_MS` + `PAUSE_MARGIN_MS`, tope `MAX_ADAPTIVE_MS` | 600 + 400 ms, 2000 ms | Si la persona ya pausó y siguió, la siguiente pausa espera esa duración más un margen |

Los cuadros del candidato y el pre-roll se guardan en memoria hasta confirmar; si no se confirma, no se crea
ningún audio. Si la persona toca enviar, o el micrófono falla, mientras el candidato se confirma, ese habla se
escribe en lugar de descartarse. Los errores del micrófono (lectura fallida, Android que silencia la app, límite
de 5 minutos) conservan el audio ya grabado, como antes.

`FloatingVoiceCapture` recibe la entrada, el detector y el codificador por constructor interno solo para probar
el ciclo de vida en la JVM (`FloatingVoiceCaptureTest`): cancelación, segunda sesión, errores, envío manual y
limpieza de archivos. La app usa siempre `AudioRecord`, WebRTC VAD y AAC.

### Resultado (simulado, 140 sesiones con voz, 30 con ruido breve, 16 de silencio)

| Métrica | 1.12.0 | Ahora |
| --- | ---: | ---: |
| Envíos prematuros (cortan la orden) | 71 | 30 |
| … órdenes breves / largas / con pausa de 600 ms | 9 / 10 / 12 | 0 / 0 / 0 |
| … con pausa de 900 ms / 1200 ms | 20 / 20 | 10 / 20 |
| Inicio recortado (el pre-roll no alcanza) | 10 | 0 |
| Grabaciones por ruidos breves | 30 / 30 | 18 / 30 |
| … clics y golpes sueltos | 12 / 12 | 0 / 12 |
| Envíos en sesiones de silencio | 5 / 16 | 0 / 16 |
| Fin de una orden breve tras la voz, p50 / p95 | 720 / 800 ms | 940 / 1020 ms |
| Fin de una orden larga tras la voz, p50 / p95 | 1440 / 1520 ms | 1440 / 1540 ms |

El costo es de unos 220 ms más de espera al final de una orden breve. A cambio, ninguna orden breve, larga o con
una vacilación de 600 ms se corta, en ninguna de las cuatro condiciones.

### Límites conocidos

- Todo lo anterior es simulado: habla leída (no órdenes espontáneas), un VAD de escritorio del mismo algoritmo y
  ruido sintético. No se midió en un teléfono, con su micrófono, su control automático de ganancia ni
  `VOICE_RECOGNITION`. Antes de fijar los valores hay que repetir la medición con `scripts/measure-voice-latency.py`
  y personas reales, en silencio y con ruido.
- Una vacilación de 900 ms o más en una orden breve, antes de cualquier otra pausa, todavía se puede cortar: con
  silencio solo no se distingue del final. El botón LISTO sigue disponible.
- Pitidos, ráfagas y dos golpes seguidos duran lo mismo que una palabra corta («sí», «pausá») y siguen generando
  una grabación que llega a Whisper.

## Transcripciones dudosas

Whisper puede devolver texto inventado cuando el audio es silencio, ruido o música («Gracias por ver el video»,
una palabra repetida). Ese texto no está vacío, así que antes podía terminar como turno de Instinct: si el
interpretador local no lo manejaba, el panel mandaba el audio original al agente.

**Qué se pide.** `GroqTranscriber` pide `response_format=verbose_json` (mismo `whisper-large-v3-turbo`,
`language=es`, `temperature=0` y el prompt de vocabulario). La documentación de Groq
(console.groq.com/docs/speech-to-text) muestra que cada elemento de `segments` trae `id`, `seek`, `start`, `end`,
`text`, `tokens`, `temperature`, `avg_logprob`, `compression_ratio` y `no_speech_prob`. Groq no publica umbrales
numéricos: solo dice que valores de `avg_logprob` muy negativos o de `no_speech_prob` cercanos a 1 indican
problemas.

**Criterio** (`speech/TranscriptionConfidence.kt`, las tres constantes están solo ahí y se ajustan cambiando un
número). Son los umbrales estándar de Whisper (`no_speech_threshold`, `logprob_threshold` y
`compression_ratio_threshold`):

| Segmento | Condición |
| --- | --- |
| silencio dudoso | `no_speech_prob > 0.6` **y** `avg_logprob < -1.0` |
| repetición dudosa | `compression_ratio > 2.4` |

La transcripción se rechaza solo si **todos** los segmentos son dudosos por alguno de los dos criterios; un segmento
sano alcanza para aceptarla. Si la respuesta no trae `segments`, o a un segmento le falta un campo (o no es un
número), se acepta como antes: nunca se rechaza por falta de información. No hay listas de frases ni heurísticas
sobre el texto. Con el límite de grabación de 5 minutos la respuesta tiene a lo sumo unos diez segmentos (uno por
ventana de 30 s) y pesa pocos KB: el tope de lectura de 256 KB no cambió y alcanza de sobra.

**Qué pasa con un rechazo.** `TranscriptionException` con `doubtful = true` y código de salud `VERIFIED`: el
proveedor respondió bien, así que no degrada `ai.transcription` (el Centro de salud registra un éxito). No se
prueba el reconocedor local de diagnóstico y no se manda el audio a Instinct: el panel conserva el audio
(`AUDIO_READY`, «Reintentar» y descartar) y muestra «No te entendí bien. Probá de nuevo o descartá el audio.». El
botón «Abrir el chat y enviar a mano» ya existe, pero el panel lo muestra solo cuando el envío automático no está
listo; en ese caso el mensaje dice «…o enviá el audio a mano.». No se agregó interfaz nueva. Cada rechazo suma al
contador local «Transcripciones rechazadas por baja confianza».

**Qué está verificado y qué no.** Por prueba (`GroqTranscriberTest` con el interceptor de transporte y
`DoubtfulTranscriptionFlowTest`): un segmento sano acepta; todos en silencio dudoso o con `compression_ratio` alto
rechazan; una mezcla acepta; sin `segments` o sin los campos acepta; el rechazo no despacha el audio, no usa el
respaldo local, cuenta como éxito del proveedor y conserva el audio; una transcripción sana y una falla común
siguen el camino de siempre. **No se midió en un teléfono** con qué frecuencia Whisper marca como dudosa una voz
real muy baja o lejana (falsos rechazos): si aparecen, el contador del Centro de salud lo va a mostrar y el ajuste
es una de las tres constantes.

## Transcripción anticipada

La grabación se cierra y se sube recién después del silencio final (1100, 1600 o 2400 ms según la duración), así
que la transcripción espera detrás de ese silencio. Con «Transcripción anticipada» (Ajustes › Groq, activada por
defecto), la subida empieza durante la pausa.

**Criterio** (`VoiceSessionPolicy.shouldSpeculate`, sin cambiar las demás constantes): mientras se graba, cuando
pasan `SPECULATE_AFTER_MS` = 450 ms de silencio desde la última voz, en un enunciado de menos de 12 s
(`LONG_SPAN_MS`), y todavía no hubo una especulación para esa misma última voz. Una sola por pausa; si la voz
retoma, la anterior queda invalidada y la próxima pausa puede iniciar otra.

**Cómo funciona.** `FloatingVoiceCapture` guarda en memoria el PCM del enunciado (pre-roll, candidato y cuadros
escritos; hasta 12 s = 192.000 muestras). Al dispararse, copia ese PCM y lo codifica en un segundo `AacAudioWriter`
sobre un archivo temporal (`instinct_spec_*.m4a`), en otro hilo; el MP4 en curso no se toca y el archivo final,
el que se manda a Instinct, es el mismo de siempre. El panel transcribe la copia con el mismo `AudioTranscriber`
(mismo prompt y mismos chequeos, incluido el rechazo por baja confianza). Al terminar la captura (corte automático
o LISTO), si la especulación es de la misma última voz que la grabación final, se espera y se usa su texto en lugar
de subir el archivo final; si falló, fue rechazada por dudosa o es de otra voz, se sube el final como siempre, sin
mostrar nada. Retomar la voz, pausar, cerrar el panel o empezar otra captura cancela el pedido y borra el temporal.
Con una captura de pantalla seleccionada no se especula (su texto pasa a ser el mensaje).

**Medición.** En el Centro de salud, contadores de especulaciones usadas, descartadas (voz retomada, otra voz,
pausa o cierre) y fallidas (error o rechazo por dudosa); ninguna cuenta como falla de `ai.transcription` ni como
rechazo por baja confianza. En la latencia de voz, «Transcripción» mide lo que realmente se esperó después del
corte: con una especulación es solo lo que le faltaba. «Silencio» (`endpointMs`) no cambia.

**Costo.** Un pedido extra a Groq solo cuando hay una pausa de 450 ms o más y después se sigue hablando (o el
enunciado termina distinto). Si se habla de corrido y se corta, el pedido especulativo reemplaza al final: no hay
costo extra.

**Qué es medido y qué simulado.** Simulado sobre las 186 trazas de VAD de `VoiceCaptureTraceTest`
(`SPECULATION_METRICS`): 158 sesiones terminan en corte y en las 158 la especulación vigente se habría usado (es así
por construcción: el corte necesita más silencio que la especulación); hubo 50 especulaciones descartadas, 0,32
pedidos extra por envío, casi todas en dictados largos y en vacilaciones de 600–900 ms. La especulación arranca
entre 640 ms (mediana) y 1140 ms (p95) antes del corte. Las pruebas de `FloatingVoiceCaptureTest` y
`EarlyTranscriptionFlowTest` verifican el ciclo de vida (temporales borrados al cancelar, en la segunda sesión y
con error), la reutilización y la caída al camino normal. **No se midió en un teléfono** cuánto baja la latencia
real (depende de lo que tarde Groq frente a esa ventaja), ni el costo real de pedidos extra con habla natural.

**Límites.** El VAD puede marcar como silencio una sílaba muy baja dicha después de la pausa; si no hay otro cuadro
con voz, la copia no la incluye y el texto especulativo la pierde. Un enunciado de 12 s o más, o con más de 12 s de
audio guardado, no especula. Si se toca LISTO mientras la copia todavía se está codificando, se sube el final.

### Política adaptativa

La transcripción anticipada se decide por captura con `SpeculationPolicy` (ver `docs/releases/Unreleased.md`,
«Operaciones anticipadas adaptativas»): se mide cada copia (usada, descartada antes o después de subirla, fallida,
cuota) y, con evidencia suficiente de que casi no se aprovecha y ahorra poco, se reduce a una prueba de cada cinco.
El ajuste del usuario sigue mandando: apagado, no se transcribe nada por adelantado. La evidencia se lee en segundo
plano y se escribe agrupada: decidir al abrir el micrófono nunca toca el disco.

## Negaciones y rectificaciones

`RequestSafetyPolicy.rejection` no cambia: cualquier pedido que empieza con «no», «nunca», «ni», «jamás» o
«tampoco», o que tiene una condición, se rechaza. Antes de aplicarla, el `MainViewModel` reconoce dos casos
conversacionales:

- **Rectificación** (`RequestSafetyPolicy.rectification`): un «no» aislado, seguido de puntuación («No,», «No.»,
  «No…»), y después una orden afirmativa completa cuyo verbo no es una forma de prohibición («prendé», no
  «prendas») y que pasa por sí sola las reglas de seguridad. «No, prendé la linterna» ejecuta «prendé la
  linterna» desde el principio del circuito, con sus confirmaciones y la verificación semántica final. «No
  prendas…», «No quiero que…», «No, no prendas…» y «No prendé…» (sin puntuación) no son rectificaciones.
  Si había algo pendiente de confirmar, se cancela antes.
- **Rectificación anafórica** («No, mejor ponelo al 30»): se resuelve solo si lo pendiente (el plan a confirmar,
  su borrador o la aclaración de volumen) tiene un único nivel ajustable: volumen, volumen temporal o brillo. Si
  no, se pide la orden completa. No se usan acciones ya ejecutadas como referencia.
- **Cancelación** (`RequestSafetyPolicy.cancelsPending`): «No lo hagas», «No envíes ese mensaje», «Mejor no»,
  «No, cancelá». Cancelan lo pendiente sin ejecutar ni enviar; si no hay nada pendiente, no se ejecuta nada y se
  avisa.

«No molestes» sigue siendo una negación (nunca activa No molestar) y «Activá No molestar» funciona igual.

Corpus de 32 frases (`ConversationalNegationTest.negationMetrics`): antes 0 falsos positivos y 8 falsos negativos
(rectificaciones legítimas rechazadas); ahora 0 y 0. Es un corpus escrito para esta tarea, no habla real.

## Corregir la frase escuchada (1.44.0)

La frase que el panel muestra entre comillas se puede tocar (subrayado punteado gris de 1 dp):

- **Un toque** la pasa al campo de texto con el foco y el cursor al final, y el panel dice «Corregí el texto y
  envialo.». Lo que esperaba una respuesta (confirmación, opciones, borrador, recordatorio) se descarta sin
  ejecutar; un audio retenido se borra. Al enviar, la frase corregida se interpreta de cero, primero en local. Si la
  acción ya se había hecho, el pedido nuevo no la deshace. No hace nada mientras se graba o escucha, mientras se
  ejecuta una acción ni mientras las palabras todavía están entrando (`HeardPhrase` espera su reloj).
- **Mantener apretada una palabra** (`PhraseWords.at`) ofrece «Corregir esta palabra», que cambia solo esa
  (`PhraseWords.replace`) y pasa al campo, y «Recordar cómo se escribe», que la guarda en el vocabulario propio.
- **Vocabulario propio** (`CustomVocabularyStore`, `custom-vocabulary.json`): hasta 60 palabras de hasta 40
  caracteres, sin repetidas (sin distinguir tildes ni mayúsculas). `VocabularyHints.build` las pone justo después de
  los términos fijos y antes de rutinas, lugares, frases y apps, dentro de los 600 caracteres de siempre; la pista se
  rehace al guardar una. Solo viajan como parte del pedido de transcripción, como los lugares y las rutinas. Se
  editan en Ajustes → Voz e IA → Reconocimiento e interpretación y la copia de seguridad las restaura sumando.
