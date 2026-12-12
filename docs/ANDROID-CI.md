# Comprobaciones de Android en GitHub

El workflow **Android tests** corre en cada PR (no en el push a `main`: el PR ya
probó el commit de merge), y también se puede iniciar desde **Actions → Android
tests → Run workflow**. Tiene tres jobs:

- **checks** (rápido, sin el SDK de Android): suma de control de la biblioteca
  VAD, el Apps Script de la bitácora (`scripts/test-bitacora-gs.js`) y las
  pruebas del relé.
- **test** (bloqueante, después de **checks**): `-PinstoTests=blocking
  testDebugUnitTest assembleDebug lintDebug`. Compila, ejecuta lint y comprueba la lógica y los recorridos Android seleccionados.
- **advisory** (después de **test**): el resto de los recorridos de Robolectric y las pruebas que escanean código
  (`advisoryTestClasses`). Las fallas conocidas de `app/src/test/advisory-baseline.txt` aparecen en el resumen y no
  ponen el job en rojo; una falla nueva sí (ver «Baseline del nivel informativo» en `TESTING.md`). Para que bloquee
  la fusión, el dueño lo marca como check obligatorio. Al correrlo a mano sobre `main` suma la cobertura JaCoCo.

El artefacto `insto-debug-apk` se publica si el job bloqueante completó todas sus verificaciones.
El resumen de cada suite distingue un problema de entorno, compilación, lint o una prueba que produjo un fallo.
Ambos jobs reutilizan paquetes del SDK, el caché de Gradle y las imágenes de Robolectric. Cada suite tiene su propia
clave de imágenes para que el conjunto informativo pueda agregar los SDK que usa.

## Exigir el check para fusionar a main

1. Esperá a que **Android tests** se ejecute en un PR reciente para que GitHub
   ofrezca el check en la lista.
2. En **Settings → Branches**, creá o editá la regla de protección de `main`.
3. Activá **Require status checks to pass before merging** y seleccioná el check
   **test** del workflow **Android tests**, con GitHub Actions como origen.
4. Guardá la regla. En un PR hacia `main`, verificá que el check figure como
   requerido en la sección de merge.

## Verificación local sin el workflow

No hace falta antes de cada push: el PR ya corre la validación completa, y en local alcanza con las pruebas del cambio
(ver [`../AGENTS.md`](../AGENTS.md)). Para reproducir un job de CI cuando se pide, con el Android SDK
(`platforms;android-36.1`, `build-tools;36.0.0`) en `local.properties`, la misma clave de firma debug efímera que crea
el workflow y Java 21:

```sh
scripts/test.sh ci         # la puerta bloqueante: checks, pruebas de lógica, assembleDebug y lintDebug
scripts/test.sh advisory   # el job advisory: flujos con Robolectric y reglas de código
```

Ver [`TESTING.md`](TESTING.md) para elegir qué pruebas correr y por qué fallaban en algunos entornos.

La compilación release necesita la clave de distribución. Para verificarla sin ella, sin tocar la configuración,
alcanza con una clave efímera indicada por las variables que ya lee el build (`KEYSTORE_PATH`, `STORE_PASSWORD`,
`KEY_PASSWORD`); el APK resultante no es distribuible. Ver
[`architecture/reliability-refactor.md`](architecture/reliability-refactor.md) para las pruebas nuevas y las que
requieren un dispositivo.

## Firma de distribución de Insto

El workflow manual **Android release firmado** se ejecuta desde `main`.
Comprueba el certificado antes de compilar y verifica la firma del APK
antes de guardar el artefacto `insto-release-apk`.

El SHA-256 del certificado es
`4F:CE:25:47:DD:FC:C4:6F:66:23:BA:7D:D7:4D:A8:7F:C2:F0:9F:43:1F:37:4C:29:B0:7C:A2:A7:A8:E9:D6:6C`.
Omniremote usa esa huella para autorizar a Insto.
Los APK firmados con este certificado pueden actualizarse entre sí
si el identificador de la app coincide y la versión permite la actualización.

Configurá una sola vez los secretos de repositorio de GitHub Actions
`INSTO_RELEASE_KEYSTORE_B64` y `INSTO_RELEASE_KEYSTORE_PASSWORD`. En una
terminal autenticada con permisos de administración del repositorio, desde
la carpeta privada que contiene el keystore y su contraseña:

```sh
base64 < insto-release.p12 | gh secret set INSTO_RELEASE_KEYSTORE_B64 --repo ravacholin/Insto
gh secret set INSTO_RELEASE_KEYSTORE_PASSWORD --repo ravacholin/Insto < passphrase
```

Guardá el keystore cifrado y su contraseña por separado. La compilación
local de distribución usa el mismo archivo mediante `KEYSTORE_PATH` y
la misma contraseña para `STORE_PASSWORD` y `KEY_PASSWORD`.
