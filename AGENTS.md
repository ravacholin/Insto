# Insto: reglas para agentes y personas que trabajan en este repo

Fuente única de la política de desarrollo. `CLAUDE.md` la importa; `docs/TESTING.md` y `docs/ANDROID-CI.md` dan el
detalle.

## Resguardo del trabajo en entornos Cloud

1. Trabajá en una rama de la tarea y registrá el commit base. Revisá los cambios previos y mantenelos fuera del
   resguardo de tu tarea. Guardá un commit local cuando haya un primer cambio útil y después de cada tramo
   coherente, antes de iniciar pruebas largas y antes de terminar el turno. Revisá qué queda en el índice,
   incluidos los archivos nuevos pertinentes. Excluí cambios ajenos, secretos y artefactos de compilación.
2. Si el usuario autorizó publicar, subí esos commits a la rama de trabajo en cuanto estén preparados y
   verificá que el remoto tenga el SHA esperado. El push de respaldo puede preceder al PR y a la validación
   completa. La integración a `main` sigue el proceso de revisión y CI de este repositorio.
3. Si todavía falta autorización para el push o el push falla, entregá como adjunto duradero un parche completo
   que se pueda recuperar desde el chat, con los archivos nuevos y los binarios pertinentes. Verificá el
   adjunto antes de dar el trabajo por resguardado. Una ruta dentro del ejecutor o un commit local dependen de
   que el entorno siga accesible. Si tampoco podés guardar un adjunto recuperable, avisá antes de seguir
   acumulando cambios o iniciar una validación larga.
4. Al cerrar o ceder el turno, indicá el commit base, la rama, el SHA respaldado o el enlace al parche y qué
   pruebas corrieron sobre esa revisión. Al retomar, recuperá ese estado y comprobá el diff antes de repetir
   trabajo. Si el entorno falla, preservá el checkout original mientras buscás una copia recuperable.

## Pruebas: lo justo en local, la validación completa en CI

El workflow **Android tests** exige tres resultados completos para fusionar un PR. `checks` verifica los scripts,
la biblioteca VAD, la bitácora y el relé. `test` compila, ejecuta lint y las pruebas bloqueantes. `advisory`
comprueba los demás recorridos y las reglas de código. Solo admite fallas ya registradas en la rama base.
Una ejecución parcial, omitida, sin XML válido o con errores de infraestructura bloquea la integración.
La clasificación compartida está en `app/src/test/test-tiers.txt`.

1. Usá siempre `scripts/test.sh`, no `./gradlew` directo: prepara el SDK, la clave debug y los repositorios.
2. En local corré **solo** las pruebas del cambio: `scripts/test.sh` (= `changed`) o `scripts/test.sh MiClaseTest`.
   Si el cambio es solo documentación, no compiles Android (`changed` ya no corre nada en ese caso).
   «compiled, but no specific tests ran» no es «pruebas OK»: decilo así en el PR.
3. **No** corras `ci`, `all`, `advisory`, `isolated` ni `robolectric` salvo que el usuario lo pida. La validación
   completa es la de CI, no un paso previo a cada push.
4. No repitas una compilación o una prueba que ya pasó sobre el mismo código.
5. Después del push, mirá el resultado de los tres jobs del PR. Si falla, arreglá lo que falló (solo esas clases en local) y volvé a
   empujar. No se fusiona con checks obligatorios fallidos o pendientes. Una prueba bloqueante que falla no se arregla
   con `@Ignore`.
6. Si `advisory` se pone en rojo, verificá primero la integridad de la corrida. Ante una falla nueva, arreglala (el código o, si el comportamiento cambió a propósito,
   la expectativa). No la agregues a la baseline. Si el resumen lista una prueba de la baseline que ya pasa, sacala.
7. Pruebas nuevas: preferí una prueba chica de la lógica en JVM (sin Robolectric, sin textos de UI ni intents exactos).
   Como mucho una prueba de flujo con Robolectric por funcionalidad (va sola al nivel informativo). No pases pruebas
   del nivel informativo al bloqueante sin que el dueño lo pida.

## Límites de arquitectura y pruebas

- `MainViewModel` coordina la interfaz. La lógica de negocio pertenece al componente que decide o ejecuta cada
  operación. Revisá primero los controladores existentes y conservá una sola fuente de verdad por responsabilidad.
  La generación de `FloatingSessionController` identifica permisos, confirmaciones, capturas y entregas de la interfaz.
  Las entregas que ya aceptó el outbox conservan su propio ciclo de vida. Usá `AgentTransport` para el agente y el
  despachador de ChatGPT para las capturas.
- Sustituí transporte, reloj, permisos y almacenamiento externo en las pruebas deterministas. Usá tiempo virtual
  para esperas y restaurá cada dependencia en el desmontaje. La evaluación con proveedores reales es optativa.
- Para cambios de sesión, entrega o ejecución, verificá cancelación, resultados tardíos, concurrencia y ejecución
  única. Comprobá que una entrega durable sobreviva al cierre de la interfaz.
- En refactorizaciones relevantes medí antes y después en el mismo entorno con `PillPipelineBenchmarkTest`.
  Registrá mediana, p90, revisión y condiciones de ejecución. No amplíes ninguna baseline.

## Versión

- Todo PR que cambie el comportamiento de Insto sube `versionName` y `versionCode` en `app/build.gradle.kts`, y lo anota
  en `docs/releases/Unreleased.md`. Un PR solo de documentación, pruebas o CI no los toca.
- El commit va en `BuildConfig.COMMIT`: fijo («debug») en debug, para no recompilar en cada commit. No lo cambies.

## Entorno y errores externos

- `scripts/test.sh` necesita Java 21 y el Android SDK (`platforms;android-36.1`, `build-tools;36.0.0`) en
  `local.properties`, `ANDROID_HOME` o `/root/android-sdk`. Si falta, instalalo antes de correr pruebas.
- `scripts/bootstrap-dev.sh` prepara todo eso una vez (distribución de Gradle, SDK, dependencias; `--robolectric`
  suma las imágenes) y no descarga nada si ya está hecho. Si `scripts/test.sh` avisa que el entorno está frío,
  corrélo. Va en el script de preparación de la plataforma, no en hooks de inicio de sesión:
  [`docs/CLOUD-ENVIRONMENTS.md`](docs/CLOUD-ENVIRONMENTS.md).
- Maven Central responde 403/429 en la nube: ahí `scripts/test.sh` resuelve Central por el espejo de Google sin
  consultar nada. `INSTO_MAVEN_MIRROR=1|0` fuerza o desactiva el espejo; fuera de la nube la decisión se toma una vez
  y queda en `.gradle/insto-maven-repos`.
- No corras `clean` de rutina, ni `--refresh-dependencies` sin una causa demostrada. No borres cachés ni reinstales el
  SDK para resolver errores genéricos.
- Ante un error externo, `scripts/test.sh` ya reintenta **una** vez (solo 429, 5xx o red, dentro de ~120 s) y, si
  sigue, imprime la causa y lo pendiente: no reintentes vos, anotá lo pendiente en el PR y dejá la verificación a CI.
  Un error de código (compilación, lint, pruebas) se arregla en el código: no cambies repositorios ni cachés.
- No declares verificaciones que no hiciste: decí qué corriste y qué no.

## RTK (opcional): menos tokens en la salida de comandos

[RTK](https://github.com/rtk-ai/rtk) es un binario que filtra y resume la salida de comandos antes de que la lea el
agente. Es **opcional**: Insto no depende de él y nada del repo lo instala ni lo configura (ni dependencias, ni
Gradle, ni hooks). Vale para Claude Code Cloud y Codex Cloud.

- **Ver si está:** `command -v rtk && rtk gain`. Tiene que mostrar el panel de ahorro: hay otro paquete `rtk` en
  crates.io que no es este. Si no está o no responde así, **seguí normalmente** con los comandos de siempre; no lo
  instales por tu cuenta. Si el dueño lo quiere, va en el script de preparación de la plataforma (como el bootstrap,
  ver [`docs/CLOUD-ENVIRONMENTS.md`](docs/CLOUD-ENVIRONMENTS.md)), no en el repo.
- **Cuándo preferirlo**, si está: Git (`rtk git status`, `rtk git diff`, `rtk git log`), búsquedas (`rtk grep`),
  exploración de archivos (`rtk ls`, `rtk find`, `rtk read`), Gradle y pruebas que RTK sepa filtrar. Si hay un hook
  de RTK activo (`rtk init -g` o `rtk init -g --codex`), la reescritura es automática.
- **Pruebas y Gradle siguen pasando por `scripts/test.sh`**: RTK no reemplaza ese script ni las reglas de «Pruebas»
  de arriba. No llames a `./gradlew` directo para que RTK lo filtre.
- **Volvé a los comandos originales sin compresión** (el comando sin `rtk`, o `rtk bypass <comando>`) cuando:
  falla un comando, compilación, lint o prueba y hay que leer el error completo; el diagnóstico es complejo (stack
  traces, reportes de lint, conflictos de merge, problemas de entorno o red); la salida parece cortada, resumida de
  más o incompleta; o necesitás el texto exacto (para citar en un PR, aplicar un parche o comparar líneas).
- El código de salida es el del comando original; ante la duda sobre un resultado, repetí sin RTK antes de concluir.
  RTK no cambia qué se verifica: lo que se declara en el PR es lo que se corrió.

## Fallas que ya pasaron

- **Compila en tu cabeza pero no en CI.** Correr las pruebas del cambio ya compila todo el módulo.
- **Lint.** `lintDebug` bloquea (con `app/lint-baseline.xml`). No se agregan hallazgos a la baseline: se corrige el
  código.
- **«Dispatchers.Main is used concurrently with setting it».** Usá `setMainForTest`/`resetMainForTest`, nunca
  `Dispatchers.setMain`/`resetMain` directo.
- **Pruebas que dependen del orden o del tiempo.** Cada clase pone los hooks globales que usa y los restaura en
  `@After`; ver [`docs/TESTING.md`](docs/TESTING.md).
