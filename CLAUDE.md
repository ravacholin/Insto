# Insto: reglas para trabajar en este repo

## Antes de cada push: `scripts/test.sh ci` en verde

GitHub corre en cada PR el workflow **Android tests** (`.github/workflows/android-tests.yml`). Para que no falle:

1. Antes de **cada** `git push`, corré `scripts/test.sh ci`. Hace exactamente lo mismo que el workflow: suma de la
   biblioteca VAD, Apps Script de la bitácora, pruebas del relé, todas las pruebas unitarias, `assembleDebug` y
   `lintDebug`. Si además tocaste algo de `scripts/test-phone-core.py` o de los archivos que lista, corré
   `scripts/test.sh core` (es el job `core` del workflow).
2. Si algo falla, se arregla antes de empujar. No se empuja en rojo «para ver qué dice CI».
3. No se saltea, desactiva, borra ni se pone `@Ignore` a una prueba para que pase. Si una prueba es inestable, se
   encuentra la causa (carrera, reloj real, estado global sin restaurar) y se arregla.
4. Después del push, mirá el resultado del workflow en el PR. No des el trabajo por terminado con el check en rojo.

Durante el desarrollo alcanza con `scripts/test.sh` (solo lo relacionado con el cambio); `ci` es la puerta final.

## Fallas que ya pasaron y cómo evitarlas

- **Compila en tu cabeza pero no en CI.** Errores de Kotlin (p. ej. argumentos con nombre en un tipo función)
  aparecen recién al compilar: `scripts/test.sh ci` compila todo.
- **Lint.** `lintDebug` bloquea (con `app/lint-baseline.xml`). No se agregan hallazgos nuevos a la baseline para
  silenciarlos: se corrige el código.
- **Archivo nuevo en el núcleo sin Android.** `scripts/test-phone-core.py` compila una lista explícita de archivos.
  Si un archivo de esa lista empieza a usar otro archivo nuevo, agregalo a la lista o el job `core` no compila.
- **`NoBlockingCallsInProductionTest`.** Un `Thread.sleep` nuevo en producción rompe esta prueba: evitalo o
  justificá la excepción en su lista.
- **«Dispatchers.Main is used concurrently with setting it».** Usá `setMainForTest`/`resetMainForTest`, nunca
  `Dispatchers.setMain`/`resetMain` directo.
- **Maven Central responde 429.** `scripts/test.sh` usa el espejo de Google en la nube; no llames a `./gradlew`
  directo para la verificación final.
- **Pruebas que pasan solo según el orden.** Cada clase configura los hooks globales que usa y los restaura en
  `@After`. Si tocaste hooks o singletons, corré también `scripts/test.sh isolated`.
- **Pruebas que dependen del orden o del tiempo.** Ver las reglas de [`docs/TESTING.md`](docs/TESTING.md).

## Entorno

`scripts/test.sh` necesita Java 21 y el Android SDK (`platforms;android-36.1`, `build-tools;36.0.0`). Usa
`local.properties`, `ANDROID_HOME` o `/root/android-sdk` (donde lo instala el entorno en la nube), y crea solo la
clave debug efímera. Si Maven Central rechaza la conexión, usa el espejo de Google por su cuenta.
Si el SDK no está, instalalo antes de cambiar código; no empujes sin haber corrido `ci`.
