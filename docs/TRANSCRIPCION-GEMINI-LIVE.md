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
| Sin red | Vosk, si está instalado y activado; Live ni se conecta |
| Red todavía sin validar por Android (1.113.1) | Live lo intenta; si falla, la cadena remota con lo que quede de 4 s y después Vosk |
| Reintentos, audios guardados o compartidos, segunda escucha de música | Gemini Transcribe 1 → Groq → Vosk |
| Captura con captura de pantalla adjunta | Live como siempre (1.75.0); el texto definitivo queda en la caja para editarlo y nunca se ejecuta como orden |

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
  `languageCodes` vacío equivale a detección automática (el mismo interruptor que Groq). `customVocabulary` sale de las
  mismas fuentes que la lista de Transcribe 1, con su propio orden y tamaño desde 1.72.0
  (`VocabularyHintProvider.cachedLiveTerms()`, hasta 500 términos; ver «Fin del habla y preinterpretación»). VERBATIM es el modo predeterminado y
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
  (otro motor, circuito en pausa) funciona como siempre. Con una captura de pantalla adjunta queda apagada. Si Live se saltea después de empezar
  (por ejemplo, porque no hay clave), esa captura queda sin anticipada.
- **Una sola definitiva**: la sesión tiene un único resultado. `take` la saca del controlador y el texto se usa una
  vez. Los finales o `turnComplete` tardíos o duplicados se ignoran, y un `turnComplete` anterior a `activityEnd` no
  cierra nada.

## Fin del habla y preinterpretación (1.72.0)

Tres cambios, todos sobre piezas existentes (`VoiceSessionPolicy`, `LiveTranscriptionSession`, el parser del panel,
`VocabularyHints`, `LocalCounters`). No hay pedidos nuevos a ninguna API: todo lo nuevo corre en el teléfono.

- **Asentamiento de Live sin `turnComplete`.** Dos problemas revisados en `LiveTranscriptionSession`:
  - *Carrera*: el trabajo de los 350 ms podía estar ya cerrando el turno cuando llegaba un texto nuevo (cancelarlo no
    lo detiene). Ahora cada evento de texto sube un número de generación bajo el lock, y el cierre comprueba la
    generación, lee el texto y fija el resultado en el mismo paso. Un texto que llega antes queda incluido; uno que llega
    después se ignora como tardío. Esta ventana es de microsegundos entre hilos y no se puede reproducir con tiempo
    virtual: está cubierta por revisión, no por una prueba.
  - *Asentamiento prematuro*: si el último texto había llegado antes de `activityEnd` y después no llegaba nada, los
    350 ms contaban desde `activityEnd` aunque el servidor todavía no hubiera contestado por el último fragmento (corte
    manual a mitad de frase). Ahora, en ese caso, el turno espera además 900 ms sin texto desde el último texto
    (`LIVE_SETTLE_QUIET_MILLIS`). Cuando el texto llegó durante el silencio final (el corte por silencio normal), esa
    ventana ya pasó y la espera sigue siendo de 350 ms. Si llega texto después de `activityEnd`, la regla es la de
    antes.
- **Endpointing con el texto de Live** (`TextEndpointHint`, leída por `VoiceSessionPolicy` en cada frame). La
  política adaptativa (duración, pausas) sigue siendo la base. Lo que agrega el texto:
  - una frase que termina donde una oración no puede terminar (preposición, artículo, conjunción, clítico o coma:
    «poné una alarma para») espera hasta `MAX_ADAPTIVE_MS` (2 s);
  - un texto definitivo, que cierra la oración («.», «!», «?»), estable 300 ms (`TEXT_STABLE_MS`), llegado después de
    la última voz y que el parser local ya reconoce como una orden entera, en una intervención corta (menos de 4 s) y
    sin vacilaciones, termina tras 800 ms de silencio (`TEXT_TRAILING_MS`) en lugar de 1100 ms;
  - sin Live, sin texto, con texto provisorio o en cualquier otro caso, nada cambia.

  El texto solo mueve el fin de la grabación; nunca se ejecuta desde ahí. Contadores: «Live: cortes adelantados por
  una orden completa» y «Live: esperas alargadas por una frase sin terminar».
- **Preinterpretación local especulativa** (`LocalPreinterpretation`). Cuando Live da texto definitivo sin nada
  provisorio, el parser local del panel (el mismo `PhoneCommandParser` con atajos) lo lee fuera del hilo principal.
  Eso alimenta la pista anterior («la reconoce como orden») y, si la definitiva de Live es exactamente ese texto,
  con los mismos atajos, rutinas y el mismo minuto que lee el parser, el ruteo usa esa lectura en lugar de repetirla.
  Después pasa por todas las reglas de siempre: rectificaciones, prohibiciones, confirmaciones, chequeos de
  seguridad y la verificación final. Cualquier cambio de texto, texto provisorio, una captura nueva o una
  cancelación descartan lo preparado. Lo provisorio nunca se interpreta para ejecutar. Contadores: usadas y
  descartadas.
- **Vocabulario de Live** (`VocabularyHints.liveVocabulary`). Las mismas fuentes y la misma limpieza que la lista de
  Transcribe 1, en la misma pasada. El orden pone primero los nombres propios de la persona: palabras fijas, su
  diccionario, los contactos permitidos, rutinas, lugares y frases aprendidas. Después van hasta 200 nombres
  musicales y al final las apps, en total hasta 500 términos (`LIVE_MAX_TERMS`). El setup va antes del primer audio:
  con muchas apps, la lista de Transcribe 1 llegaba a 1000 términos. Lo que se corta primero es la cola de las apps,
  que en su mayoría son marcas que el modelo ya escribe bien. Transcribe 1 conserva su lista. El efecto en el tiempo
  de conexión no se midió.

### Benchmark (`LiveVoiceBenchmarkTest`, reproducible)

Imprime líneas `LIVE_BENCH`. Las decisiones VAD (`vad-traces-es.json`, 160 sesiones con voz de habla real) y los
textos (`gemini-es-corpus.json`) son reales. **Los tiempos de Live son guionados**: no son grabaciones de respuestas
de Gemini. Resultados de esta versión:

| Fin de la grabación (latencia desde la última voz) | p50 corta | p95 corta | Cortes prematuros |
|---|---|---|---|
| Sin texto (hoy, y sin Live) | 940 ms | 1020 ms | 30 (pausas de 900 y 1200 ms, como antes) |
| Orden completa al final, Live a 300 ms | 640 ms | 720 ms | 30 (los mismos) |
| Ídem, Live a 500 ms | 800 ms | 800 ms | 30 (los mismos) |
| Ídem, Live a 700 ms | 940 ms | 1000 ms | 30 (los mismos) |
| Frase sin terminar antes de cada pausa | igual | igual | 0 |
| Peor caso: cada tramo es una orden y Live lo cierra con punto | igual | igual | 49 a 300 ms (9 de 20 con pausa de 600 ms) |

Sin el requisito de oración cerrada, el peor caso cortaba esas pausas de 600 ms («poné música… de Coldplay»). Por eso
se exige. Que Live puntúe solo al final de la oración está pendiente de verificar en un teléfono (ver abajo). Las
órdenes largas y las de pausas no cambian de latencia.

| Fin del turno de Live (sin `turnComplete`) | Silencio final: espera | Corte manual: colas de 100 a 800 ms perdidas |
|---|---|---|
| Solo 350 ms (antes) | 350 ms | 5 de 8 (todas las de 400 ms o más) |
| 350 ms + ventana quieta de 900 ms (1.72.0) | 350 ms | 0 de 8 (espera 450–1150 ms) |

Corpus (131 textos y turnos, 422 prefijos de palabras):

- ninguna orden entera se toma por frase sin terminar;
- 181 prefijos sí (alargarían la espera, nunca cortan);
- 46 prefijos son una orden local por sí mismos, y 37 de ellos distinta de la orden entera. Por eso lo provisorio
  nunca se ejecuta y el corte adelantado pide oración cerrada.

El parser tarda 162 µs de mediana y 479 µs de p95 en la JVM de CI, no en un teléfono: la preinterpretación ahorra
poco tiempo de interpretación. Su valor está en la pista de fin del habla.

## UX

- `FloatingAssistantState.liveTranscript` lleva lo que Live escucha, con `committed` (definitivo) e `interim`
  (provisional). `AssistOverlayScreen` lo muestra en el mismo lugar donde aparece «Escuché», solo mientras se escucha,
  graba o transcribe y no hay transcripción. Lo definitivo se ve en el color del texto y lo provisional en gris y
  cursiva. Es la misma pantalla para la pill y para Insto Main, sin rediseño.
- Lo parcial **nunca** se ejecuta ni se envía: solo `LiveResult.Text` se vuelve `transcript` y pasa al router, igual
  que la respuesta de Transcribe 1. Desde 1.72.0, el texto definitivo que Live ya dio se lee localmente para decidir el
  fin de la grabación («Fin del habla y preinterpretación»). Esa lectura solo se reutiliza si la definitiva es idéntica,
  y después pasa por todas las validaciones.
- **Corte manual**: si la persona aprieta el botón mientras la captura todavía oye voz (un ruido de fondo la mantiene
  abierta), lo que vio en pantalla es lo que quiso decir. Live tiene 1 s (`LIVE_MANUAL_CUT_MILLIS`) para cerrar el
  texto; si no lo cierra, se usa el texto en pantalla (definitivo y provisorio) como transcripción de Live, en lugar de
  mandar la grabación a Transcribe 1. Es la única vez que lo provisorio se usa, y solo porque la persona lo confirmó
  al cortar. Sin texto en pantalla, la espera y el respaldo son los de siempre. El corte automático (silencio) no cambia.
- Cuando hay respaldo, la línea de estado dice con qué motor se está transcribiendo («Transcribiendo con Gemini
  Transcribe 1…», «… con Groq Whisper…»). Lo mismo vale para Transcribe 1 → Groq.
- Sin estados bloqueados: toda espera de Live tiene límite, y «Cancelar», pausa y cierre cancelan la sesión. Se
  mantienen las correcciones de #246 y #247: el estado vuelve a «Audio listo» con la grabación o a reposo.

## Dictado continuo (1.80.0)

El dictado del lápiz (`DictationController`) usa Live cuando el motor elegido es Gemini Transcribe Live 1. Es solo
transcripción: nada se interpreta ni se ejecuta. No hay otra infraestructura de WebSocket: `LiveDictationStream`
reutiliza el protocolo, el cliente, la clave y el circuito de `GeminiLiveTranscriber` (`dictation(scope)`).

- **Una sola sesión por dictado.** La conexión se abre al empezar y cada frase (lo que la captura corta por pausa) es
  un turno (`activityStart`/`activityEnd`) en la misma conexión; no se reconecta por pausa. Un turno espera a que
  termine el anterior. A los 9 minutos se rota la conexión, solo entre frases con audio.
- **Texto provisional y consolidado.** Lo parcial se ve en cursiva y gris debajo de lo consolidado; nunca se usa como
  resultado ni se duplica: cada frase se consolida una vez.
- **Recuperación de fragmentos.** Cada frase se sigue grabando en un archivo como siempre. Si Live no la confirma (corte,
  8 s sin definitiva, 4 s para finalizar), solo **ese** audio se transcribe con la cadena (Gemini Transcribe 1 → Groq →
  Vosk) y el texto se inserta en su lugar. Un texto tardío de Live después de eso se descarta (conexión nueva). Si
  ningún motor puede, el dictado termina como «Dictado incompleto».
- **Sin palabras no se recupera.** Si Live recibió la frase entera y en 4 s no escuchó ninguna palabra (ni parcial ni
  definitiva: una tos, un golpe, ruido que el VAD tomó por voz), la frase queda vacía y su audio no va a la cadena.
  Mandarlo solo hacía que Transcribe 1 o Whisper inventaran texto («Gracias por ver el video»). Ese turno tampoco
  cuenta como corte, así que no acerca a Live al abandono. Si Live escuchó algo y no lo consolidó, se recupera igual
  que antes.
- **Cambio de motor.** Clave rechazada, cuota, servicio no disponible, sin clave o sin red: Live se abandona para el
  resto del dictado y sigue la cadena de siempre, sin mostrar error. Hasta 3 reconexiones por cortes; un cierre por
  inactividad del servidor no cuenta.
- Un solo dueño del micrófono (la captura del dictado), generación invalidada al cerrar o empezar otro, y todo lo del
  dictado con destino (editar, IA, deshacer, copiar, nota, mandar, Dot, invalidación de entregas) sin cambios: los
  destinos aparecen solo con el texto consolidado.
- **Estados:** Escuchando, Transcribiendo en vivo, Recuperando fragmento, Cambiando de motor, Finalizando, Dictado
  listo y Dictado incompleto. Sin animaciones decorativas.
- **Métricas** (`DictationMetrics`, Centro de salud › Métricas): por motor (en vivo o por fragmentos), p50/p90 de
  tiempo al primer parcial, a cada consolidación y de finalización, duración, reconexiones, cambios de motor y
  fragmentos recuperados y perdidos, de los últimos 30 dictados. **No hay mediciones en un teléfono todavía**: no se
  afirma que Live sea más rápido que el dictado por fragmentos hasta compararlos con estas líneas.
- Pruebas: `LiveDictationStreamTest` (JVM, tiempo virtual y servidor falso): una conexión para varias frases, parcial
  que se reemplaza, corte y reconexión, final tardío ignorado, clave rechazada, rotación, y con el controlador:
  texto de Live sin llamar a la cadena, frase perdida recuperada en su lugar, «Dictado incompleto» y cierre.
- Pendiente en el teléfono: un dictado de varios minutos con pausas largas (que el servidor no cierre la sesión
  ociosa antes de los 120 s), cambio de red a mitad de dictado y la latencia real comparada con el dictado por
  fragmentos.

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
  falla de Live se registra ahí aunque después otro motor transcriba. «Probar Gemini Transcribe Live 1» manda una frase
  de muestra al modelo real y, si responde, lo marca verificado ([CENTRO-DE-SALUD.md](CENTRO-DE-SALUD.md)).
- Contadores diarios: definitivas, vacías, desconexiones y cuotas de Live, y grabaciones que pasaron de Live a la
  cadena (frecuencia de respaldo). Desde 1.72.0 también se cuentan cortes adelantados, esperas alargadas y
  preinterpretaciones usadas y descartadas. Las demoras de finalización («tiempo agotado») siguen en `LiveStats` y en
  el Centro de salud. Los p50/p95 de «Live · fin del habla a texto definitivo» y de cada motor son los de
  `VoiceLatencyStore`: no se agregó ninguna métrica paralela.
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
- 1.72.0 (JVM): `GeminiLiveTranscriberTest` (ventana quieta, cola de un corte manual), `TextEndpointingTest`,
  `LocalPreinterpretationTest`, `GeminiVocabularyTest` (lista de Live) y `LiveVoiceBenchmarkTest`. Cada regla se
  verificó reintroduciendo el bug (`docs/TESTING.md`): sin ventana quieta, corte sin oración cerrada, texto viejo que
  cubre voz nueva, sin alargar, preinterpretación sin validez y preinterpretación que no se consume. Todos fueron
  detectados.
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
   Desde 1.72.0: cuánto tarda en llegar el texto de la cola tras un corte manual (la ventana quieta es de 900 ms).
8. 1.72.0: cuánto tarda Live en hacer definitivo el texto tras la última voz (el benchmark supone de 300 a 700 ms; a
   700 ms el corte adelantado casi no gana nada) y si puntúa solo al final de la oración. Si puntuara a mitad de frase,
   el peor caso del benchmark corta pausas de 600 ms. Mirar «Live: cortes adelantados» frente a las correcciones con
   «No, …» y los reintentos.
9. 1.72.0: el tiempo hasta `setupComplete` con la lista de 500 términos frente a la de 1000 (p50/p95 de «Live ·
   conexión» antes y después de actualizar) y si se reconocen igual los nombres de apps que quedaron afuera.
5. Que con ruido de fondo y corte manual el texto en pantalla sea el que se ejecuta, sin pasar por Transcribe 1.
6. El comportamiento con `goAway` y con cortes de red al cambiar de wifi a datos.
7. Los textos parciales en la pill e Insto Main con TalkBack (región viva educada).
