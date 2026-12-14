# Comprobaciones de Android en GitHub

El workflow **Android tests** corre en cada PR (no en el push a `main`: el PR ya
probó el commit de merge), y también se puede iniciar desde **Actions → Android
tests → Run workflow**. Ejecuta tres jobs en paralelo.

- **checks** comprueba el inventario, los scripts de verificación, el checksum de VAD, la bitácora y el relé.
  Compara los identificadores de la baseline con el primer padre del merge de prueba y rechaza toda alta.
- **test** ejecuta `scripts/test.sh blocking`, que incluye `assembleDebug`, `lintDebug` y las pruebas bloqueantes.
- **advisory** ejecuta `scripts/test.sh advisory`. Al correrlo a mano sobre `main` agrega cobertura JaCoCo.
  Solo admite el fallo de la tarea de pruebas si coinciden el total de casos y fallas de Gradle con los XML,
  todas las fallas son conocidas y el inventario está completo.

Ambas suites fuerzan únicamente la tarea de pruebas, conservan las cachés del SDK, Gradle y Robolectric, y
publican los XML. La instrumentación sigue separada y requiere un dispositivo o emulador. El APK debug se
publica si pasa `test`. La aprobación del PR requiere además los otros dos jobs.

## Protección de main

El 12 de diciembre de 2026, en `2f5b967`, GitHub informó `protected: false` y ninguna regla activa para `main`.
La consulta administrativa de protección devolvió HTTP 403. Un workflow por sí solo no impide fusionar.

1. En **Settings → Rules → Rulesets**, creá o editá una regla activa de rama para `main`.
2. Exigí PR y **Require status checks to pass**. Seleccioná **checks**, **test** y **advisory** del workflow
   **Android tests**, con GitHub Actions como origen. Exigí que la rama esté actualizada antes de fusionar.
3. Revisá las excepciones de bypass. En un PR reciente comprobá que los tres figuren como obligatorios
   y que una falla o un resultado pendiente impida fusionar. Verificá las reglas con
   `gh api repos/ravacholin/Insto/rules/branches/main`.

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

## Puerta del release

Un APK que compila no es una versión validada. El 14 de diciembre de 2026 `main` seguía sin reglas
(`gh api repos/ravacholin/Insto/rules/branches/main` devolvió `[]`) y los PR #298, #299 y #300 se fusionaron con
`advisory` en rojo (11, 8 y 18 fallas nuevas); los tres se publicaron igual como release firmado.

Desde entonces el job `gate` de **Android release firmado** corre `scripts/release-gate.sh` antes de compilar. Exige
que la corrida más reciente de **Android tests** para el último commit del PR que produjo el commit de `main`
(o una corrida manual sobre ese mismo commit) haya terminado con `success` y con `checks`, `test` y `advisory` en
`success`. Una corrida parcial, cancelada, omitida o pendiente no cuenta, y una corrida verde anterior no tapa una
roja posterior. `bash scripts/test-release-gate.sh` lo prueba con un `gh` falso.

La puerta no reemplaza la protección de `main` descrita arriba: impide publicar, no fusionar. Si `main` avanzó
después de probar el PR, conviene correr **Android tests** a mano sobre `main` antes del release.

## Firma de distribución de Insto

El workflow manual **Android release firmado** se ejecuta desde `main`, después del job `gate`.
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
