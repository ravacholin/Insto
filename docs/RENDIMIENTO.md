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
| Apertura caliente de la pill | 150 ms | Centro de salud › Métricas y registros › «Apertura del asistente»; opcional: `StartupBenchmarks.pillWarm` | sin medir |
| Inicio de grabación | 200 ms | Centro de salud › «Micrófono disponible» | sin medir en un teléfono |
| Interpretación local | 50 ms | `PillPipelineBenchmarkTest.interpretacion` (JVM: ~0,23 ms por texto) | JVM solamente |
| Consulta de aprendizaje en memoria | 10 ms | `PillPipelineBenchmarkTest.correccion` (JVM: 0,11–0,20 ms) | JVM solamente |
| Despacho local sencillo | 100 ms | `PillPipelineBenchmarkTest.ejecucion` (JVM: 2–4 ms) | JVM solamente |
| Apertura caliente de Main | 500 ms | Centro de salud › «Apertura de Inicio»; opcional: `StartupBenchmarks.mainWarm` | sin medir |

Se registran p50, p90, p95 y p99 cuando hay muestras suficientes; Macrobenchmark los informa con 15 repeticiones.

### Medición JVM de la consolidación (2026-12-19)

`PillPipelineBenchmarkTest` (JVM + Robolectric, Linux de 4 núcleos, OpenJDK 21.0.13), `main` b18d493 contra la rama,
cada uno solo y alternados dos veces en la misma máquina. Mediana de 30 iteraciones (p90 entre paréntesis):

| Etapa | `main` (corridas 1 y 2) | rama (corridas 1 y 2) |
| --- | --- | --- |
| Interpretación local, 131 textos | 26,1 ms (40,7) · 29,4 ms (47,6) — 199 y 224 µs por texto | 23,2 ms (35,1) · 24,8 ms (37,4) — 177 y 190 µs por texto |
| Apertura simulada del ViewModel | 7,4 ms (11,6) · 6,1 ms (12,8) | 5,2 ms (9,0) · 7,2 ms (10,9) |
| Ejecución de un temporizador | 2,4 ms (3,2) · 3,2 ms (3,8) | 2,2 ms (3,9) · 3,1 ms (4,2) |

Lecturas locales del corpus: 66 de 131 en ambos. Las diferencias están dentro del ruido de la máquina: la conclusión es
que las reglas nuevas de interjecciones y rectificaciones no agregan un costo medible, no que algo se aceleró. No son
latencias de un teléfono. Una corrida junto con otras 134 pruebas dio el doble en las tres etapas, también en las que
no cambiaron: por eso se miden solas.

## Macrobenchmark y Baseline Profile

- **`app`, tipo de build `benchmark`:** el mismo R8 y los mismos recursos que release. Lo hace `profileable` un
  manifiesto propio (`app/src/benchmark/AndroidManifest.xml`) y se firma con la clave debug para instalarlo sin
  la clave de subida. Tiene **su propio id** (`com.aistudio.pingassist.qvrtkm.benchmark`) y se llama «Insto
  medición». Se instala al lado de tu Insto sin reemplazarlo ni tocar sus datos. No se distribuye: el release
  sigue siendo `assembleRelease`.
- **`:benchmark`, módulo `com.android.test`:**
  - `StartupBenchmarks` mide Main y la pill, en frío sin perfil, en frío con perfil y en caliente.
  - `BaselineProfileGenerator` recorre los mismos dos caminos.
  - Ninguno corre en CI ni en las suites JVM.
- **El perfil vigente** es `app/src/main/baseline-prof.txt`, escrito a mano: arranque, pill, captura de voz y
  proveedores (#248), y desde la etapa 5 también Main (`MainActivity`, Inicio, `AssistSurface`, `AssistantSession`,
  el panel) y los componentes Carbon. Se reemplaza por el generado solo después de que la comparación en el mismo
  teléfono muestre el beneficio.
- **Cómo verlo sin computadora:** Android compila el perfil al instalar desde Play o con `adb`, y en segundo plano
  cuando el teléfono está quieto y cargando. Compará la p50 de «Apertura de Inicio» en Centro de salud antes de la
  versión que lo trae y unos días después, con al menos 20 aperturas en cada tramo.

### Medición sin computadora (la principal)

Insto ya registra en el teléfono, durante el uso normal, la mediana y el p95 por día de cada etapa: apertura de la
pill y de Inicio, micrófono, transcripción, interpretación, despacho y verificación. Están en Centro de salud ›
Métricas y registros. Una captura de esa sección después de uno o dos días de uso alcanza para llenar la tabla.

### Cómo medir con Macrobenchmark (opcional, requiere una computadora)

1. Activá la depuración USB y conectá el teléfono (Android 13 o posterior). En la computadora, desde el repositorio:
   ```
   scripts/test.sh gradle :benchmark:connectedBenchmarkAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=com.example.benchmark.StartupBenchmarks
   ```
   Instala «Insto medición» al lado de tu Insto, que no cambia. Mide una instalación sin configurar: sin claves, sin
   permisos y sin datos. Es una medición de la apertura, no de los proveedores.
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

Al terminar podés desinstalar «Insto medición» desde Ajustes del teléfono.

## Pendiente

- Medir en el teléfono del dueño (todo lo de arriba marcado «sin medir»).
- Recorridos de entrada de texto, micrófono, órdenes locales, Actividad y desgrabador en `:benchmark`. Necesitan
  selectores de la interfaz verificados en un dispositivo; no se escribieron a ciegas.
- Memoria, hilos, CPU en reposo y red en segundo plano: Android Studio Profiler o `dumpsys` en el teléfono.
