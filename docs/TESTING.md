# Pruebas de Insto

El inventario determinista reúne 3.066 casos (15 de diciembre de 2026, cierre de la consolidación), incluidas las variantes
de SDK. El job `test` verifica 2.720 y `advisory` verifica 346. Los flujos que los PR #298 a #300 rompieron en
`advisory` con `test` en verde (`FloatingPhoneRoutingTest`, `FloatingEverydayRoutingTest`,
`FloatingHybridRoutingTest`, `FloatingScreenshotFlowTest` y `NativePhoneActionLifecycleTest`: ejecución local,
permisos, ciclo de vida, privacidad de la captura y derivación) pasaron a `test`. `WorkflowStoreTest` está en `test` por su cobertura del
registro previo al despacho y la recuperación sin repetir un paso.
`RequestRoutingCoordinatorTest` cubre en JVM la precedencia entre prohibiciones, rectificaciones, opciones,
destinos explícitos y contexto. `AssistantRoutingTest` verifica el ingreso compartido por texto y voz.
`FloatingRectificationTest` y `FloatingSessionIsolationTest` mantienen los recorridos reales bloqueantes.
`PanelContinuationLifetimeTest` verifica permisos, opciones y validaciones de confirmación entre generaciones.
`PanelDictationDeliveryTest` comprueba que editar el texto invalida el envío personal pendiente.
`PendingRequestStoreTest` es bloqueante y cubre la admisión única y la recuperación de los mismos bytes e identidad
si se cierra el panel antes de empezar un pedido guardado.
`python3 -I scripts/android_test_inventory.py` calcula los totales vigentes a partir de las fuentes.
La evaluación externa de `GeminiCorpusTest` se ejecuta solo con `INSTO_GEMINI_LIVE=1` y las credenciales locales
de ambos proveedores. La del sitio real de SINARAME, con `INSTO_RADAR_LIVE=1 scripts/test.sh RadarRealImagesTest`: baja
unos 8 cuadros de Ezeiza y Mar del Plata, sin claves. La instrumentación vive en `app/src/androidTest` y queda fuera de estos totales.

## Qué correr

Un solo punto de entrada, `scripts/test.sh`. Elegí el conjunto más chico que cubra el cambio:

| Comando | Qué corre | Tiempo aprox. (ya compilado) |
| --- | --- | --- |
| `scripts/test.sh` (= `changed`) | las pruebas de los archivos cambiados respecto de `origin/main`; nada si solo cambió documentación | segundos |
| `scripts/test.sh jvm` | solo las pruebas JVM, sin Robolectric | ~20 s |
| `scripts/test.sh robolectric` | solo las pruebas Robolectric | ~50 s |
| `scripts/test.sh all` | toda la suite de pruebas unitarias | ~1,5 min |
| `scripts/test.sh ci` | la puerta bloqueante de GitHub (checks, pruebas de lógica, APK debug y lint), solo si se pide | ~3 min |
| `scripts/test.sh InstinctDoorbellFlowTest '*Gemini*'` | las clases que coinciden | según la clase |
| `scripts/test.sh isolated` | cada clase en su propio proceso: detecta pruebas que dependen de otra clase | ~6 min |
| `scripts/test.sh advisory` | el nivel informativo de CI: flujos con Robolectric y reglas de código | ~5 min |
| `scripts/test.sh core` | `scripts/test-phone-core.py`: el núcleo sin Android SDK (ya no está en CI) | ~1 min (compila) |
| `bash scripts/test-test-sh.sh` | las pruebas de `scripts/test.sh` mismo, con dobles de `curl` y Gradle (sin red) | ~2 s |
| `bash scripts/test-bootstrap-dev.sh` | las pruebas de `scripts/bootstrap-dev.sh`, con dobles (sin red) | ~2 s |
| `python3 -I scripts/test-phone-core-download.py` | las descargas de `test-phone-core.py`, con una red falsa | <1 s |
| `python3 -I scripts/test-summarize-android-tests.py` | que el resumen no tome reportes viejos como nuevos | <1 s |

`changed` mira los archivos cambiados desde la base con `origin/main` (commits, staged, sin agregar, nuevos,
borrados y los dos lados de un renombre) y corre lo que pide cada tipo:

| Cambió | Corre |
| --- | --- |
| solo documentación (`*.md`, `docs/`) | nada (no arranca Gradle) |
| Kotlin de `app/src/main` o `app/src/test` | `*Foo*Test` por cada `Foo.kt`; un test, él mismo; un ayudante de test, los tests que lo nombran |
| recursos, Manifest, assets, AIDL, `app/build.gradle.kts`, el `.aar` | compila la app (sin pruebas) y `lintDebug`: no son inocuos aunque no haya Kotlin |
| `gradle/libs.versions.toml` | pruebas JVM y `lintDebug` |
| build (`*.gradle.kts`, `gradle/wrapper`, `scripts/gradle/`, `gradle.properties`) | pruebas JVM |
| copias del catálogo (`docs/instinct-catalog*`) | las tres pruebas que las comparan |
| recursos de pruebas | las pruebas que nombran el archivo |
| Bash / Python de `scripts/` | sus pruebas propias si las tienen, y la sintaxis |
| Apps Script de la bitácora / relé | `node scripts/test-bitacora-gs.js` / `npm test` del relé |
| workflows, `androidTest` | nada local: lo dice y lo deja a CI |

Si cambian varios tipos, se suman en una sola corrida de Gradle. La elección por nombre **no garantiza
cobertura**: es una aproximación rápida; CI corre la puerta completa. Al terminar, `test.sh` dice cuántas pruebas
corrieron en esta corrida (no cuenta reportes viejos), si estaban al día (`UP-TO-DATE`) o salieron del caché
(`FROM-CACHE`), o «compiled, but no specific tests ran» si ninguna coincidió: eso no es «pruebas OK».
Sin `origin/main` (clon superficial) compara con `HEAD~1` y lo avisa; `INSTO_CHANGED_BASE=<commit>` fija la base.
Si `origin/main` quedó viejo, la selección crece (nunca se achica) y lo avisa: `git fetch origin main` la ajusta.

### Cuando Gradle falla

`test.sh` clasifica la falla por el log: **código** (compilación, lint, pruebas), **infraestructura** (red, 403/429,
5xx, distribución de Gradle, SDK, dependencia o plugin inexistente), **memoria** o **desconocida**. Solo una falla de
infraestructura transitoria (429, 5xx, error de red) se reintenta, **una** vez, con una espera que entre en
`INSTO_RECOVERY_BUDGET` (120 s; `Retry-After` si aparece). La misma causa reintentada hace menos de 10 minutos no se
vuelve a reintentar. Un 403, una dependencia inexistente o un SDK incompleto no se reintentan. Al agotarse, imprime la
causa y lo pendiente para CI. Código, memoria y desconocido: se informan y nada más (desconocido no se toma como red).
El verificador también puede rechazar una ejecución incompleta que Gradle haya dado por buena. Gradle ya reintenta cada pedido unas pocas veces en segundos; con el
reintento del script, el agente no agrega otro.

En local alcanza con las pruebas del cambio: la validación completa la hace CI en cada PR (la puerta bloqueante es la
misma invocación que `scripts/test.sh ci`). Ver [`../AGENTS.md`](../AGENTS.md).

Para preparar un entorno una sola vez (distribución de Gradle, SDK, dependencias e imágenes de Robolectric) y que
las corridas siguientes no descarguen nada: `scripts/bootstrap-dev.sh`, ver
[`CLOUD-ENVIRONMENTS.md`](CLOUD-ENVIRONMENTS.md). Si el entorno está frío, `scripts/test.sh` lo avisa.

Por debajo son propiedades de Gradle (`-PinstoTests=jvm|robolectric|blocking|advisory|all`); usalas a través de
`scripts/test.sh`, que agrega el SDK, la clave debug y los repositorios. Una clase es «Robolectric» si su archivo
menciona `RobolectricTestRunner` o `AndroidJUnit4`; la lista se calcula sola en `app/build.gradle.kts`.

El conjunto bloqueante agrega clases Android a las pruebas de lógica según `app/src/test/test-tiers.txt`. Desde 1.71.0, por pedido del dueño, son las de los flujos críticos.

| Área | Clases |
| --- | --- |
| Respaldo e historial (desde antes) | `LocalTranscriptionFallbackFlowTest`, `PanelHistoryFlowTest` |
| Voz | `GeminiLiveTranscriptionFlowTest`, `GeminiTranscriptionFlowTest`, `EarlyTranscriptionFlowTest`, `DoubtfulTranscriptionFlowTest` |
| Derivación al agente | `VoiceToAgentFlowTest`, `DotSlackPersistenceFlowTest` |
| Teclado | `HotkeyHoldTrackerTest` (la tecla de mantener para hablar), `TextDispatchIntegrationTest` (un pedido tecleado) |
| Temporizadores y cronómetros | `TimerAlarmVolumeTest`, `LiveUpdateNotificationTest` |
| Pill, sesión y planes (2026-12) | `PillCriticalFlowsTest`, `AssistantSessionFlowTest`, `FloatingSessionTest`, `FloatingSessionIsolationTest`, `InstinctPlanFlowTest` |
| Acceso, privacidad y ejecución única (etapa 2) | `AutoSendHealthPanelTest`, `InstinctEntryPointsTest`, `InstinctLogFlowTest`, `InstinctMailboxFlowTest`, `InstinctProposalFlowTest`, `InstinctRoutineFlowTest`, `RemoteOperationJournalFlowTest` |
| Prohibiciones, respaldo y reinicio (etapa 3) | `FloatingRectificationTest`, `InstinctBackupFlowTest`, `InstinctExecutionFlowTest` |

Las pruebas JVM de esas áreas (`LocalTimersTest`, `LocalStopwatchTest`, `StopwatchCommandsTest`, `DotInboxRoundTest`,
`DotOutboxSenderTest`, `AgentDeliveryRaceTest`, `ActionTraceCorrelationTest`…) ya eran bloqueantes por ser JVM.
Antes de promoverlas, cada clase se corrió sola y las doce juntas (dos veces, con `--rerun`); todas usan SDK 33 o 36
salvo `LiveUpdateNotificationTest` (33, 35 y 36). `DoubtfulTranscriptionFlowTest` fallaba en `main` (esperaba el
`ACTION_SEND` de WhatsApp de antes de 1.67.0): se actualizó a `AgentTransport`. Y se verificó que detectan lo que
protegen: con la desgrabación dudosa mandada igual falla `aDoubtfulTranscriptionKeepsTheAudioAndSendsNothing`; con la
voz al Dot mandada como audio, `caseA_theKeywordSendsTheLiveTextAndNeverTheAudio`. El resto de Robolectric queda en
`advisory` y bloquea regresiones nuevas.

### Baseline del nivel informativo (desde la auditoría de 2026-12, etapa 1)

El job `advisory` ya no es solo informativo: compara sus resultados con
[`app/src/test/advisory-baseline.txt`](../app/src/test/advisory-baseline.txt), la lista de fallas conocidas
(`paquete.Clase.método`, con categoría y motivo después de `#`). `scripts/summarize-android-tests.py --baseline …
--fail-on-new` separa tres grupos en el resumen del job:

- **Nuevas** (fallan y no están en la lista): el job queda en rojo. Es una regresión: se corrige el código o, si el
  comportamiento cambió a propósito, la expectativa. No se agrega a la baseline.
- **Conocidas** (fallan y están en la lista): se informan, no ponen nada en rojo.
- **Arregladas** (están en la lista y pasaron en esta corrida): se listan para sacarlas de la baseline.

Los comandos de suite completa verifican resultados frescos y únicos por clase y método. Se incluyen las
variantes de SDK de Robolectric y se rechazan omisiones, duplicados, XML inconsistentes, errores de infraestructura
y cualquier entrada de la baseline ausente de `advisory`. Para nuevos formatos de declaraciones Kotlin o runners,
actualizá el inventario y sus pruebas. Cada clase Robolectric debe tener un archivo propio con su nombre.
`changed` sigue siendo una selección aproximada, mientras que los filtros explícitos deben ejecutar pruebas.

La baseline de `2f5b967` contenía 20 entradas. La etapa 2 resolvió 14 y la etapa 3 deja la lista vacía al
resolver los seis casos de avisos, prohibiciones, reactivación y reinicio. Las causas y verificaciones están en
[AUDITORIA-2026-12.md](AUDITORIA-2026-12.md). Las instrucciones para exigir los tres checks están en
[ANDROID-CI.md](ANDROID-CI.md).

Auditoría de la etapa 1 (CI de `d054bea`: 524 pruebas informativas, 64 fallas):

| Grupo | Fallas | Causa | Qué se hizo |
| --- | --- | --- | --- |
| `InstinctPlanFlowTest` | 17 | el gancho de prueba `InstinctPlanEngine.execute` no recibía la reserva del paso (`ActionResources`) y el ejecutor la pedía de nuevo: «Ese ajuste tiene otra acción en curso» | el gancho recibe la reserva; producción ya la pasaba |
| `NoBlockingCallsInProductionTest` | 1 | bug real: `runBlocking` en `AndroidActionOutcomeVerifier` y `ProactiveScheduler` | `WorkerThreadAwait`, que se niega en el hilo principal |
| temporizador «abre una pantalla» (`InstinctAutonomyFlowTest`, `InstinctExecutionFlowTest`, `InstinctRoutineFlowTest`) | 3 | el temporizador es de Insto y corre bloqueado (`LockScreenPolicy.runsLocked`) | el ejemplo pasa a una alarma, que sí abre el reloj |
| textos del agente (`InstinctRoutineFlowTest`) | 2 | «Se ejecutó…» y «el agente pidió…» (f20b28f, a propósito) | expectativas actualizadas |
| `EverydayActionExecutorTest` | 1 | Spotify va por su Web API (`MediaPlaybackCoordinator`) | el caso de intent pasa a YouTube, que sigue ese camino |
| `WhatsAppHealthChecksTest` | 1 | `minSdk = 33` (1.58.0): el caso de Android 10 ya no existe | prueba que el Android más viejo admitido no da «límite del dispositivo» |
| resto | 39 | ver la baseline | quedan como conocidas |

Pruebas nuevas: `PillCriticalFlowsTest` (temporizador y cronómetro desde la pill, micrófono a través del traspaso a
Inicio, cierre en Inicio sin envío, traspaso que Inicio no toma) y `PillPipelineBenchmarkTest` (`PILL_BENCH`:
apertura, interpretación local sobre `gemini-es-corpus.json` y ejecución local de un temporizador; tiempos de JVM con
Robolectric, mediana y p90, para comparar commits en la misma máquina, nunca como latencias del teléfono; la
transcripción la mide `LiveVoiceBenchmarkTest`). Pasan a la puerta bloqueante `PillCriticalFlowsTest`,
`AssistantSessionFlowTest`, `FloatingSessionTest`, `FloatingSessionIsolationTest` e `InstinctPlanFlowTest`: cada una
se corrió sola y las cinco juntas dos veces (`--rerun`). `PillCriticalFlowsTest` se verificó con una mutación (sin el
cierre de `dismissHomeRequest` falla `theMicrophoneGoesOnInInicioAndClosingItThereStopsItWithoutSending`).

**Una prueba que reintroduce el bug tiene que fallar.** Para una prueba de regresión nueva, reintroducí el bug a mano
(una mutación), corré solo esa clase y confirmá que falla; después restaurá. Así se hizo con las de 1.70.0, 1.71.0 y
1.72.0 (las seis reglas nuevas de Live, ver `docs/TRANSCRIPCION-GEMINI-LIVE.md`).

Con `backgroundScope` de `runTest`, `advanceUntilIdle()` **no** corre las corrutinas de fondo: una prueba que espera
algo de ahí pasa sin ejercitarlo. Avanzá el reloj (`testScheduler.advanceTimeBy` + `runCurrent`).

Un nombre de prueba con caracteres fuera de ASCII (`«»`) y una clase anónima adentro no carga si la JVM no corre en
UTF-8, y rompe el reporte HTML: en pruebas nuevas, nombres ASCII.

## Qué fallaba y cómo se resolvió

- **Descargas bloqueadas.** Robolectric baja en el momento de la prueba un jar de Android por nivel de SDK
  (100–220 MB cada uno) desde Maven Central. En sesiones en la nube y detrás de algunos proxies Central responde
  403/429, y entonces fallaban *todas* las pruebas Robolectric, siempre. En la nube (`CLAUDE_CODE_REMOTE`) o con
  `INSTO_MAVEN_MIRROR=1`, `scripts/test.sh` usa el espejo de Maven Central de Google sin consultar Central;
  `INSTO_MAVEN_MIRROR=0` lo desactiva. En otras máquinas consulta Central una sola vez y guarda la decisión en
  `.gradle/insto-maven-repos`, para que todas las corridas usen los mismos repositorios (Gradle guarda los metadatos
  por repositorio; alternar vuelve a resolver todo). Con `--offline` no consulta nada.
  `scripts/gradle/central-mirror.init.gradle.kts` reemplaza Maven Central por el espejo en el mismo lugar de cada
  lista de repositorios, tanto para Gradle como para Robolectric; Google Maven y el portal de plugins quedan como
  están. Android Studio y CI no lo usan. `test-phone-core.py`
  reintenta con espera, alterna con el mismo espejo y reutiliza los jars del caché de Gradle.
- **CI descargaba ~750 MB por corrida.** Esos jars quedan en `~/.m2`, fuera del caché de `setup-gradle`. Ahora el
  workflow los cachea (`Cache Robolectric Android images`).
- **Cobertura en cada PR.** JaCoCo instrumenta todas las clases y hace más lenta la suite; ahora corre solo en `main`.
- **Niveles de SDK.** Cada nivel es un jar más y un sandbox más por proceso (3–5 s de arranque). Se usan solo
  `sdk = [28]` (API vieja), `[36]` (la de compilación) y `[35, 36]` donde una prueba quiere comparar ambas.
  No agregues otros niveles salvo que la prueba dependa de un comportamiento propio de esa versión.
- **Esperas reales.** `InstinctDoorbellFlowTest` esperaba 8 s el presupuesto del camino rápido en tres pruebas que
  descartan el despachador (ahora `InstinctPushIntake.budgetMillis = 50`), y una aserción de reloj
  (`onReceive < 300 ms`) podía fallar en un runner cargado: ahora es determinista con un latch. La clase pasó de
  29 s a 11 s.
- **Memoria.** El heap por defecto de las pruebas de Gradle (512 MB) es poco para Robolectric; ahora es de 2 GB.
- **Fallas visibles.** Cada prueba que falla se imprime en la consola con su causa completa, sin abrir el reporte.

## Reglas para pruebas nuevas

- Preferí JVM pura: es 10–50 veces más rápida. Usá Robolectric solo si la prueba necesita clases de Android reales.
- Sin `Thread.sleep` ni aserciones de tiempo de pared: usá `runTest` (tiempo virtual), latches o un reloj inyectable.
  Si el código espera un plazo, acortalo en la prueba (los objetos lo exponen como `internal var`) y restauralo en
  `@After`.
- Todo singleton que una prueba modifica se restaura en `@After`, y cada clase **pone ella misma** los hooks que
  necesita (p. ej. `InstinctStatePublisher.background = { it.run() }`). Varias clases pasaban solo porque otra había
  dejado ese hook sincrónico; según cómo Gradle repartía las clases, CI fallaba al azar. `scripts/test.sh isolated`
  lo detecta.
- Nunca `Dispatchers.setMain`/`resetMain` directo: usá `setMainForTest`/`resetMainForTest`
  (`testsupport/TestMain.kt`). `MainViewModel` hace trabajo en `Dispatchers.IO` que vuelve a `Main`; si vuelve justo
  mientras se restaura `Main`, la prueba falla al azar con «Dispatchers.Main is used concurrently with setting it».
  `resetMainForTest` cancela y espera esas corrutinas antes de restaurar.
- Las métricas y benchmarks que imprimen números (`*_METRICS`, `*_PERF`) deben seguir siendo baratos; si una crece,
  reducí las repeticiones.
