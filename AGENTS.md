# Insto: reglas para agentes y personas que trabajan en este repo

Fuente única de la política de desarrollo. `CLAUDE.md` la importa; `docs/TESTING.md` y `docs/ANDROID-CI.md` dan el
detalle.

## Pruebas: lo justo en local, la validación completa en CI

El workflow **Android tests** corre en cada PR. El job **`test`** es la puerta bloqueante: compila (`assembleDebug`),
corre `lintDebug`, las pruebas de lógica (`-PinstoTests=blocking`) y los chequeos rápidos del job `checks`. El job
**`advisory`** (flujos con Robolectric y reglas que escanean el código, `advisoryTestClasses` en
`app/build.gradle.kts`) solo informa: nunca pone el PR en rojo.

1. Usá siempre `scripts/test.sh`, no `./gradlew` directo: prepara el SDK, la clave debug y los repositorios.
2. En local corré **solo** las pruebas del cambio: `scripts/test.sh` (= `changed`) o `scripts/test.sh MiClaseTest`.
   Si el cambio es solo documentación, no compiles Android (`changed` ya no corre nada en ese caso).
   «compiled, but no specific tests ran» no es «pruebas OK»: decilo así en el PR.
3. **No** corras `ci`, `all`, `advisory`, `isolated` ni `robolectric` salvo que el usuario lo pida. La validación
   completa es la de CI, no un paso previo a cada push.
4. No repitas una compilación o una prueba que ya pasó sobre el mismo código.
5. Después del push, mirá el job `test` del PR. Si falla, arreglá lo que falló (solo esas clases en local) y volvé a
   empujar. No se fusiona con checks obligatorios fallidos o pendientes. Una prueba bloqueante que falla no se arregla
   con `@Ignore`.
6. Si `advisory` muestra una falla relacionada con tu cambio, arreglala si es simple; si no, mencionala en el PR.
7. Pruebas nuevas: preferí una prueba chica de la lógica en JVM (sin Robolectric, sin textos de UI ni intents exactos).
   Como mucho una prueba de flujo con Robolectric por funcionalidad (va sola al nivel informativo). No pases pruebas
   del nivel informativo al bloqueante sin que el dueño lo pida.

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

## Fallas que ya pasaron

- **Compila en tu cabeza pero no en CI.** Correr las pruebas del cambio ya compila todo el módulo.
- **Lint.** `lintDebug` bloquea (con `app/lint-baseline.xml`). No se agregan hallazgos a la baseline: se corrige el
  código.
- **«Dispatchers.Main is used concurrently with setting it».** Usá `setMainForTest`/`resetMainForTest`, nunca
  `Dispatchers.setMain`/`resetMain` directo.
- **Pruebas que dependen del orden o del tiempo.** Cada clase pone los hooks globales que usa y los restaura en
  `@After`; ver [`docs/TESTING.md`](docs/TESTING.md).
