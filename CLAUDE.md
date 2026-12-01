# Insto: reglas para trabajar en este repo

## CI: una puerta chica que bloquea, el resto solo informa

El workflow **Android tests** (`.github/workflows/android-tests.yml`) corre solo en los PR (no en cada push a `main`).
Tiene dos niveles:

- **Bloqueante (job `test`)**: compila (`assembleDebug`), `lintDebug` y las pruebas de lógica en JVM
  (`-PinstoTests=blocking`), más los chequeos rápidos (suma de la biblioteca VAD, Apps Script, relé).
- **Informativo (job `advisory`)**: las pruebas de flujo con Robolectric y las que escanean el código por reglas de
  estilo (`advisoryTestClasses` en `app/build.gradle.kts`). Sus fallas aparecen en el resumen del run, pero nunca
  ponen el PR en rojo ni mandan mails.

Reglas:

1. Antes de **cada** `git push`, corré `scripts/test.sh ci` (es exactamente la puerta bloqueante). Si falla, se
   arregla antes de empujar.
2. Una prueba bloqueante que falla se arregla (código o prueba desactualizada); no se le pone `@Ignore`.
3. Si el resumen del job `advisory` muestra una falla relacionada con tu cambio, arreglala si es simple. Si no lo es,
   mencionala en el PR y seguí: no frena el trabajo.
4. **No sumes pruebas frágiles.** Para un cambio nuevo preferí una prueba chica de la lógica (JVM, sin Robolectric,
   sin textos de UI ni intents exactos). Una prueba de flujo nueva con Robolectric va al nivel informativo
   automáticamente; no agregues más de una por funcionalidad.
5. No pases una prueba del nivel informativo al bloqueante sin que el dueño lo pida.

Durante el desarrollo alcanza con `scripts/test.sh` (solo lo relacionado con el cambio). `scripts/test.sh advisory`
corre el nivel informativo.

## Fallas que ya pasaron y cómo evitarlas

- **Compila en tu cabeza pero no en CI.** Errores de Kotlin (p. ej. argumentos con nombre en un tipo función)
  aparecen recién al compilar: `scripts/test.sh ci` compila todo.
- **Lint.** `lintDebug` bloquea (con `app/lint-baseline.xml`). No se agregan hallazgos nuevos a la baseline para
  silenciarlos: se corrige el código.
- **«Dispatchers.Main is used concurrently with setting it».** Usá `setMainForTest`/`resetMainForTest`, nunca
  `Dispatchers.setMain`/`resetMain` directo.
- **Maven Central responde 429.** `scripts/test.sh` usa el espejo de Google en la nube; no llames a `./gradlew`
  directo para la verificación final.
- **Pruebas que dependen del orden o del tiempo.** Ver las reglas de [`docs/TESTING.md`](docs/TESTING.md).

## Entorno

`scripts/test.sh` necesita Java 21 y el Android SDK (`platforms;android-36.1`, `build-tools;36.0.0`). Usa
`local.properties`, `ANDROID_HOME` o `/root/android-sdk` (donde lo instala el entorno en la nube), y crea solo la
clave debug efímera. Si Maven Central rechaza la conexión, usa el espejo de Google por su cuenta.
`scripts/test-phone-core.py` (`scripts/test.sh core`) sigue disponible para correr a mano sin el SDK, pero ya no está
en CI: esas mismas pruebas corren en la puerta bloqueante.
