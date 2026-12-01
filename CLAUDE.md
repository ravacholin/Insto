# Insto: reglas para trabajar en este repo

## Pruebas: lo justo localmente, la puerta completa es el CI de GitHub

GitHub corre en cada PR el workflow **Android tests** (`.github/workflows/android-tests.yml`): todas las pruebas,
`assembleDebug`, `lintDebug` y el job `core`. Esa es la verificación completa; no se repite localmente.

1. Localmente corré **solo** las pruebas del cambio: `scripts/test.sh changed` (el valor por defecto) o las clases
   puntuales (`scripts/test.sh MiClaseTest`). Alcanza con que compile y pasen esas.
2. **No** corras `scripts/test.sh ci`, `all`, `isolated` ni `robolectric` salvo que el usuario lo pida: tardan mucho
   y gastan tokens. No hagas trazas ni depuraciones largas de pruebas ajenas al cambio sin preguntar.
3. Después del push, mirá el resultado del workflow en el PR. Si falla, se arregla lo que falló (solo esas clases
   localmente) y se vuelve a empujar.
4. No se saltea, desactiva, borra ni se pone `@Ignore` a una prueba para que pase. Si una prueba es inestable, se
   encuentra la causa (carrera, reloj real, estado global sin restaurar) y se arregla.

## Fallas que ya pasaron y cómo evitarlas

- **Compila en tu cabeza pero no en CI.** Errores de Kotlin (p. ej. argumentos con nombre en un tipo función)
  aparecen recién al compilar: correr las pruebas del cambio ya compila todo el módulo.
- **Lint.** `lintDebug` bloquea (con `app/lint-baseline.xml`). No se agregan hallazgos nuevos a la baseline para
  silenciarlos: se corrige el código.
- **Archivo nuevo en el núcleo sin Android.** `scripts/test-phone-core.py` compila una lista explícita de archivos.
  Si un archivo de esa lista empieza a usar otro archivo nuevo, agregalo a la lista o el job `core` no compila.
- **`NoBlockingCallsInProductionTest`.** Un `Thread.sleep` nuevo en producción rompe esta prueba: evitalo o
  justificá la excepción en su lista.
- **«Dispatchers.Main is used concurrently with setting it».** Usá `setMainForTest`/`resetMainForTest`, nunca
  `Dispatchers.setMain`/`resetMain` directo.
- **Maven Central responde 429.** `scripts/test.sh` usa el espejo de Google en la nube; no llames a `./gradlew`
  directo.
- **Pruebas que pasan solo según el orden.** Cada clase configura los hooks globales que usa y los restaura en
  `@After`.
- **Pruebas que dependen del orden o del tiempo.** Ver las reglas de [`docs/TESTING.md`](docs/TESTING.md).

## Entorno

`scripts/test.sh` necesita Java 21 y el Android SDK (`platforms;android-36.1`, `build-tools;36.0.0`). Usa
`local.properties`, `ANDROID_HOME` o `/root/android-sdk` (donde lo instala el entorno en la nube), y crea solo la
clave debug efímera. Si Maven Central rechaza la conexión, usa el espejo de Google por su cuenta.
Si el SDK no está, instalalo antes de correr pruebas.
