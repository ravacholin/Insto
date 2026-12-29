# Persistencia local: cuándo usar cada mecanismo

Insto guarda datos con tres mecanismos. Este documento dice cuándo usar cada uno al agregar un store nuevo y
dónde está hoy cada store. **No migra stores existentes**: un cambio de mecanismo es un cambio de formato en
disco, con su migración, y se decide aparte.

La lista completa y autoritativa de lo que se guarda, con su clase para el backup, es
[`BackupInventory`](../../app/src/main/java/com/example/backup/BackupInventory.kt). Una prueba falla si aparece un
archivo, una preferencia o un DataStore que no esté ahí, así que todo store nuevo se agrega al inventario en el
mismo cambio.

## Regla de decisión

| Necesito… | Uso | Por qué |
| --- | --- | --- |
| Ajustes de la persona que la UI observa (interruptores, contacto, modos) | **DataStore Preferences** | Flujo observable, escritura asíncrona y transaccional, sin bloquear el hilo principal. |
| Registros con consultas, varios estados por fila o escrituras que deben ser atómicas entre tablas (reclamar una orden y registrar sus líneas en la misma transacción) | **SQLite** | Transacciones, índices y consultas; una sola base: el diario de ejecución. |
| Un documento chico (hasta decenas de KB) que se lee y reescribe entero: estado operativo, colas cortas, métricas, catálogos | **Archivo atómico en `noBackupFilesDir`** | Simple, sin dependencias, sincrónico en un hilo de fondo; `AtomicFile` o `writeAtomically` nunca dejan un archivo a medio escribir. |

Reglas comunes:

- **Fuera del hilo principal.** DataStore ya lo es. SQLite y los archivos se leen y escriben desde un hilo de
  fondo (un `Executor` propio del store o `Dispatchers.IO`); `StrictMode` lo marca en debug.
- **`noBackupFilesDir` por defecto** para todo lo que no sea configuración exportable: el backup propio de Android
  copia `filesDir` y las SharedPreferences, nunca `noBackupFilesDir`. Lo que viaja en una copia de seguridad pasa
  por las secciones de `backup/`, no por el backup de Android. Desde 1.95.0 esas secciones incluyen `scenes.json`,
  `phrase_rewrites`, `assistant_routing` (sin las correcciones contadas) y `proactive`; cada dato se valida por separado
  y uno inválido se omite y se avisa (`backup/PersonalSettingsSections.kt`). La excepción es el espejo de notas y
  recordatorios (abajo).
- **Un lock por archivo, no por instancia.** Los stores se crean en cada llamada; usá `DurableFiles.lockFor(file)` o
  un lock del `companion object`.
- **Un archivo que no decodifica se aparta, no se pisa** (`DurableFiles.readOrSetAside`), para no borrar en silencio
  lo que tenía encolado.
- **Nada de contenido personal en métricas:** duraciones y cuentas, nunca texto, audio ni respuestas de proveedores.
- **No usar SharedPreferences para stores nuevos.** Quedan las históricas (abajo); las nuevas van a DataStore o a un
  archivo atómico.

## Dónde está hoy cada store

### DataStore Preferences

- `ping_assist_prefs` — preferencias del asistente (`data/AssistantPreferencesRepository.kt`), con caché en
  memoria (`AssistantPreferencesCache`).
- `learned_phrases` — frases y estructuras aprendidas, y las correcciones a acciones del teléfono (`correction`, 1.85.0) (`data/LearnedPhraseStore.kt`). Las correcciones de destino van en `assistant_routing` (`phone/DestinationPreferences.kt`); las coordina `data/RoutingLearningCoordinator.kt`, sin almacenamiento propio (`docs/APRENDIZAJE.md`).

### SQLite

- `instinct-executions.db` — diario de ejecución de Instinct (`phone/InstinctExecutionJournal.kt`): órdenes
  reclamadas, planes, alarmas y temporizadores de Insto, reglas de contexto y preguntas pendientes. Ver
  [`instinct-execution-journal.md`](instinct-execution-journal.md).

### Archivos atómicos en `noBackupFilesDir`

- Ajustes y estado de Instinct: `instinct-*` (bitácora, buzón, timbre, autonomía, rutinas, programadas, outbox,
  cola push, catálogo y estado publicados), escritos con `writeAtomically` (`phone/InstinctAutonomy.kt`) o
  `AtomicFile`.
- Salud y métricas: `capability-health.json` (`phone/CapabilityHealth*.kt`), `autosend-metrics.json`
  (`assist/AutoSendMetricsStore.kt`), `voice-latency.json` (`audio/VoiceLatencyStore.kt`),
  `local-counters.json` (`phone/LocalCountersStore.kt`) y `request-outcomes.json` (`phone/RequestOutcomes.kt`).
- Dictados: `dictations.json` y la carpeta `dictation_audio/` (`speech/DictationStore.kt`, 1.113.0), con `DurableFiles` y
  `DurableRecords`: un registro dañado no se lleva a los demás. Todas las escrituras pasan por una sola cola del proceso, fuera del
  hilo principal. Hasta 20 dictados y 30 días; los audios sin texto, 7 días y 50 MB. No viajan en ninguna copia.
- Recordatorios a una hora: `time-reminders.json` (`phone/TimeReminder.kt`, 1.94.0), con `DurableFiles` y `DurableRecords`:
  un registro dañado no borra los demás. Viaja en la copia de Insto, dentro de «Recordatorios».
  1.106.0: `event` es optativo (el evento del calendario del que depende); un registro sin ese campo se lee igual.
- Última lectura del clima de la portada: `weather-cover.json` (1.106.0). No viaja en ninguna copia.
- Estado operativo: `phone-workflow.json` (`phone/WorkflowStore.kt`), `temporary-phone-mode.json`
  (`phone/TemporaryModeManager.kt`), `app-shortcuts.json` (`phone/AndroidShortcutEngine.kt`), rutinas
  configuradas, alias de Omniremote y los archivos de «Callar alarma con la voz».

### Espejo para la copia de Android (1.98.0)

`filesDir/notes-reminders-copy.json` (`backup/AndroidCopy.kt`; las rutas y los almacenes reales, en `AndroidCopies.kt`) lleva
lo que exportan `NotesSection` y `UserRemindersSection`, y nada más. Los originales siguen en `noBackupFilesDir` y en el diario.

- **Escritura.** Cada cambio pide una actualización: las de 2 segundos se agrupan, corren fuera del hilo principal y se
  escriben de forma atómica. Al iniciar el proceso se pone al día. Si falla, queda en «Guardado de archivos» del Centro de
  salud y el original no se toca. Si un original no se puede leer o se perdió, el espejo conserva su última versión de esa parte.
- **Restauración.** `noBackupFilesDir/notes-reminders-copy-ready` marca que esta instalación ya pasó por ahí, y se escribe
  antes que el primer espejo. Un espejo sin marca solo puede venir de la copia de Android. Cada parte se recupera si su
  original nunca existió: un archivo dañado, apartado o con copia anterior cuenta como existente.
- **Orden.** Los almacenes llaman a `ready()` antes de leer o escribir, bajo el mismo lock que escribe el espejo. Si la
  restauración falla, guardar también falla y se reintenta: un almacén vacío nunca reemplaza el espejo.
- **Interruptor.** `filesDir/notes-reminders-copy-off` existe mientras está apagado. Viaja en la copia de Android para que un
  teléfono nuevo respete la elección.
- **Permisos.** Un recordatorio por estado vuelve activo aunque falten permisos; sin notificaciones espera y no se gasta.

`filesDir/last-full-backup` guarda la fecha de la última copia completa exportada (`backup/FullBackups.kt`).

### Escena activa

`scene-active.json` (`phone/SceneRunner.kt`, `phone/SceneSteps.kt`) se escribe antes y después de cada paso. `trying` es el
valor que el paso en curso está por aplicar. Al retomar, `SceneLeases.settle` lo compara con el teléfono y lo pasa a
`applied` solo si coincide. Un temporizador o un mensaje se anota como `uncertain` antes de hacerse y no se repite.

### SharedPreferences (históricas)

- `saved_places` — casa y trabajo (`phone/SavedPlacesRepository.kt`).
- `screen_context` — ajustes de la captura de pantalla (`assist/ScreenshotSettings.kt`).
- `insto_floating_pill` — posición de la pill flotante (`assist/PingAutoSendAccessibilityService.kt`).

### Directorios

- `filesDir/vosk` — modelo de Vosk compartido por «Callar alarma con la voz» y la transcripción de respaldo; excluido
  de todos los backups.

El interruptor «Usar reconocimiento local si Groq falla» es la clave `local_transcription_fallback` del DataStore
del asistente (default `true`) y viaja en la copia de configuración. Ver [`TRANSCRIPCION-RESPALDO.md`](../TRANSCRIPCION-RESPALDO.md).
- `cacheDir/voice_notes`, `cacheDir/instinct_screenshots` y `captures` — cachés y capturas; ver el inventario.
