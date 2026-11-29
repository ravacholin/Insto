# Voz adaptativa y texto de otras apps

Insto 1.10.0 (código 17), integrado sobre main `196685e` / PR #16. Incluye la base 1.9.0 / PR #15 (`9fcc034`) y conserva disponibilidad local, Gemini Decisions, catálogo nativo, borradores revisables y envío a Instinct.

## Grabación

Desde la versión siguiente a 1.12.0 la política de fin de habla es adaptativa y está documentada, con sus mediciones, en [VOICE-CAPTURE.md](VOICE-CAPTURE.md). En resumen: la grabación empieza con 160 ms de voz confirmada (no con un cuadro suelto), conserva 500 ms previos, y cierra tras 1100 ms de silencio si el tramo dura menos de 4 s, 1600 ms entre 4 y 12 s y 2400 ms desde 12 s; si la persona ya hizo una pausa de 600 ms o más y siguió hablando, la siguiente pausa tolera esa duración más 400 ms, hasta 2 s. La escucha inicial conserva 4 s; el botón de envío permite cerrar antes. Se mantienen la grabación original, reintento sin repetir transcripción y cancelación de resultados obsoletos.

Sigue siendo una heurística acústica, no una clasificación semántica de orden/dictado. Una vacilación de 900 ms o más en medio de una orden breve todavía puede cerrarla; hay que validar los umbrales con hablantes y ruido reales en teléfonos.

### Transcribir mientras hablás

Se evaluó el flujo actual: `AudioRecord → WebRTC VAD → AacAudioWriter → M4A finalizado → Groq /audio/transcriptions → Decisions`. La frontera `AudioTranscriber` recibe un archivo. No hay un transporte de transcripción incremental y el M4A en escritura todavía no es un archivo finalizado. Abrir Android SpeechRecognizer simultáneamente competiría por el mismo micrófono. No se habilitó streaming ni se suben fragmentos parciales. Para una siguiente iteración: un único dueño del audio, cuadros PCM hacia un transcriptor incremental, hipótesis parciales solo para UI y texto final validado antes de ejecutar. Medir primero qué etapa domina en teléfono.

## Usar contenido como contexto

1. Seleccioná texto en otra app y elegí **Insto** en el menú de selección, o usá **Compartir → Insto** para contenido de texto.
2. El flotante muestra “Texto seleccionado/compartido” y una vista previa. Podés quitarlo y seguir con otro pedido.
3. Decí o escribí “Resumime esto”, “Traducilo al inglés” o “Agendá la fecha que aparece acá”. Recibir contenido por sí solo no envía consultas ni ejecuta acciones.
4. Resúmenes y traducciones se envían al contacto de Instinct con la instrucción y referencia en campos separados. Los pedidos por voz que llevan contexto usan el envío de texto, para incluir la referencia completa. Sin contexto se conserva el envío del audio original.
5. Con Gemini habilitado, las fechas se extraen usando el texto y se muestran en un plan para revisar/confirmar. Si faltan datos se conserva el borrador; sin Gemini, sigue disponible la aclaración local de los datos del evento.

De lo compartido se leen solo los extras de texto de `ACTION_PROCESS_TEXT` y `ACTION_SEND`. No se lee el portapapeles, no se descarga el destino de una URL ni se extraen PDF/Word. Compartir solo un enlace aporta ese enlace; seleccioná el texto de la página si querés resumir su contenido. No requiere permisos nuevos.

Desde 1.30.0, al abrir Insto como asistente del sistema el panel también puede leer el **texto** de la pantalla que había debajo (nunca imágenes ni Accesibilidad), si Android lo permite y el interruptor «Mirar la pantalla al abrir Insto» está activo. Ese contexto no reemplaza al compartido: se muestra en su propia tarjeta y solo se usa cuando el pedido lo señala. Ver [SCREEN-CONTEXT.md](SCREEN-CONTEXT.md). Desde 1.31.0, «resumime esto» o «traducilo» sobre la pantalla se responden en el propio panel con Groq; a Instinct solo va si el pedido lo nombra («mandale esto a Instinct»).

El límite es 10000 caracteres. Se rechaza el exceso sin truncar ni perder fechas al final. Gemini también aplica su límite existente de 16000 caracteres al JSON completo. El contexto queda en memoria durante el flotante, sobrevive rotaciones y reintentos, se reemplaza al recibir otro texto y se borra al cerrar. Un reemplazo o eliminación invalida decisiones y planes todavía sin confirmar. Una secuencia ya confirmada debe terminar o cancelarse antes de cambiar el contexto.

## Medir en teléfono

Usar una compilación debug y un teléfono con depuración USB, Groq y Gemini configurados. La pantalla muestra los tiempos y Logcat publica solo números bajo `InstoVoiceLatency`; nunca texto, audio ni claves.

```sh
python3 scripts/measure-voice-latency.py --samples 20 --output /tmp/insto-cortos.csv
# Para elegir un teléfono: --serial SERIAL
```

Ejecutar por separado órdenes cortas, intervenciones de 4–12 s y dictados de más de 12 s. Incluir pausas naturales, voz baja, ventilador/ruido y Bluetooth; mantener dispositivo, red y proveedores constantes al comparar. Guardar porcentaje de cierres prematuros además de p50/p95.

- `endpoint_ms`: última voz detectada → inicio de envío automático/manual; incluye silencio y polling del flotante.
- `finalization_ms`: cierre del micrófono y del M4A.
- `transcription_ms`: llamada a Groq, sin repetirla al reintentar una decisión.
- `interpretation_ms`: interpretación/enrutamiento, incluyendo preparación o ejecución local síncrona.
- `total_ms`: suma de las etapas disponibles. No mide la respuesta final de Instinct en WhatsApp ni el final de una acción Android asíncrona. Las mediciones guardadas al reintentar conservan los tiempos de captura/transcripción ya completados.

No hay teléfono conectado en este entorno. Los umbrales están cubiertos por pruebas de política, pero todavía no hay medición física ni garantía de mejora extremo a extremo.

## Verificación inicial sobre PR #15 (2026-11-17)

- `python3 scripts/test-phone-core.py`: JUnit informa 167 casos sin fallos; 166 aprobados y la evaluación real opt-in de Gemini omitida por no estar habilitada. Incluye política adaptativa, serialización del contexto y regresión de acciones registradas con referencia adjunta.
- `assembleDebug compileDebugUnitTestKotlin`: BUILD SUCCESSFUL. Compilan también las pruebas de intents, actividad/rotación, reemplazo, cancelación, consultas contextuales de voz y tiempos. Compilarlas no demuestra su ejecución.
- `testDebugUnitTest`: ejecución bloqueada antes de iniciar los casos por HTTP 403 al descargar `org.robolectric:nativeruntime-dist-compat:1.0.18` desde el mirror de Maven. No se modificaron dependencias del proyecto para ocultarlo.
- Colector de mediciones: ayuda/sintaxis verificadas; simulación de ADB con dos registros verificó descarte de histórico y CSV/percentiles. Es una prueba del recolector, no una medición de rendimiento.
- APK local: `app/build/outputs/apk/debug/app-debug.apk`, 18941441 bytes, SHA-256 `8a42b75b08e6132d0ec7651547ee647a622293a31e999191dad3b58a7f599d8c`; firma v2 y alineación ZIP/16 KiB verificadas. Usa una clave debug local nueva: no tiene la firma del APK 1.9.0 publicado; no se garantiza instalarlo como actualización sobre ese APK.
- Revisión independiente: corregidos el bloqueo de acciones registradas al adjuntar contexto, el adjunto anterior conservado al recibir nueva referencia y el texto obsoleto que anunciaba 3 segundos de silencio.
- Pendiente: ejecución de Robolectric en un entorno con acceso a esas dependencias y validación en teléfono de micrófono, proveedores reales, menú Compartir/selección y entrega en WhatsApp. ADB no detectó dispositivos conectados.

## Integración con PR #16 y entrega

La rama se actualizó sobre `196685e66560799b2f3c3bdff29fcfd606b44553` antes de publicar. Se conserva el camino rápido de comandos completos y la derivación a Instinct cuando Gemini falla. La aclaración de una fecha con texto de referencia puede usar extracción de Gemini; sin referencia o sin Gemini habilitado se mantiene la aclaración local inmediata. La prueba de calendario contextual falló tras incorporar main y volvió a pasar al integrar ambos caminos.

La entrega actualizada y el APK de Drive se describen en [Insto 1.10.0](releases/Insto-1.10.0-voz-contexto-debug.md). Los tiempos aún requieren validación física.

## Corrección de los fallos detectados por CI

Las regresiones Android revelaron tres problemas de aislamiento de las pruebas:

- El proveedor anónimo del caso de adjuntos no tenía contexto Android adjunto. Se reemplazó por el FileProvider real del manifest y se verifican URI/nombre antes de quitar el adjunto al recibir contexto.
- FileProvider conserva raíces por autoridad, mientras Robolectric cambia de directorio temporal en cada caso. Las pruebas de audio adjuntan ahora el proveedor por prueba.
- AndroidX 2.8.7 conserva la primera Application en `AndroidViewModelFactory._instance`, incluso al pedir una fábrica con otra Application. Esto se reprodujo directamente con la dependencia fijada y explica el HANDOFF registrado desde un contexto anterior. Los tests de actividad restablecen esa fábrica antes y después de cada caso. Una regresión dedicada reproduce la retención y verifica el cambio de Application después del reset.

La prueba de ciclo de vida exige identidad entre la Application del test y la del ViewModel, un único lanzamiento al componente exacto del Reloj y la finalización pendiente; detiene el flotante antes del siguiente frame y verifica cierre y consumo único, sin otro lanzamiento. Se restauran las aserciones de intents; no se usan recorders alternativos ni un ejecutor simulado. La actividad también tolera defensivamente un intent de inicio ausente.

CI imprime las trazas completas de XML si falla un caso. No se deshabilitaron pruebas ni comprobaciones del workflow. La verificación final se muestra en los checks del PR.

### Conexiones de Groq y Gemini

En debug, `InstoVoiceLatency` emite una muestra por conexión adquirida con la suma
de DNS y TLS, en milisegundos. Si el pool reutiliza una conexión, el tiempo suele
ser cero. El script de latencia exporta las muestras por proveedor y el total de
las etapas. Corré una tanda por versión con el mismo teléfono y red, y evitá
usar la pantalla de IA mientras medís para que sus pruebas de conexión no se
mezclen con el registro del flotante.

El precalentamiento usa HEAD sin claves ni contenido del usuario. Las respuestas
de interpretación siguen sujetas a la sesión activa, al plazo total y a las
mismas validaciones locales aunque las solicitudes se superpongan.

## Comparar el reconocimiento de nombres propios

1. Prepará 20 frases con su comando esperado. Usá 8 para abrir apps, 8 para ejecutar rutinas y 4 para pedir indicaciones a los lugares guardados. Incluí nombres que suelen transcribirse mal.
2. Decí las mismas 20 frases en el mismo teléfono con 1.11.0 y luego con 1.11.1, en el mismo orden y con la misma configuración, red y ruido ambiente. En 1.11.1 activá el vocabulario y dejá apagado el interruptor de contactos.
3. Anotá para cada frase si el primer intento llegó al comando correcto sin aclaración. Una confirmación prevista por el comando cuenta como acierto si el comando y sus datos son correctos. Registrá los totales sobre 20 y la diferencia en aciertos entre versiones.
