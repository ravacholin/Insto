# Pruebas de Insto

Hay unas 1.430 pruebas unitarias: unas 920 JVM puras y unas 500 con Robolectric (Android simulado). Con las
imágenes de Android ya descargadas, la suite entera tarda alrededor de un minuto y medio en una máquina de 4 núcleos.
No son demasiadas: lo que la volvía lenta y poco confiable era el entorno (ver «Qué fallaba» abajo).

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

`changed` toma cada `Foo.kt` cambiado en `app/src/main` y corre `*Foo*Test`; los tests cambiados corren tal cual.
Un archivo sin prueba propia no es un error. Si no cambió Kotlin pero sí el build (`app/`, `gradle/`, archivos
`*.gradle.kts`), corre las pruebas JVM; si solo cambió documentación u otros archivos, no compila nada.

En local alcanza con las pruebas del cambio: la validación completa la hace CI en cada PR (la puerta bloqueante es la
misma invocación que `scripts/test.sh ci`). Ver [`../AGENTS.md`](../AGENTS.md).

Para preparar un entorno una sola vez (distribución de Gradle, SDK, dependencias e imágenes de Robolectric) y que
las corridas siguientes no descarguen nada: `scripts/bootstrap-dev.sh`, ver
[`CLOUD-ENVIRONMENTS.md`](CLOUD-ENVIRONMENTS.md). Si el entorno está frío, `scripts/test.sh` lo avisa.

Por debajo son propiedades de Gradle (`-PinstoTests=jvm|robolectric|blocking|advisory|all`); usalas a través de
`scripts/test.sh`, que agrega el SDK, la clave debug y los repositorios. Una clase es «Robolectric» si su archivo
menciona `RobolectricTestRunner` o `AndroidJUnit4`; la lista se calcula sola en `app/build.gradle.kts`.

El conjunto bloqueante agrega dos clases Android a las pruebas de lógica: `LocalTranscriptionFallbackFlowTest`
y `PanelHistoryFlowTest`. Cubren el respaldo activado y desactivado, el comando local confirmado una sola vez,
la anotación antes del despacho, la recuperación y el cierre antes de la comprobación. El resto de Robolectric sigue
siendo informativo.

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
