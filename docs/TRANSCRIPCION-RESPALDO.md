# Transcripción de respaldo (Vosk cuando Groq falla)

> Desde Gemini Transcribe 1 el motor principal es Gemini y Groq pasó a ser el primer respaldo remoto: ver
> [TRANSCRIPCION-GEMINI.md](TRANSCRIPCION-GEMINI.md). Lo que sigue describe el último tramo de la cadena (el local),
> que no cambió.

Groq Whisper sigue siendo el único camino habitual. Solo cuando Groq o Internet fallan, Insto transcribe **el mismo
audio** en el teléfono con el modelo de Vosk que ya usa «Callar alarma con la voz», y el texto entra al pipeline
normal de interpretación. Con Groq disponible, Insto se comporta como antes y Vosk ni se carga. No es un modo
offline-first: no reemplaza a Groq ni compite con él.

Ajuste: **Voz e IA → Transcripción → Transcripción de respaldo → «Usar reconocimiento local si Groq falla»**
(activado por defecto). Sin el modelo descargado no hace nada.

## Arquitectura

```
MainViewModel.sendFloatingAudio
  └─ FallbackAudioTranscriber (speech/)
       ├─ apagado o sin modelo ─────────────► GroqTranscriber, idéntico a antes (mismos plazos y errores)
       ├─ sin red ──────────────────────────► LocalTranscriber (Groq no se llama)
       ├─ red todavía sin validar ──────────► cadena remota, 4 s en total; después LocalTranscriber
       ├─ circuito de transcripción abierto ► LocalTranscriber (Groq no se llama)
       └─ GroqTranscriber con presupuesto acotado
            ├─ OK ─────────────────────────► texto de Groq; el circuito se cierra
            └─ falla elegible ─────────────► LocalTranscriber con el mismo archivo
  └─ routeFloatingRequest (el mismo de siempre)
       └─ GeminiCoordinator(online = !offlinePipeline): sin Internet saltea Decisions, extracción, Groq chat y
          el resolvedor de accesos directos
```

- **`FallbackAudioTranscriber`** implementa `AudioTranscriber` y agrega `transcribeDetailed`, que devuelve una
  `Transcription` con la fuente (`GROQ`/`LOCAL`), la confianza local, el motivo del respaldo y las duraciones. El
  booleano `offlineDiagnostic` del ViewModel desapareció: ahora decide la fuente.
- **`TranscriptionFallbackPolicy`** es la tabla de decisión (pura). **`TranscriptionCircuitBreaker`** es el
  circuito del endpoint de transcripción, sobre el mismo núcleo (`ProviderCircuit`) que ahora usa
  `DecisionsCircuitBreaker`.
- **`VoskLocalTranscriber`** reemplaza a `HealthSpeechRecognition` (eliminado): una sola pasada de vocabulario
  abierto, sin gramática cerrada.
- **`LocalSpeechModel` / `SharedModel`**: una sola instancia del modelo en memoria para la alarma, el respaldo y el
  Centro de salud, con conteo de usos.
- **`LocalTranscriptionPolicy`**: cuándo un comando con texto local se ejecuta y cuándo pide confirmación.

## Cuándo hay respaldo

| Falla de Groq | ¿Vosk? | Circuito |
| --- | --- | --- |
| Sin red (`NetworkAccess.NONE`) | sí, sin llamar a Groq | no se toca |
| Red sin validar (`NetworkAccess.UNVALIDATED`, incluye Wi-Fi sin salida): vence o falla la red | sí, después de probar la cadena remota 4 s en total | no se toca |
| Tiempo agotado sobre una conexión reutilizada, sin ningún encabezado (`STALE_CONNECTION`) | sí, después de los demás proveedores | no cuenta |
| Circuito abierto | sí, sin llamar a Groq | — |
| Timeout (presupuesto acotado o `408`) | sí | cuenta como falla |
| Red / DNS / transporte | sí | cuenta como falla |
| `429` | sí | se abre por `Retry-After` o 60 s |
| Clave ausente, inválida o rechazada (`401`/`403`) | sí | queda abierto hasta que cambie la clave |
| `5xx` | sí | cuenta como falla |
| Respuesta inválida, sin campo `text` o demasiado grande | sí | cuenta como falla |
| `404`/`405`/`501` | sí | se abre 30 s |
| Transcripción dudosa (todos los segmentos dudosos) o `text` vacío (no oyó habla; desde la auditoría 2026-12, igual que Gemini Transcribe 1) | **no**: Groq funcionó; el audio se conserva como antes | cuenta como éxito |
| Audio vacío, ilegible o de más de 24 MB | **no** | no se toca |
| Otro `4xx` (`400`, `413`, `422`…) | **no**: el respaldo no lo arreglaría | no se toca |
| Cancelación (no timeout), generación invalidada, sesión cerrada | **no** | se libera el sondeo |

`TranscriptionException` lleva el `ProviderHttp.FailureKind` de origen (interno), el `Retry-After` y si el audio fue
rechazado: el orquestador decide sin leer mensajes. Los mensajes al usuario son los de siempre.

**Fallan ambos.** Se lanza el error de Groq (o, si Groq no se llamó, uno equivalente que repite lo último que dijo
Groq, por ejemplo que falta la clave) con el motivo local adjunto. Con red, el audio va a Instinct como hoy. Sin red
(y con el respaldo activo) el audio **no** se manda por WhatsApp: queda en el panel con el mensaje del reconocedor
local o «Sin conexión a Internet. El audio se conserva para reintentar.».

## Presupuesto de Groq

Sin Vosk listo, Groq tiene el límite de siempre (~59 s para la subida completa). Con Vosk listo,
`remoteBudgetMillis = 8 s + 0,5 s por segundo de audio` (estimado por el tamaño del AAC a 64 kbit/s), nunca más que
el límite habitual: una orden de 5 s espera como mucho 10,5 s antes del respaldo.

**No medido.** En esta sesión no había clave de Groq ni teléfono: no se midió cuánto tarda Groq en un audio normal.
El piso de 8 s es una estimación conservadora para que una respuesta lenta pero válida de Groq no se corte; hay que
medirlo con el Centro de salud (ver protocolo) y ajustar `TranscriptionFallbackPolicy.FLOOR_MILLIS` si hace falta.

### Red sin validar (1.113.1)

Android valida cada red con una comprobación propia, que puede tardar o fallar aunque haya Internet. Antes Insto la
trataba como «sin red» y transcribía en el teléfono. Ahora hay tres casos (`NetworkAccess`):

- **Sin red:** directo al reconocimiento local.
- **Con red, sin validar:** prueba la cadena remota con `UNVALIDATED_MILLIS` (4 s) para todos los proveedores juntos,
  repartidos en partes iguales, y después el local con la misma grabación. Lo que ya gastó Live sale de esos 4 s. Un
  tiempo agotado o una falla de red en este caso no suspende al proveedor. La transcripción anticipada no se sube.
- **Validada:** como siempre.

Gemini Live se conecta también en una red sin validar. Sin modelo local no hay plazo corto, porque no hay a quién
pasarle el audio. «Solo local» no llama a nadie en ningún caso.

## Circuito de transcripción

En memoria, sin temporizadores ni sondeos: cuando está abierto se va directo a Vosk, y el próximo pedido real
después de la ventana es el único sondeo (half-open). Un éxito de Groq lo cierra.

- Dos fallas seguidas de red, timeout, servidor o respuesta inválida lo abren 30 s; un sondeo fallido lo reabre.
- `429` lo abre por el `Retry-After` (segundos o fecha HTTP; solo se lee en `429` y `503`, tope 15 min) o 60 s.
- Clave rechazada o ausente: abierto hasta que cambie la clave (se compara un hash en memoria, nunca la clave).
- Es de todo el proceso (`TranscriptionCircuitBreaker.shared`): el panel se recrea en cada apertura.
- Solo afecta a `audio/transcriptions`. El chat de Groq, Decisions, la extracción y el resto siguen con sus
  propios circuitos.
- La transcripción anticipada nunca usa Vosk ni alimenta el circuito; si Groq se saltearía, la copia ni se sube.

## Reconocedor local

- Decodifica el AAC del panel a PCM 16 kHz mono con `MediaExtractor`/`MediaCodec` (el `decodePcm` de antes, con
  límites parametrizados en `PcmLimits`): hasta **30 s** de audio y un plazo de decodificación de 4 s + 0,6 s por
  segundo de audio. Antes eran 12 s / 3 s, pensados para frases de diagnóstico. Valores estimados, no medidos.
- Si el audio excede el límite no falla en silencio: «El audio es demasiado largo para el reconocimiento local
  (máximo 30 s). Se conserva para reintentar con Groq.».
- Devuelve el texto y la confianza por palabra (`setWords(true)`): mínima y media. Descarta `[unk]`.
- Codec, recognizer, extractor y el uso del modelo se liberan en todos los caminos, cancelación incluida. Nunca hay
  una segunda pasada local del mismo audio.
- Las frases de diagnóstico ya no necesitan gramática: las resuelve `LocalIntentRegistry` por texto
  (`LocalTranscriptionPolicyTest.diagnosticPhrasesAreStillResolvedFromTextAlone`).

## Modelo único y concurrencia

Una sola instalación (`filesDir/vosk`, `AlarmVoiceModel`) y una sola instancia en memoria (`LocalSpeechModel`,
sobre `SharedModel`):

- Cada uso toma un *lease*. El modelo se cierra solo cuando no hay leases, ni una precarga fijada por una alarma,
  ni una carga en curso con alguien esperando: nunca bajo un `Recognizer`. Una alarma que termina mientras se
  transcribe no cierra el modelo; la transcripción tampoco lo cierra bajo la alarma.
- Se carga solo cuando se necesita, una vez a la vez, fuera del lock. El tiempo de carga se mide
  (`lastLoadMillis`, etapa «Carga del modelo local»).
- Después de una transcripción se mantiene **30 s** (cierre diferido con una tarea en un executor del proceso; no
  hay servicio ni WorkManager), para comandos seguidos. `onTrimMemory` (salvo `UI_HIDDEN`) y cerrar el asistente lo
  liberan enseguida si nadie lo usa. **No medido**: no se midió el tiempo real de carga en el Moto g; si resulta
  bajo, la ventana se puede acortar.
- La prueba «Probar carga de Vosk» del Centro de salud usa la misma instancia.
- **Borrar el modelo** está deshabilitado mientras alguna función habilitada lo necesita, y dice cuál
  («Callar alarma con la voz», «Transcripción de respaldo»). Antes, borrarlo desactivaba la alarma.
- Los problemas ya corregidos se mantienen: la liberación pedida durante una carga cierra el modelo cargado si nadie
  lo espera; un cierre no corre dos veces; la carga no bloquea el hilo principal.
- La descarga es siempre manual, desde ajustes, con `AlarmVoiceModel.download` (tamaño y SHA-256 verificados).

## Pipeline sin Internet

La transcripción local entra al mismo `routeFloatingRequest`. Si es local **y** no hay red
(`offlinePipeline`; una red sin validar no cuenta como sin red desde 1.113.1):

- `GeminiCoordinator` saltea Decisions, extracción, Groq chat, la verificación y el resolvedor de accesos directos;
  resuelve solo lo local (parser, frases y estructuras aprendidas, contexto operativo).
- La búsqueda en ChatGPT y el clima del SMN responden «Para eso hace falta Internet».
- Lo que no se resuelve en el teléfono: «Para eso hace falta Internet. El audio se conserva para reintentar.», el
  audio queda y **no** se ejecuta `dispatchFloatingAudio` ni `dispatchFloatingTextQuery`.
- Con Internet pero Groq Whisper caído, todo lo remoto de interpretación sigue igual, y lo que va a Instinct se
  manda como hoy.
- Omniremote (red local) y las acciones del teléfono no cambian. Un texto escrito a mano nunca es «local».
- `pendingTranscript` sigue evitando re-transcribir al reintentar; un reintento del mismo texto local conserva su
  confianza. El `ActionExecutionLedger` existente evita ejecutar dos veces.

## Baja confianza

No hay un umbral global que rechace (con vocabulario abierto rechazaría casi todo pedido con nombres). Con texto
local (`LocalTranscriptionPolicy`):

- **Sensible** (mensajes, llamadas, compartir, archivos, cambios de calendario, rutinas, accesos directos,
  capacidades de Instinct, capturas, descartar notificaciones, guardar lugares): siempre pide confirmación.
- **Con parámetros** (temporizador, alarma, volumen exacto, modos temporales, apps, búsquedas, navegación): pide
  confirmación si alguna palabra tiene confianza < 0,55 o la media es < 0,75.
- **Simple** (linterna, subir volumen, multimedia, cronómetro, batería…): se ejecuta; solo pide confirmación si la
  media es < 0,5.

La confirmación muestra «Reconocimiento local, sin Groq. Entendí «…». ‹resumen›. Confirmá si es correcto, o editá o
reintentá el pedido.», con el audio conservado (AUDIO_READY o TYPING). Al confirmar se ejecuta con las
confirmaciones propias del comando (un WhatsApp sigue mostrando destinatario y texto). Los planes y aclaraciones ya
pedían confirmación. **Umbrales no medidos con voz real**: ajustarlos con el protocolo.

## Ajustes, backup y salud

- Interruptor en el DataStore del asistente (`local_transcription_fallback`, default `true`), en el backup de
  configuración del asistente. El modelo (`vosk`) sigue excluido de todos los backups.
- Estado del modelo: Instalado / No instalado / Dañado (`isInstalled` sin `hasRequiredFiles`).
- «Probar reconocimiento local»: graba con la captura del panel (`FloatingVoiceCapture`), muestra el texto y la
  confianza media, y borra el audio. No guarda ni envía nada.
- La pill muestra «Reconocimiento local…» mientras transcribe Vosk.
- Centro de salud: el check `voice.vosk_diagnostics` pasa a `voice.local_transcription` («Transcripción local de
  respaldo»); la evidencia guardada con el id viejo se lee con el nuevo. `ai.transcription` sigue registrando las
  fallas de Groq aunque Vosk salve el pedido.
- Latencia de voz: «Transcripción» queda solo para Groq; nuevas etapas «Transcripción local», «Intento fallido de
  Groq» y «Carga del modelo local». La etapa «Respaldo (Groq)» sigue siendo la de interpretación.
- Contadores (solo cuentas): transcripciones locales, motivo del respaldo (sin Internet, circuito, timeout, red,
  cuota, clave, servidor, no disponible, respuesta), reconocimientos sin texto, audios demasiado largos, pedidos
  locales resueltos en el teléfono, que necesitaban Internet, que pidieron confirmación, acciones ejecutadas y
  aperturas del circuito. Las transcripciones de Groq se ven en `ai.transcription`.
- Nunca se guarda audio, texto transcripto ni datos personales.

## Riesgos y límites

- Precisión del modelo chico con nombres propios, números, horarios y ruido: limitada; por eso las confirmaciones.
- Sin mediciones en teléfono de: latencia de Groq, carga del modelo, decodificación de 30 s, consumo. Los valores
  de presupuesto, ventana y umbrales son estimaciones.
- Con el interruptor apagado ya no existe el reconocimiento local para diagnóstico sin red (antes iba aparte, con
  gramática cerrada): todo el reconocimiento local depende de este interruptor.

## Protocolo de pruebas manuales (Android 15 y 16; referencia: Moto g con Android 16)

Preparación: APK debug instalado, clave de Groq válida, contacto de Instinct, modelo descargado desde **Voz e IA →
Transcripción → Transcripción de respaldo**, interruptor activado. Antes de cada bloque, anotar en el Centro de
salud la latencia de voz y los contadores del día.

1. **Groq disponible (control).** Diez comandos habituales («poné un temporizador de 5 minutos», «prendé la
   linterna», «subí el volumen», «abrí Spotify», una consulta a Instinct). Esperado: igual que antes; la pill nunca
   dice «Reconocimiento local»; «Transcripciones con reconocimiento local» no sube; «Transcripción local» sin
   muestras.
2. **Modo avión.** «Prendé la linterna», «iniciá el cronómetro», «poné el volumen al 30». Esperado: «Reconocimiento
   local…», se ejecutan (el del volumen puede pedir confirmación); contador «sin Internet». «Contame un chiste»:
   «Para eso hace falta Internet», audio conservado, nada en WhatsApp. Al volver la red, reintentar: va a Instinct.
3. **Wi-Fi sin salida** (router sin Internet o portal cautivo). Desde 1.113.1 prueba la
   cadena remota hasta 4 s y después transcribe en el teléfono. El audio se conserva.
4. **Clave de Groq inválida** (cambiarla por una incorrecta). Primer comando: Groq rechaza, Vosk transcribe,
   contador «clave»; los siguientes van directo a Vosk («circuito abierto»). Corregir la clave: el siguiente vuelve
   a Groq. Decisions y la extracción (si Gemini está activo) siguen funcionando.
5. **Nombres propios.** «Mandale un WhatsApp a ‹contacto› que llego tarde», «llamá a ‹contacto›» en modo avión.
   Esperado: siempre confirmación con el texto reconocido; luego la confirmación propia de WhatsApp.
6. **Números y horarios.** «Poné una alarma a las 7 y media», «temporizador de 12 minutos», «volumen al 80»
   en modo avión. Anotar cuántos piden confirmación y si el valor reconocido es correcto.
7. **Ruido ambiental.** Repetir 2 con música o TV de fondo. Anotar aciertos y confirmaciones.
8. **Comandos seguidos.** Tres comandos en menos de 30 s en modo avión. Esperado: «Carga del modelo local» solo en
   el primero (el modelo queda 30 s).
9. **Alarma sonando a la vez.** Con «Callar alarma con la voz» activa, poner una alarma de prueba y, mientras
   suena, dar un comando por la pill en modo avión. Esperado: ninguna de las dos funciones falla ni cierra el
   modelo de la otra; la palabra para apagar sigue funcionando.
10. **Audio largo.** Hablar más de 30 s en modo avión: mensaje de audio demasiado largo, audio conservado.
11. **Interruptor apagado.** Repetir 2: comportamiento anterior (el audio se manda a Instinct por WhatsApp).
12. **Borrar modelo.** Con el interruptor activo, «Borrar el modelo» está deshabilitado y dice qué lo usa.
13. **Medición.** En el Centro de salud → Latencia de voz: comparar p50/p95 de «Transcripción» (Groq) con
    «Transcripción local», «Intento fallido de Groq» y «Carga del modelo local». Con esos datos, revisar el piso de
    8 s, la ventana de 30 s y los límites de 30 s / plazo de decodificación.
