# Transcripción con Gemini Transcribe 1

Desde esta versión el panel transcribe primero con **Gemini Transcribe 1** (`gemini-transcribe-1`), con la misma
clave de Gemini que ya usa la interpretación. Si Gemini no está configurado, falla o tarda demasiado, la **misma
grabación** pasa a **Groq Whisper**, y después, como siempre, al reconocimiento local (Vosk) si está activado e
instalado. Groq no cambia: mismo pedido, modelo, idioma, vocabulario y circuito que antes.

Ajuste: **Voz e IA → Transcripción → Motor de transcripción**:

| Opción | Cadena |
| --- | --- |
| Gemini Live + Transcribe (predeterminado) | Micrófono: Live; si falla, la grabación sigue la cadena de la fila siguiente |
| Gemini Transcribe 1 | Gemini → Groq → local (si «si falla» está activo y el modelo instalado) |
| Groq Whisper | Groq → local: exactamente lo de antes |
| Local | Solo el teléfono. Nunca se sube el audio, ni siquiera si falta el modelo |

## API verificada (Gemini Developer API)

Verificado el 11/12/2026 en la documentación oficial (aistudio.google.com/docs/transcribe, /docs/models,
/docs/pricing, /docs/rate-limits, /api-reference/interactions-api; ai.google.dev redirige ahí):

- **Modelo**: `gemini-transcribe-1` (transcripción de audio grabado). No es `gemini-transcribe-live-1` (streaming),
  que no se implementa todavía.
- **Pedido**: `POST https://generativelanguage.googleapis.com/v1beta/interactions` (`interactions.create`), clave en
  `x-goog-api-key`. Cuerpo: `model`, `input: [{"type":"audio","data":<base64>,"mime_type":"audio/m4a"}]` y
  `generation_config.transcription_config` con `mode: {"type":"verbatim"}` (transcripción literal, el predeterminado),
  `language_codes` (`["es","en"]`; vacío = detección automática y alternancia) y `custom_vocabulary` (hasta 1000).
- **Respuesta**: el texto está en `steps[].content[].text` del paso `model_output`; `status` tiene que ser
  `completed`. No trae confianza por tramo.
- **Formatos**: la lista de Transcribe 1 incluye `audio/m4a` y `audio/aac` (no `audio/mp4`). La grabación del panel es
  AAC en contenedor MPEG-4, por eso se declara `audio/m4a`.
- **Nivel gratuito**: disponible, sin cargo, con 30 pedidos por minuto, 100 000 tokens por minuto y **300 pedidos por
  día** por proyecto. En el nivel gratuito Google **puede usar el contenido para mejorar sus productos** (se avisa en
  el ajuste). Pago: USD 1,25 por millón de tokens de audio. No se habilita nada pago desde Insto.

Lo que **no** se pudo confirmar y queda a prueba en un teléfono con una clave real: el límite exacto de audio inline
para este modelo (la documentación general dice 20 MB por pedido; Insto manda hasta 14 MB de audio, una grabación del
panel pesa cientos de KB), los códigos de error específicos (se tratan como los de las otras APIs de Google: 400
`API_KEY_INVALID` → clave, `FAILED_PRECONDITION` → no disponible, 404 → modelo no accesible, 429 → cuota) y si una
interacción puede devolverse sin terminar (`in_progress`: se toma como respuesta inválida y sigue Groq). Desde este
entorno no hay clave de Gemini, así que **no se verificó que la clave de la persona tenga acceso al modelo**: si no lo
tiene, el Centro de salud lo muestra en «Transcripción · Gemini Transcribe 1» y Groq transcribe mientras tanto.

## Cadena y robustez

`FallbackAudioTranscriber` dejó de ser «Groq + Vosk» y ahora recorre una lista de `RemoteTranscriptionProvider`
(fuente, transcriptor, circuito propio, huella de la clave, configurado o no). Lo de antes se conserva: con un único
proveedor y sin modelo local es exactamente ese proveedor.

- **Un circuito, una cuota y unos diagnósticos por proveedor.** `TranscriptionCircuitBreaker.gemini` es aparte del de
  Groq: una cuota de Gemini nunca pausa a Groq. Una clave rechazada lo abre hasta que cambie la clave; un modelo no
  accesible, 10 minutos; un 429 respeta `Retry-After` o `RetryInfo.retryDelay`, y la cuota diaria del nivel gratuito
  pausa Gemini una hora.
- **Respaldo automático** ante red, timeout, 5xx, cuota, clave, modelo no disponible, respuesta inválida o un pedido
  que Gemini rechaza (otra API puede aceptarlo). Sin clave de Gemini, se saltea sin llamar ni contar una falla.
- **Sin conexión**, con el modelo local listo, va directo a Vosk; sin él, solo se intenta Groq una vez, como antes.
- **Presupuesto global** (`TranscriptionFallbackPolicy.chainBudgetMillis`): con el modelo local listo, Gemini + Groq
  juntos tardan como mucho 1,5 veces lo que antes tenía Groq solo (≈16 s para 5 s de audio), y Gemini nunca más de su
  parte (`primaryBudgetMillis`, ≈6,5 s para 5 s de audio). Sin modelo local, toda la cadena cabe en el límite de una
  sola subida (≈59 s). Las esperas no se suman proveedor tras proveedor.
- **Nunca en paralelo, nunca dos veces**: un proveedor por vez, la misma grabación, a lo sumo una llamada por
  proveedor y por pedido. La cancelación corta la llamada en curso y no arranca la siguiente.
- **Una respuesta vacía de Gemini es dudosa**, no una falla: no se le pregunta a Whisper (que tiende a inventar texto
  en el silencio), el audio queda para reintentar o descartar y no se ejecuta nada.
- **Transcripción anticipada**: va al primer proveedor que se llamaría ahora (Gemini si está configurado y su circuito
  cerrado; si no, Groq). Nunca al teléfono ni con «Local» elegido.
- **Segunda escucha de música**: con Gemini elegido, va a Gemini con los nombres posibles como `custom_vocabulary`; si
  Gemini falla por algo técnico sigue Groq, como en 1.57.0.

## Vocabulario

`VocabularyHintProvider` arma, en la misma pasada, el prompt de Whisper (sin cambios: 600 caracteres y 12 nombres
musicales) y la lista de Gemini (`VocabularyHints.geminiVocabulary`): las mismas fuentes y el mismo orden (palabras
fijas, diccionario personal, música, rutinas, lugares, frases aprendidas, apps y, si se permite, contactos), hasta
1000 términos y 200 nombres musicales (alias confirmados primero, después los artistas más escuchados). Se descartan
términos con cinco o más dígitos y de más de 80 caracteres. El mismo interruptor «Enviar vocabulario con el audio»
vale para los dos.

## Diagnósticos y Centro de salud

- Chequeo nuevo **«Transcripción · Gemini Transcribe 1»** (`ai.transcription_gemini`); el de Groq sigue siendo
  `ai.transcription`. Cada falla se registra en el chequeo de su proveedor, aunque después otro haya transcripto.
  «Probar Gemini Transcribe 1» manda una frase de muestra al modelo real y, si responde, lo marca verificado
  ([CENTRO-DE-SALUD.md](CENTRO-DE-SALUD.md)).
- **Ajustes → Transcripción** muestra la conexión, la disponibilidad de cada motor (clave, circuito en pausa, modelo
  local) y, en «Calidad y latencia», por proveedor: textos, fallas, salteos, porcentaje de éxito, latencia media, el
  último proveedor usado y el motivo del último respaldo.
- Contadores diarios nuevos: respuestas, vacías y errores de Gemini, «Groq tras una falla de Gemini» y transcripciones
  locales por elección.
- Nunca se registran la clave, el audio, el vocabulario ni el texto.

## Gemini Transcribe Live 1

Implementado: ver [`TRANSCRIPCION-GEMINI-LIVE.md`](TRANSCRIPCION-GEMINI-LIVE.md). Con «Gemini Live + Transcribe» (el
nuevo predeterminado) el micrófono del panel transmite a Live mientras la persona habla; la grabación AAC se sigue
guardando y, si Live falla, pasa por esta misma cadena. Los archivos (reintentos, audios compartidos, segunda escucha
de música) usan siempre Gemini Transcribe 1. Quien eligió «Gemini Transcribe 1» lo conserva.
