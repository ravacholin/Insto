# Transcripción en directo con Gemini Transcribe Live 1

Con el motor **Gemini Live + Transcribe** (el nuevo predeterminado), el micrófono del panel le manda el audio a
**Gemini Transcribe Live 1** (`gemini-transcribe-live-1`) mientras la persona habla. La pill e Insto Main muestran el
texto provisional y el definitivo. Cuando la captura decide que la intervención terminó, se usa **una sola
transcripción definitiva**. Si Live no la da a tiempo, la **misma grabación AAC**, que se guarda en paralelo, pasa a la
cadena de [`TRANSCRIPCION-GEMINI.md`](TRANSCRIPCION-GEMINI.md).

## Enrutamiento

| Qué | Motor |
| --- | --- |
| Micrófono del panel | Gemini Transcribe Live 1 |
| Falla técnica de Live (conexión, corte, demora, saturación, audio incompleto) | Gemini Transcribe 1 → Groq → Vosk, con la grabación |
| Clave de Gemini rechazada o cuota agotada en Live | Directo a Groq (Transcribe 1 se saltea en ese pedido) → Vosk |
| Sin conexión | Vosk, si está instalado y activado; Live ni se conecta |
| Reintentos, audios guardados o compartidos, segunda escucha de música | Gemini Transcribe 1 → Groq → Vosk |
| Captura con captura de pantalla adjunta | Sin Live (como antes) |

Un pedido para el agente (el Dot) va como texto: la transcripción definitiva, tal cual. La grabación se sube solo si
fallan todos los motores o si en la tarjeta tocás «Mandar el audio» (1.69.0).

El ajuste está en **Voz e IA → Transcripción → Motor de transcripción**. Sigue disponible «Gemini Transcribe 1», «Groq
Whisper» y «Local». Solo una preferencia ausente toma el nuevo predeterminado: si alguien ya eligió un motor, se
conserva (`TranscriptionProvider.of`). «Restaurar valores de transcripción» vuelve a Gemini Live + Transcribe.

## Protocolo verificado (Gemini Developer API)

Verificado el 11/12/2026 en aistudio.google.com/docs/live-api/live-transcribe, /api-reference/live,
/docs/live-api/session-management, /docs/models/gemini-transcribe-live-1, /docs/pricing y /docs/rate-limits
(ai.google.dev redirige ahí). No se usa nada de Vertex AI.

- **WebSocket**: `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=<clave>`.
  La clave va como parámetro `key`, como indica la documentación. No se usan tokens efímeros: la conexión sale del
  teléfono con la clave de la persona. La URL no se registra en ningún lado (cliente OkHttp sin listener de tiempos).
- **Setup** (primer mensaje):
  ```json
  {"setup":{"model":"models/gemini-transcribe-live-1",
    "generationConfig":{"responseModalities":["TEXT"]},
    "inputAudioTranscription":{"mode":"VERBATIM","languageCodes":["es","en"],"customVocabulary":[…]},
    "realtimeInputConfig":{"automaticActivityDetection":{"disabled":true}}}}
  ```
  `languageCodes` vacío equivale a detección automática (el mismo interruptor que Groq). `customVocabulary` es la lista
  de Transcribe 1 (`VocabularyHintProvider.cachedTerms()`, hasta 1000 términos). VERBATIM es el modo predeterminado y
  se pide explícitamente.
- **Endpointing manual**: con la detección automática desactivada, Insto manda `{"realtimeInput":{"activityStart":{}}}`
  antes del primer audio y `{"realtimeInput":{"activityEnd":{}}}` cuando la captura decide el final. El VAD WebRTC, el
  pre-roll y `VoiceSessionPolicy` siguen siendo la autoridad. `audioStreamEnd` solo vale con la detección automática y
  no se usa.
- **Audio**: `{"realtimeInput":{"audio":{"data":"<base64>","mimeType":"audio/pcm;rate=16000"}}}`, con PCM mono de 16
  bits little-endian en fragmentos de 100 ms (1600 muestras).
- **Eventos**:
  - `setupComplete`: Insto no manda audio antes; los frames esperan en un buffer acotado.
  - `serverContent.interimInputTranscription.text`: provisional, reemplaza al anterior.
  - `serverContent.inputTranscription.text`: segmento definitivo. En VERBATIM se concatena; si llega acumulado, no se
    duplica.
  - `serverContent.turnComplete`: cierra la intervención después de `activityEnd`. La documentación del modelo de
    transcripción no promete que llegue (no describe qué manda el servidor después de `activityEnd`), así que la
    intervención también se cierra cuando, después de `activityEnd`, hay texto final y ningún texto provisorio
    pendiente durante 350 ms (`LIVE_SETTLE_MILLIS`). Sin esto, cada orden esperaba el límite de finalización y la
    misma grabación terminaba también en Transcribe 1.
  - `goAway`: aviso de corte (no se reanuda: una intervención dura segundos).
  - Los mensajes pueden llegar en frames binarios: se leen igual.
- **Cierres**: 1008 con problema de clave → clave rechazada; 1008 con inactividad → demora; cualquier otro 1008 →
  modelo no disponible para esta clave (solo Live, nunca toda la clave); 1011 con `RESOURCE_EXHAUSTED` → cuota; otro
  1011 → servidor; 1007 → pedido rechazado; 1006 o un corte → desconexión. Un upgrade rechazado se clasifica como en
  Transcribe 1, salvo un 403 sin `API_KEY` en el cuerpo, que se toma como «Live no disponible».
- **Nivel gratuito**: disponible y sin cargo. El límite es de 50 000 tokens por minuto, sin RPM ni RPD fijados (≈25
  tokens de audio por segundo). En el nivel gratuito Google puede usar el contenido para mejorar sus productos: lo
  avisa la descripción del ajuste. Pago: USD 2,50 por millón de tokens de entrada (≈USD 0,0038/min). **Insto no
  habilita nada pago.**
- **Límites de sesión**: hasta 10 minutos por sesión de streaming y cierre a los 120 s de inactividad. Una grabación
  del panel dura como mucho 5 minutos y la conexión se cierra al terminar cada intervención: nunca queda abierta.

## Arquitectura

- `GeminiLiveProtocol`: los mensajes y su lectura. Es puro y está probado en JVM.
- `GeminiLiveTranscriber`: abre una `LiveTranscriptionSession` por captura. Tiene su propio circuito
  (`TranscriptionCircuitBreaker.geminiLive`) y respeta las restricciones de toda la clave que guarda el circuito de
  Transcribe 1 (`sharedRestriction()`: clave rechazada o cuota). Una clave rechazada en Live abre también el circuito de
  Transcribe 1 hasta que la clave cambie. Una cuota de Live pausa solo Live, y en ese pedido Transcribe 1 se saltea.
- `LiveTranscriptionSession`: un WebSocket, una intervención. Es el `PcmTap` de la captura.
- `LiveTranscriptionController`: la sesión del panel, ligada a la generación de `FloatingSessionController` e
  independiente de `MainViewModel`. `begin` al abrir el micrófono, `take` una sola vez al enviar (otra generación la
  cancela), `cancel` ante pausa, cierre, texto, nueva escucha o «Cancelar».
- `VoiceRequestProcessor` (`ui/`): lo que pasa después de la captura de un pedido de voz del panel, hasta su texto.
  Termina la grabación (o reusa la retenida), espera el texto final de Live, la transcripción anticipada o la cadena
  de respaldo, y reporta salud, diagnósticos, contadores y latencia. Devuelve un resultado tipado (`Finished`,
  `Outcome`); el ruteo del texto (agente, acciones del teléfono, tarjeta de elección) queda en `MainViewModel`. No
  guarda estado propio del pedido: la generación, el audio y el texto retenidos siguen en `FloatingSessionController`.
- `FloatingVoiceCapture.setPcmTap`: entrega al tap exactamente los frames que escribe en el AAC, en el mismo orden (el
  pre-roll y el candidato al confirmarse el habla, después cada frame) y avisa el final. Si el tap falla, se descarta;
  la grabación nunca depende de él. No se abre otro micrófono.
- `FallbackAudioTranscriber.transcribeDetailed(file, spentMillis, skip, prior)`: la cadena después de Live. Descuenta
  del presupuesto global el tiempo ya gastado, saltea Transcribe 1 si la clave o la cuota lo piden y pone el intento de
  Live primero en los intentos (diagnósticos y Centro de salud).

## Rendimiento y confiabilidad

- **Hilos**: el hilo de captura solo hace `trySend` a un canal acotado. Main nunca espera la red. La clave se lee, se
  conecta y se envía en `Dispatchers.IO` y en los hilos de OkHttp. `WebSocket.send` solo encola.
- **Apertura**: `begin` arranca la conexión justo antes de `capture.start()` sin esperar nada, así que el micrófono abre
  igual que antes.
- **Límites propios**, dentro del presupuesto del PR #249 (`TranscriptionFallbackPolicy`):
  - conexión: 4 s hasta `setupComplete` (`LIVE_CONNECT_MILLIS`);
  - buffer: 10 s de frames (`LIVE_BUFFER_FRAMES`);
  - transmisión: hasta 256 KB encolados sin escribir (`LIVE_MAX_QUEUE_BYTES`);
  - finalización: 1,5 s + 0,1 s por segundo de audio, como mucho 4 s y nunca más que la parte de Transcribe 1 para esa
    grabación (`liveFinalizationMillis`).

  Lo que se espera a Live se descuenta del presupuesto global de la cadena: las esperas no se suman.
- **Abandono**: desconexión, buffer lleno, cola saturada, audio incompleto (captura cancelada o fallida), clave,
  cuota, modelo no disponible o demora terminan la sesión en el acto y la grabación sigue por la cadena. Una sesión
  que ya falló no se espera.
- **Circuito propio**: dos fallas técnicas seguidas pausan Live 30 s. Un modelo no disponible o una clave rechazada lo
  pausan 10 minutos, y una cuota el tiempo de la cuota. Mientras está en pausa, el micrófono no transmite y la
  grabación va a Transcribe 1 como antes de Live. Una cancelación o un salteo (sin clave, sin red) no cuentan como
  falla.
- **Respuesta vacía**: si Live termina el turno sin texto, la respuesta es dudosa, igual que con Transcribe 1. El
  audio se conserva para reintentar o descartar, no se ejecuta nada y no se consulta otro modelo.
- **Transcripción anticipada**: con Live transmitiendo está apagada (subiría el mismo audio dos veces). Sin Live
  (otro motor, circuito en pausa, captura de pantalla) funciona como siempre. Si Live se saltea después de empezar
  (por ejemplo, porque no hay clave), esa captura queda sin anticipada.
- **Una sola definitiva**: la sesión tiene un único resultado. `take` la saca del controlador y el texto se usa una
  vez. Los finales o `turnComplete` tardíos o duplicados se ignoran, y un `turnComplete` anterior a `activityEnd` no
  cierra nada.

## UX

- `FloatingAssistantState.liveTranscript` lleva lo que Live escucha, con `committed` (definitivo) e `interim`
  (provisional). `AssistOverlayScreen` lo muestra en el mismo lugar donde aparece «Escuché», solo mientras se escucha,
  graba o transcribe y no hay transcripción. Lo definitivo se ve en el color del texto y lo provisional en gris y
  cursiva. Es la misma pantalla para la pill y para Insto Main, sin rediseño.
- Lo parcial **nunca** se interpreta, se envía ni se ejecuta: solo `LiveResult.Text` se vuelve `transcript` y pasa al
  router, igual que la respuesta de Transcribe 1.
- **Corte manual**: si la persona aprieta el botón mientras la captura todavía oye voz (un ruido de fondo la mantiene
  abierta), lo que vio en pantalla es lo que quiso decir. Live tiene 1 s (`LIVE_MANUAL_CUT_MILLIS`) para cerrar el
  texto; si no lo cierra, se usa el texto en pantalla (definitivo y provisorio) como transcripción de Live, en lugar de
  mandar la grabación a Transcribe 1. Es la única vez que lo provisorio se usa, y solo porque la persona lo confirmó
  al cortar. Sin texto en pantalla, la espera y el respaldo son los de siempre. El corte automático (silencio) no cambia.
- Cuando hay respaldo, la línea de estado dice con qué motor se está transcribiendo («Transcribiendo con Gemini
  Transcribe 1…», «… con Groq Whisper…»). Lo mismo vale para Transcribe 1 → Groq.
- Sin estados bloqueados: toda espera de Live tiene límite, y «Cancelar», pausa y cierre cancelan la sesión. Se
  mantienen las correcciones de #246 y #247: el estado vuelve a «Audio listo» con la grabación o a reposo.

## Diagnósticos

- `TranscriptionSource.GEMINI_LIVE` y `TranscriptionDiagnostics.Source.GEMINI_LIVE`: la cadena por proveedor y los
  «textos usados» ahora incluyen Live.
- `TranscriptionDiagnostics.LiveStats` registra:
  - sesiones, definitivas, vacías, canceladas y salteadas;
  - desconexiones, cuotas, demoras y otras fallas, que suman los respaldos;
  - porcentaje de éxito;
  - medias y último valor de conexión, primer parcial y fin del habla → definitiva.
- En **Ajustes → Transcripción → Calidad y latencia** aparecen esas líneas y la «Espera media hasta el texto» de Live,
  Gemini Transcribe 1 y Groq.
- `VoiceLatency` suma `liveConnectMs`, `liveFirstPartialMs` y `liveFinalMs`. El Centro de salud suma las etapas «Live ·
  conexión», «Live · primer texto parcial», «Live · fin del habla a texto definitivo» y «Transcripción · Gemini
  Live / Gemini Transcribe 1 / Groq» (p50/p95 por día) para comparar la latencia total por motor.
- Centro de salud: chequeo nuevo **«Transcripción · Gemini Transcribe Live 1»** (`ai.transcription_gemini_live`). Cada
  falla de Live se registra ahí aunque después otro motor transcriba.
- Contadores diarios: definitivas, vacías, desconexiones y cuotas de Live, y grabaciones que pasaron de Live a la
  cadena.
- Nunca se registran la clave, el audio, el vocabulario ni el texto.

## Pruebas

- `GeminiLiveTranscriberTest` (JVM):
  - protocolo: setup, PCM little-endian, eventos, unión de segmentos, cierres y upgrades;
  - buffer antes de `setupComplete` (pre-roll) y fragmentos de 100 ms;
  - comando corto, pausas, negaciones y nombres musicales (vocabulario);
  - respuesta vacía dudosa;
  - pérdida de conexión, cierre por cuota y clave, límite de conexión, final tardío, buffer lleno y cola saturada,
    audio incompleto, sin clave y sin red;
  - cancelación;
  - controlador: una definitiva por intervención y por generación, clave rechazada → Groq, cuota, circuito propio,
    límite de finalización dentro del presupuesto.
- `TranscriptionChainTest`: la cadena después de Live (Transcribe 1, salto directo a Groq, Vosk sin red) y el
  presupuesto descontado.
- `FloatingVoiceCaptureTest`: el tap recibe exactamente los frames grabados con el pre-roll; termina incompleto al
  cancelar; un tap que falla no corta la grabación.
- `TranscriptionStatsTest`: líneas de Live y comparación.
- `GeminiLiveTranscriptionFlowTest` (Robolectric, nivel informativo): los parciales se muestran y no se ejecutan, la
  definitiva se ejecuta una vez aunque el servidor la repita, y una desconexión pasa la misma grabación a Transcribe 1
  una sola vez.

## Pendiente en un teléfono real

Desde este entorno no hay clave de Gemini ni micrófono. Queda por verificar con una clave real:

1. Que la clave de la persona tenga acceso a `gemini-transcribe-live-1` en el nivel gratuito. Si no lo tiene, el
   Centro de salud muestra «Transcripción · Gemini Transcribe Live 1» en falla y Transcribe 1 transcribe mientras
   tanto, con 10 minutos de pausa entre intentos.
2. Que el endpointing manual (`automaticActivityDetection.disabled` con `activityStart`/`activityEnd`) se acepte para
   este modelo. La guía lo describe para Live; si el servidor lo rechazara (cierre 1007), Live queda en pausa y conviene
   cambiar `manualActivity` a `false` en `GeminiLiveProtocol.setup` y mandar `audioStreamEnd`.
3. La latencia real de conexión, primer parcial y definitiva en 4G y wifi, para ajustar `LIVE_CONNECT_MILLIS` y
   `liveFinalizationMillis`.
4. Si `turnComplete` llega después de `activityEnd` (también con «pausá» o en silencio) y si 350 ms de espera alcanzan
   para que un final tardío no corte la frase. En el Centro de salud, los tiempos agotados de Live tienen que ser raros.
5. Que con ruido de fondo y corte manual el texto en pantalla sea el que se ejecuta, sin pasar por Transcribe 1.
6. El comportamiento con `goAway` y con cortes de red al cambiar de wifi a datos.
7. Los textos parciales en la pill e Insto Main con TalkBack (región viva educada).
