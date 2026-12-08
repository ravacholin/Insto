# Entornos cloud reutilizables (Claude Code y Codex)

Objetivo: preparar el entorno **una vez** y que las sesiones siguientes compilen y prueben sin descargar nada.
La preparación es `scripts/bootstrap-dev.sh`; la ejecución sigue siendo `scripts/test.sh` (ver
[`../AGENTS.md`](../AGENTS.md)). Los dos usan las mismas reglas (`scripts/dev-env.sh`): el mismo SDK, la misma clave
debug y la misma política de repositorios (`INSTO_MAVEN_MIRROR`, espejo de Google en la nube).

Este documento describe archivos del repositorio. Las cuentas y los entornos de cada plataforma los configura el
dueño; nada de lo que sigue quedó configurado solo por estar escrito acá.

## Qué hace el bootstrap

```
scripts/bootstrap-dev.sh                # habitual: Java 21, distribución de Gradle, SDK, clave debug, dependencias
scripts/bootstrap-dev.sh --robolectric  # además, las imágenes de Android de Robolectric que usan las pruebas
scripts/bootstrap-dev.sh --check        # solo informa: sale 0 si está caliente, 1 si está frío (no descarga nada)
scripts/bootstrap-dev.sh --force        # prepara de nuevo aunque no haya cambios
```

1. **Java 21**: lo comprueba (`JAVA_HOME` o `PATH`); instalarlo es tarea de la imagen de cada plataforma.
2. **Distribución de Gradle**: si no está en `$GRADLE_USER_HOME/wrapper/dists`, la baja el propio Wrapper, que
   verifica `distributionSha256Sum` (checksum oficial de `downloads.gradle.org`, igual al publicado en
   `gradle.org/release-checksums`).
3. **Android SDK** (`local.properties`, `ANDROID_HOME`, `ANDROID_SDK_ROOT` o `/root/android-sdk`): si falta
   `platforms;android-36.1` o `build-tools;36.0.0`, instala solo lo que falta con el `sdkmanager` de ese SDK.
4. **Clave debug** efímera (la misma que crea el workflow).
5. **Plugins y dependencias**: corre `testDebugUnitTest` con un filtro que no coincide con ninguna prueba. Eso
   compila `main` y `test` y resuelve todo el classpath de pruebas, sin ejecutar pruebas ni bajar imágenes de
   Robolectric. Deja además la compilación en la caché de build de Gradle.
6. Con `--robolectric`: una clase por nivel de SDK usado (`@Config(sdk = [...])` y `targetSdk`), primero las
   bloqueantes. Hoy son 28, 35 y 36 (`LocalTranscriptionFallbackFlowTest`, `FloatingScreenshotFlowTest`,
   `PanelHistoryFlowTest`).
7. **Prueba offline**: `--offline` con una prueba JVM (`VoiceLevelTest`) y, en modo ampliado, las clases de
   Robolectric. Si algo no quedó en caché, falla acá y no se registra nada.

El registro queda en `$GRADLE_USER_HOME/insto-bootstrap` (junto a las cachés, así sobrevive a un clon nuevo):
un hash de `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties` y los `*.gradle.kts`, la
política de repositorios y los niveles de Robolectric preparados. Si todo coincide, el bootstrap termina en
milisegundos sin tocar nada.

`scripts/test.sh` hace la misma comprobación antes de llamar a Gradle. Si el entorno está frío (falta la
distribución, falta un paquete del SDK, nunca se preparó o cambiaron las dependencias o los repositorios), avisa y
sugiere el bootstrap; con `GRADLE_ARGS=--offline` corta antes de lanzar Gradle (código 3).

No lo corras desde hooks de inicio de sesión: va en el script de preparación de la plataforma.

### Robolectric

- Robolectric baja cada imagen (`org.robolectric:android-all-instrumented`, 100–220 MB) en el momento de la prueba
  al repositorio Maven local (`~/.m2/repository`), no a la caché de Gradle. En modo espejo,
  `central-mirror.init.gradle.kts` le pasa `robolectric.dependency.repo.url` con el espejo de Google.
- Con el jar ya en `~/.m2`, Robolectric no usa la red (`MavenArtifactFetcher`: «Found … in local maven
  repository»). Verificado: con el proxy cortado las tres clases pasan; sin la imagen de SDK 36 fallan con
  `Connection refused`.
- **No se activa `robolectric.offline`**: exige `robolectric.dependency.dir` con los jars en un directorio plano
  (`android-all-instrumented-<versión>.jar`), que no es el formato de `~/.m2`. Haría falta una segunda copia de
  ~500 MB sin beneficio, porque el caso caliente ya no descarga.
- Las validaciones que no usan Robolectric (`jvm`, la preparación habitual) no bajan imágenes.
- GitHub Actions no cambia: sigue cacheando `~/.m2/repository/org/robolectric` y no usa el bootstrap.

## Tiempos medidos

Máquina de la sesión cloud de Claude Code (4 vCPU, 16 GB), política `mirror`, 8 de diciembre de 2026:

| Caso | Tiempo |
| --- | --- |
| Bootstrap habitual en frío (sin distribución ni cachés), dos mediciones | 5 min 12 s y 5 min 17 s |
| Bootstrap habitual en caliente (segunda corrida) | 0,03–0,04 s |
| `--robolectric` sobre un entorno habitual caliente (bajó las 3 imágenes, 509 MB) | 42 s |
| Sesión nueva simulada (clon limpio, daemon detenido): `GRADLE_ARGS=--offline scripts/test.sh VoiceLevelTest` | 21 s |

En frío, la compilación de Kotlin es la mayor parte (~175 s de ~300 s); el resto es configuración y descargas
(~500 MB de dependencias; `~/.gradle` queda en ~1,6 GB con la distribución y las transformaciones). En una sesión
nueva la compilación sale de la caché de build. El modo habitual no prepara `lintDebug` ni `assembleDebug`
(`scripts/test.sh ci`): pueden bajar algo más la primera vez.

## Claude Code

Documentación leída: <https://code.claude.com/docs/en/cloud-environments>.

Lo que dice y nos importa:

- El script de preparación corre como root en la primera sesión del entorno; el sistema de archivos resultante
  queda como snapshot para las siguientes (`~/.gradle` y `~/.m2` incluidos). **Solo se guarda si el script termina
  en unos cinco minutos** y sale con 0.
- Se vuelve a correr cuando cambiás el script o los hosts permitidos, o cuando el snapshot vence (unos siete días).
  Un cambio en el repositorio **no** lo vuelve a correr: cada sesión parte de un clon nuevo.
- Los procesos no se conservan: el daemon de Gradle arranca de nuevo en cada sesión (incluido en los 21 s de la
  sesión nueva medida).
- Las variables del entorno todavía no están definidas cuando corre el script. Por eso el comando fija
  `INSTO_MAVEN_MIRROR=1`: en la sesión, `CLAUDE_CODE_REMOTE=true` elige el espejo, y la preparación tiene que usar
  el mismo (si no, Gradle vuelve a resolver todo y `test.sh` avisa que el entorno está frío).

Qué configurar (selector de entorno → configuración del entorno):

1. **Network access**: *Limited* con *Allow package managers*, y en *Allowed domains* lo que falte de la lista de
   hosts de abajo (según la documentación, `dl.google.com` no está en la lista por defecto).
2. **Setup script**:

```bash
#!/bin/bash
# Insto: Gradle, SDK y dependencias en el snapshot del entorno. Nunca falla: si algo sale mal, la sesión arranca
# igual y scripts/test.sh avisa que el entorno está frío.
for dir in "$PWD/Insto" /home/user/Insto; do
  if [ -x "$dir/scripts/bootstrap-dev.sh" ]; then
    (cd "$dir" && INSTO_MAVEN_MIRROR=1 scripts/bootstrap-dev.sh) || echo "Insto: bootstrap failed" >&2
    break
  fi
done
exit 0
```

**Pendiente de verificar**: la documentación pública no dice si el repositorio ya está clonado cuando corre el
script ni en qué directorio arranca. `/home/user/Insto` es donde está el clon en las sesiones observadas, no un
dato documentado. Si el script no encuentra el repositorio, no hace nada y la primera sesión prepara el entorno a
mano (abajo), pero eso no queda en el snapshot.

**Riesgo**: en la máquina medida, el bootstrap habitual en frío tardó algo más de cinco minutos (ver «Tiempos
medidos»), justo por encima del límite. Si la plataforma lo aplica de forma estricta, no guarda el snapshot y cada
sesión vuelve a empezar en frío; queda por verificar en el entorno real. `--robolectric` suma ~40 s más;
en Claude Code conviene dejarlo fuera del script.

## Codex

Documentación leída (las URL de `developers.openai.com/codex/cloud/...` redirigen a `learn.chatgpt.com`):

- <https://learn.chatgpt.com/codex/environments/cloud-environments> (experiencia actual)
- <https://learn.chatgpt.com/docs/environments/cloud-environment> e
  <https://learn.chatgpt.com/docs/cloud/internet-access> (Codex Cloud «legacy», que sigue para Code Review y las
  integraciones con GitHub y Linear)

Las dos generaciones no funcionan igual:

| | Legacy | Actual |
| --- | --- | --- |
| Preparación | *setup script* con internet; *maintenance script* opcional al reanudar un contenedor en caché | *install script*; al publicar, se captura el sistema de archivos preparado |
| Internet del agente | apagado por defecto; *On* con lista de dominios y presets | *Enable package manager domains* y dominios adicionales; el valor por defecto no está documentado |
| Caché | hasta 12 h; se invalida al cambiar los scripts, las variables o los secretos; botón *Reset cache* | estado recuperable hasta 7 días por tarea; las tareas nuevas parten del sistema de archivos publicado |
| Cambio en el repositorio | no vuelve a correr el setup; el maintenance script sí corre al reanudar | el refresco del repositorio no vuelve a correr la instalación |

Las variables de entorno valen para la preparación y para el agente. Codex no documenta una variable que
identifique sus sesiones, así que la política de repositorios se fija a mano para que sea la misma en las dos fases.

Qué configurar:

1. **Variables de entorno**: `INSTO_MAVEN_MIRROR=0` (Maven Central; los presets de Codex nombran
   `repo.maven.apache.org`/`maven.org` y no el espejo de Google). Si Central responde 403/429, usá `1` y agregá
   `maven-central.storage-download.googleapis.com`. Si el agente no tiene internet, agregá también
   `GRADLE_ARGS=--offline`: el bootstrap lo ignora al preparar y `test.sh` corta enseguida si el entorno está frío.
2. **Setup / install script** (Java 21 tiene que estar en la imagen; la documentación no muestra cómo fijar la
   versión de Java):

```bash
scripts/bootstrap-dev.sh --robolectric
```

3. **Maintenance script** (solo legacy): el mismo comando. Es idempotente: si las dependencias no cambiaron en la
   rama, termina en milisegundos; si cambiaron, prepara lo nuevo.

**Pendiente de verificar** en Codex: el directorio en que corren los scripts (se asume la raíz del repositorio), si
`$HOME` (`~/.gradle`, `~/.m2`) se conserva en la caché o en el sistema de archivos publicado, si el maintenance script
tiene internet, si los dominios del preset se comparan por sufijo, cómo se fija Java 21, y si la experiencia
actual vuelve a correr el install script cuando cambia una dependencia.

## Hosts mínimos

Medidos en la preparación en frío de esta sesión (registro `--info` de Gradle y `curl` sobre la distribución):

| Host | Para qué |
| --- | --- |
| `services.gradle.org` → `github.com` → `release-assets.githubusercontent.com` | distribución de Gradle (dos redirecciones) |
| `dl.google.com` | Google Maven (AGP, AndroidX, aapt2) y `sdkmanager` |
| `plugins.gradle.org` | plugin `foojay-resolver-convention` |
| `maven-central.storage-download.googleapis.com` | Maven Central y Robolectric, en modo espejo (`INSTO_MAVEN_MIRROR=1`) |
| `repo.maven.apache.org` | Maven Central y Robolectric, en modo Central (`INSTO_MAVEN_MIRROR=0`) |

Solo hace falta uno de los dos últimos, según la política. Con el entorno preparado (con `--robolectric` si vas a
correr esas pruebas), las pruebas no usan ninguno.

## Uso

**Primera vez**: configurá la plataforma como arriba y abrí una sesión. Si el entorno no se preparó solo, en la
sesión: `scripts/bootstrap-dev.sh` (en Claude Code no hace falta `INSTO_MAVEN_MIRROR`: la sesión ya elige el
espejo).

**Comprobar que se reutiliza**, en una sesión nueva:

```bash
scripts/bootstrap-dev.sh --check                          # «Warm: …», código 0
GRADLE_ARGS=--offline scripts/test.sh VoiceLevelTest      # sin el aviso «The environment is cold»
```

**Si la caché venció**: la plataforma vuelve a correr el script en la próxima sesión. Si una sesión arranca fría
igual, `scripts/bootstrap-dev.sh` la prepara (necesita red); en Claude Code eso no actualiza el snapshot.

**Después de un cambio de dependencias** (`libs.versions.toml`, el Wrapper o un `*.gradle.kts`):
`scripts/bootstrap-dev.sh --check` sale con 1 y dice «dependencies or build scripts changed», y `test.sh` lo avisa.
Correr `scripts/bootstrap-dev.sh` actualiza la sesión; para que lo tenga el snapshot, en Claude Code hay que
reconstruirlo (cambiar el setup script lo vuelve a correr) y en Codex legacy lo hace el maintenance script.
Comprobá con `--check` y con `grep build= "${GRADLE_USER_HOME:-$HOME/.gradle}/insto-bootstrap"`.
