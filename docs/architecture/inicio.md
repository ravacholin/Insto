# Inicio 2.0

## Punto de partida

Base revisada: `5154123880aced7bd66f60edc99a63dc6e5387b8`. El #232 unificó Inicio y la pill en la sesión del proceso.
El #233 consolidó el inicio del cronómetro al nombrarlo. El #234 agregó continuidad al rotar y al pasar de una ventana
a la otra, listas perezosas, navegación a la fila encontrada y deshacer en Notas. Al verificar el repositorio, #234 era
el PR más reciente. [#232](https://github.com/ravacholin/Insto/pull/232) · [#233](https://github.com/ravacholin/Insto/pull/233)
· [#234](https://github.com/ravacholin/Insto/pull/234)

## Rendimiento y arquitectura

- Inicio dibuja el compositor de `AssistSurface` con la misma sesión de la pill. Las pestañas observan los valores que
  usan, como la disponibilidad de acciones, los pendientes y los ejemplos. Los segundos se componen en AHORA.
- HOY actualiza la lectura local, el pronóstico de hoy y el de mañana de forma independiente. Las lecturas de calendario
  y reloj siguen eventos del sistema y del proceso. Se conservan datos del mismo día y ubicación cuando falla una
  actualización. Los pronósticos tienen actualización manual y vencen a los 30 min mientras HOY está visible.
- El servicio meteorológico comparte la descarga oficial por localidad, que ya incluye más de un día. Cada ventana
  conserva sus plazos. La última consulta que deja de esperar cancela la descarga en curso. La caché del servicio
  conserva su límite y sus claves de localidad.
- Bitácora y accesos rápidos se publican desde el controlador existente. Los botones vuelven a leer el comando guardado
  antes de ejecutarlo. Notas, escenas, rutinas y órdenes leen del mismo almacén que sus demás puntos de entrada.
- La búsqueda indexa los textos locales en segundo plano y actualiza los grupos según los flujos de sus almacenes.
  Ordena por coincidencia exacta, prefijo y relevancia por palabra. Acepta un cambio por palabra de cuatro letras o más,
  incluida la transposición de dos letras contiguas.

### Medición local de búsqueda

Temurin 21.0.9, Linux x86-64, AMD EPYC 9V74. Se comparó el filtro local de `main` con la implementación de
`InicioSearchIndex`, sobre tres grupos de 80 entradas generadas y 12 consultas en español. Se alternaron ocho bloques
de 60 consultas de cada variante tras 180 consultas de calentamiento. Ambos recorridos devolvieron hasta ocho filas por
grupo. Se midieron la normalización y el filtrado, con construcción del índice medida aparte.

| Búsqueda local | Muestras | p50 por consulta | p95 por consulta |
| --- | ---: | ---: | ---: |
| `main` | 480 | 407,35 µs | 724,03 µs |
| Inicio 2.0 | 480 | 38,69 µs | 67,55 µs |

La primera construcción del índice tomó 43,78 ms en ese proceso. Estas cifras corresponden al algoritmo en JVM.
`HOME_OPEN` requiere Android. La ejecución en la nube tenía ADB instalado y la lista de dispositivos estaba vacía.

### Medición de apertura y perfiles

En el mismo teléfono, instalá los APK de la base y del cambio, con la misma configuración y datos. Registrá como mínimo
20 aperturas frías desde el launcher, 20 aperturas con el proceso vivo y 20 traspasos desde la pill por versión. Sacá
p50 y p95 por escenario. En cada lote, guardá la métrica «Apertura de Inicio» en Centro de salud o extraé las muestras
`home_open` de `no_backup/voice-latency.json` con `adb shell run-as` en una variante debug. La métrica toma el lapso
desde `onCreate` hasta el primer pre-dibujo. Para los traspasos a una instancia existente que entran por
`onNewIntent`, usá una traza de frames que mida también la transición completa.

Se evaluó agregar generación de Baseline Profiles y Macrobenchmark. Insto ya incorpora ProfileInstaller. Se mantiene
la configuración habitual de Gradle porque el punto de partida requiere una medición comparable en un Android físico.
La evaluación en dispositivo contempla `StartupTimingMetric`, `FrameTimingMetric` y un recorrido que abra Inicio,
cambie de pestaña, busque y vuelva a la pill. El módulo de benchmark puede ejecutarse aparte del job habitual, con una
variante perfilable y medición con y sin el perfil derivado de esos recorridos.

## Robustez y regresiones

Cada dueño tiene su propio estado visible y la actividad recreada reclama su ID dentro del plazo de la sesión.
Los permisos conservan un único token de resultado por dueño y generación. Una devolución tardía de Android tras matar
el proceso no recupera el pedido anterior. El borrador de texto de Inicio se restaura cuando la sesión requerida está
libre. Los pedidos demorados reclaman la fila antes de volver a pasar por el camino de ejecución existente. Al guardar uno
con audio, se limpia el almacén antes de crear la copia para que quede disponible junto con el registro.

Los descartes de Para decidir respetan las expiraciones del dueño de cada pendiente. Un deshacer se aplica sobre los
datos actuales y se rechaza si el cambio posterior entra en conflicto. Las respuestas recuperables viven solo en
memoria de la sesión. Se excluyen los borradores de envío y las respuestas a contenido compartido.

## Estética y UX

HOY reserva líneas para los datos a medida que llegan y muestra procedencia y publicación del pronóstico en el detalle.
AHORA usa los dígitos monoespaciados, el progreso de los temporizadores y los mismos controles de la pill. Para decidir
muestra cada pendiente como fila propia. Los filtros de Bitácora proyectan el historial y el diario existentes. Los
favoritos se derivan de los accesos fijados. Las opciones de fila permiten volver a ejecutar, revisar, editar o eliminar
según la acción.

La validación en teléfono incluye el área táctil, TalkBack, texto al 130 % y 200 %, apertura del teclado de la pill,
rotación con el micrófono activo, vuelta desde pantalla bloqueada, cronómetro y temporizador con sus notificaciones,
movimiento reducido y captura compartida. También conviene comprobar un fallo de red con pronóstico anterior y un
cambio de permiso del calendario mientras Inicio está abierto.

## Validación automatizada

La corrida final ejecutó 124 pruebas JVM y Robolectric sin fallos ni omisiones. Incluyó el traspaso de la captura y de
una consulta en vuelo, recreación, permisos de un solo uso, reclamo concurrente de audio pendiente, descarga compartida
del SMN, búsqueda, filtros, navegación a 360 dp con fuente al 130 %, deshacer y regresiones de cronómetro,
temporizadores, notificaciones, teclado y captura. Pasaron `assembleDebug` y `lintDebug`. El APK debug 1.63.0
(`versionCode 93`) verificó su firma v2 con `apksigner`.
