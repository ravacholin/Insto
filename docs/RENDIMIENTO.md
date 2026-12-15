# Rendimiento: cómo se mide y con qué objetivos

Fase 2 del programa de consolidación (2026-12). Este documento separa las mediciones por entorno y explica cómo
obtener las de un teléfono. **Ninguna cifra de JVM o Robolectric se compara con un teléfono.**

## Entornos

| Entorno | Herramienta | Mide | Para qué sirve |
| --- | --- | --- | --- |
| JVM + Robolectric (CI y nube) | `PillPipelineBenchmarkTest` | apertura simulada del ViewModel, parser local, ejecución de un temporizador, consulta de correcciones | comparar commits en la misma máquina ([AUDITORIA-2026-12.md](AUDITORIA-2026-12.md)) |
| Teléfono o emulador | `:benchmark` (Macrobenchmark) | apertura fría y caliente de Main y de la pill (tiempo hasta la primera imagen y hasta la imagen completa) | latencia real; beneficio del Baseline Profile |
| Teléfono | contadores del Centro de salud (`VoiceLatency`, `ActionTrace`, «Fondo: …») | etapas de voz, verificación, espera de la cola de fondo | latencia de uso real, sin herramientas |

Un emulador sirve para comprobar que los recorridos andan, no para medir: sus tiempos no representan un teléfono.

## Presupuestos iniciales (sin validar en un teléfono)

| Operación | Objetivo | Cómo se mide | Estado |
| --- | --- | --- | --- |
| Apertura caliente de la pill | 150 ms | `StartupBenchmarks.pillWarm` (`timeToInitialDisplayMs`) | sin medir |
| Inicio de grabación | 200 ms | `VoiceLatency` (Centro de salud) | sin medir en un teléfono |
| Interpretación local | 50 ms | `PillPipelineBenchmarkTest.interpretacion` (JVM: ~0,23 ms por texto) | JVM solamente |
| Consulta de aprendizaje en memoria | 10 ms | `PillPipelineBenchmarkTest.correccion` (JVM: 0,11–0,20 ms) | JVM solamente |
| Despacho local sencillo | 100 ms | `PillPipelineBenchmarkTest.ejecucion` (JVM: 2–4 ms) | JVM solamente |
| Apertura caliente de Main | 500 ms | `StartupBenchmarks.mainWarm` | sin medir |

Se registran p50, p90, p95 y p99 cuando hay muestras suficientes; Macrobenchmark los informa con 15 repeticiones.

## Macrobenchmark y Baseline Profile

- **`app`, tipo de build `benchmark`:** el mismo R8 y los mismos recursos que release. Lo hace `profileable` un
  manifiesto propio (`app/src/benchmark/AndroidManifest.xml`) y se firma con la clave debug para instalarlo sin
  la clave de subida. No se distribuye: el release sigue siendo `assembleRelease`.
- **`:benchmark`, módulo `com.android.test`:**
  - `StartupBenchmarks` mide Main y la pill, en frío sin perfil, en frío con perfil y en caliente.
  - `BaselineProfileGenerator` recorre los mismos dos caminos.
  - Ninguno corre en CI ni en las suites JVM.
- **El perfil vigente** es `app/src/main/baseline-prof.txt`, escrito a mano en #248: arranque, pill, captura de voz
  y proveedores. **No cubre Main** (`MainActivity`, Inicio). Se reemplaza por el generado solo después de que la
  comparación en el mismo teléfono muestre el beneficio.

### Cómo medir en tu teléfono

1. Activá la depuración USB y conectá el teléfono (Android 13 o posterior). En la computadora, desde el repositorio:
   ```
   scripts/test.sh gradle :benchmark:connectedBenchmarkAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=com.example.benchmark.StartupBenchmarks
   ```
   Instala la versión `benchmark` de Insto (convive con la tuya solo si la desinstalás antes: es el mismo id con otra
   firma; hacé un respaldo antes).
2. Los resultados quedan en `benchmark/build/outputs/connected_android_test_additional_output/`, en JSON. Copiá
   las medianas y los p90 a la tabla de presupuestos de arriba, con el modelo del teléfono y la versión de Android.
3. Para generar el perfil:
   ```
   scripts/test.sh gradle :benchmark:connectedBenchmarkAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=com.example.benchmark.BaselineProfileGenerator
   ```
   Reemplazá `app/src/main/baseline-prof.txt` por el archivo `*-baseline-prof.txt` generado. Volvé a correr el paso 1
   y quedate con el perfil nuevo solo si `…ColdWithProfile` mejora contra `…ColdWithoutProfile` y contra la medición
   anterior.

## Pendiente

- Medir en el teléfono del dueño (todo lo de arriba marcado «sin medir»).
- Recorridos de entrada de texto, micrófono, órdenes locales, Actividad y desgrabador en `:benchmark`. Necesitan
  selectores de la interfaz verificados en un dispositivo; no se escribieron a ciegas.
- Memoria, hilos, CPU en reposo y red en segundo plano: Android Studio Profiler o `dumpsys` en el teléfono.
