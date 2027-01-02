# Clima del SMN: temperatura, lluvia y pronóstico

Insto resuelve las consultas meteorológicas en el teléfono. Usa el Servicio Meteorológico Nacional (SMN)
y, como respaldo nombrado, Open-Meteo.

| Intent | Acción | Fuente |
| --- | --- | --- |
| `weather_temperature` | `PlatformAction.WEATHER_TEMPERATURE` (con `argument = "feels_like"` si se pregunta por la sensación térmica) | Datos abiertos «Estado del tiempo presente» (`tiepre`) |
| `weather_rain` | `PlatformAction.WEATHER_RAIN` | API `ws1` del SMN, pronóstico por localidad |
| `weather_forecast` | `PlatformAction.WEATHER_FORECAST` con `argument = "today"`, `"tomorrow"`, `"weekend"` o una fecha `yyyy-MM-dd` | `ws1`, el modelo numérico del SMN (`pron5d`) y Open-Meteo, en ese orden de preferencia |

**Tres tarjetas y un solo lugar (1.105.0).** Hoy («Clima»), mañana y lluvia. `WeatherQueries.cards` responde temperatura,
sensación y pronóstico con `WeatherCard`, con los números enteros de la portada; la pregunta decide solo `spoken`. La primera
emisión espera lo preguntado y la temperatura; si falta el resto del día, una segunda completa la misma tarjeta. La lluvia y las
preguntas particulares conservan su respuesta, con un botón «Clima» para volver.

- **Lugar:** `deviceTarget` guarda un punto y un nombre para todas las lecturas. Cambian juntos cuando el teléfono se aleja
  `placeMoveKm` (5 km), y `locationUpdates` avisa a la portada. `SmnWeatherReply.place` lleva ese nombre: ni la estación ni la
  localidad de `ws1` lo reemplazan (`WeatherPlace.own`). La estación figura aparte, como origen de la medición.
- **Lecturas:** `DeviceWeatherQueries.answers` publica cada lectura vigente del lugar propio y la portada la toma.
  `WeatherCard.dayText` dice un día en una línea y `WeatherCard.source` nombra las fuentes, en la portada y en la tarjeta.
- **Fuente estable:** si `ws1` no contesta, el pronóstico y la lluvia conservan el último oficial del lugar durante 6 horas
  antes de pasar al modelo o a Open-Meteo.

**Otros días y el fin de semana (1.106.0).** `ForecastDay` suma una fecha de hasta `AHEAD` (7) días desde hoy y el fin de
semana (sábado y domingo, un renglón por día; dicho un sábado incluye hoy, dicho un domingo es solo hoy). `today` y `tomorrow`
guardados se leen igual. El orden de fuentes, las descargas y las cachés son los mismos; Open-Meteo pide 8 días. Más lejos, o si
ninguna fuente tiene ese día, se dice. Para otro día la tarjeta sale con lo pedido y la temperatura de ahora la completa
después, sin cambiar lo que se dijo. Más allá de mañana no se agregan los avisos ni la lluvia por hora.

**Último dato de Insto Main (1.106.0).** `weather-cover.json` guarda la última lectura buena de la portada, para mostrarla en
gris y con su antigüedad al abrir: la temperatura hasta 12 horas, el pronóstico solo si es de la misma fecha, y nada si cambió
el modo o la localidad habitual. No pasa por `DeviceWeatherQueries.answers`: no llega a avisos, reglas, tarjetas ni voz. Con la
portada visible se reintenta una vez cuando vuelve una red validada y, si falló la fuente, a los 2, 5 y 10 minutos; `SmnCooldown`
manda. Fuera de pantalla no hay reintentos ni callbacks de red.

Las tres aceptan un `content` opcional con el lugar («rosario, santa fe»). Las consultas y el
manejo de modos se interpretan de forma local. Instinct puede proponerlas por su canal habitual.
El resultado se muestra en el panel de Insto y el acuse registra el estado de ejecución.

**Un solo camino para todos los lugares.** La localidad habitual, una localidad nombrada, la
posición del teléfono (Adaptativo) y Viaje se resuelven a un mismo `WeatherPlace` (nombre,
estación del `tiepre`, localidad de `ws1` y coordenadas) y pasan por las mismas fuentes,
respaldos y textos. Capital Federal ya no es un caso especial: es solo el valor inicial de la
localidad habitual, resuelto con el catálogo de estaciones como cualquier otra.

**Respaldo:** si el SMN no responde (caído, bloqueado, sin medición vigente o pronóstico
viejo), Insto consulta Open-Meteo (`api.open-meteo.com`, gratis y sin clave) con las
coordenadas del lugar consultado y lo dice en la respuesta: «Según Open-Meteo (el SMN no está
respondiendo), en Córdoba hay 24,4 grados (dato de las 15:00)…». Solo si fallan los dos
aparece «Ni el SMN ni Open-Meteo respondieron ahora. Probá de nuevo en unos minutos.»

**Coordenadas.** Para el teléfono (Adaptativo y Viaje) se envían a Open-Meteo las coordenadas
de la posición, con cuatro decimales; para una localidad, las del catálogo. La privacidad de las
coordenadas ya no es un requisito de esta función. Al SMN no se le envían coordenadas: la
estación y la localidad se eligen en el teléfono.

**Caída del SMN (20/11/2026):** `ssl.smn.gob.ar` devolvió HTTP 503 «No server is available to
handle this request». Cloudflare inyecta en esa página un script `/cdn-cgi/challenge-platform/`,
que antes se interpretaba como bloqueo y activaba 30 minutos de espera. Ahora un 5xx sin desafío
real es `UNAVAILABLE`: no hay espera y la próxima consulta vuelve a intentar con el SMN. La respuesta es texto en la superficie del asistente flotante: no se abre el
navegador, no se envía nada a WhatsApp y no hay lectura en voz alta (Insto no tiene TTS).

## Estado de verificación (20/11/2026)

| Punto | Estado |
| --- | --- |
| `tiepre`: GET simple, HTTP 200, ZIP de 3 KB, sin token ni bloqueo | **Verificado en vivo** |
| `tiepre`: Windows-1252, CRLF, sin encabezado, `;`, 10 columnas, ` / ` final | **Verificado.** Además: la primera línea no empieza con espacio y hay temperaturas enteras (`24`) |
| `tiepre`: horas distintas por fila (09:00, 11:00, 12:00 y filas del día anterior a las 21:00) | **Verificado** |
| Estación «Buenos Aires» = Observatorio Central | **No verificado por clave.** El listado oficial de estaciones (`?dato=estaciones`) tiene «BUENOS AIRES OBSERVATORIO» (Capital Federal, OACI SABA) y «AEROPARQUE AERO», pero no comparte una clave con `tiepre`. Por eso la respuesta usa el nombre tal cual aparece en el archivo: «Buenos Aires». |
| Portada `www.smn.gob.ar` con un User-Agent honesto | **HTTP 403 «Attention Required! \| Cloudflare»** desde el entorno de desarrollo (datacenter). No apareció el patrón del token. No se insistió. |
| Token anónimo, `ws1/forecast`, estructura del JSON, ID 4864 = «Capital Federal» | **No verificado.** El parser sigue la estructura que describen clientes independientes y el fixture `app/src/test/resources/smn/forecast-4864.unverified.json` está marcado como no verificado. |
| Comportamiento desde un celular con IP argentina | **No verificado.** Si Cloudflare también bloquea ahí, la consulta de lluvia responde «El SMN no permitió la consulta automática del pronóstico en este momento.» y se detiene. |

La temperatura funciona sin depender de la portada ni del token.

## Frases

Se reconocen oraciones completas, con tuteo o voseo, acentos, signos de pregunta, «por
favor» y fórmulas como «¿podés decirme…?», «quiero saber…», «decime si…».

- **Temperatura:** «temperatura», «¿qué temperatura hace?», «¿cuál es la temperatura?»,
  «¿cuántos grados hace?», «¿cómo está la temperatura?», «decime la temperatura»,
  «¿qué temperatura hay en Buenos Aires?».
- **Sensación térmica:** «sensación térmica», «¿cuál es la sensación térmica?».
- **Lluvia:** «lluvia», «¿va a llover?», «¿va a llover hoy?», «¿qué probabilidad de lluvia
  hay?», «probabilidad de lluvia», «¿hay pronóstico de lluvia?», «¿va a llover en las
  próximas horas?», «¿qué chances de lluvia hay?», «decime si va a llover», «¿cómo viene la
  lluvia para las próximas horas?».

**No activan** la consulta: «lluvia de ideas», «explicame qué es la sensación térmica» (va
como consulta general), «escribí un cuento sobre la lluvia», «no consultes la temperatura»,
«quiero cambiar el formato de temperatura», «si llueve…» (es una condición), «qué calor
hace» (es una exclamación).

- **Pronóstico:** «clima», «el clima de mañana», «clima en Rosario», «¿cómo está el clima?», «pronóstico de hoy», «pronóstico de mañana», «el pronóstico para mañana»,
  «pronóstico» (es el de hoy), «¿qué tiempo hace hoy?», «¿qué tiempo va a hacer mañana?», «¿cómo va a
  estar el tiempo mañana?» y «¿va a llover mañana?» (que es el pronóstico de mañana, no la ventana de
  seis horas). Todas aceptan «en {lugar}» antes o después del día: «¿qué tiempo hace mañana en
  Rosario, Santa Fe?».
- **Localidad habitual:** «guardá Córdoba, Córdoba como localidad habitual del clima» o «usá Rosario
  como mi ubicación habitual» (operación `save_home`).

- **Otros días (1.106.0):** «clima el sábado», «para el jueves 31», «pasado mañana», «el finde», «el viernes en Mar del
  Plata», «¿va a llover el sábado?». Un día, una fecha, una parte del día o un feriado nunca queda como lugar; «en casa» es la
  localidad habitual.

**Localidades explícitas.** «¿Qué temperatura hace en Córdoba?» y «¿Va a llover en Rosario,
Santa Fe?» se resuelven para la localidad nombrada. El pasado, un día a más
de 7 días y partes del día fuera de la ventana de seis horas siguen fuera de alcance. Para la
temperatura y la lluvia sueltas, «mañana» da el aviso de alcance, que ahora remite al pronóstico:
«La probabilidad de lluvia del SMN es para las próximas horas. Para un día completo, pedí el
pronóstico de ese día.»

**No activan** el pronóstico: «mañana a las 8 poneme una alarma», «lluvia de ideas», «qué tiempo
hace» sin día (va a la ruta general), «recordame mañana el pronóstico», «el tiempo pasa volando».

`«Decime si va a llover»` es una pregunta indirecta: `RequestSafetyPolicy.rejection` no la
trata como condición. Cualquier otra frase con «si» sigue el control habitual.

## Ubicación meteorológica

- **Habitual**, el modo inicial, consulta la localidad guardada sin leer la ubicación de Android.
  Capital Federal es el valor inicial. Para cambiarla: **Ajustes → SMN y clima → Localidad
  habitual** (campo de texto, «Córdoba, Córdoba», y **Guardar**), por voz («guardá Córdoba, Córdoba
  como localidad habitual del clima») o consultando otra localidad y eligiendo **Guardar esta
  localidad como habitual** en el menú de ubicación. Las tres usan la misma resolución que una
  consulta con lugar (catálogo de estaciones y, si no alcanza, localidades del SMN) y muestran la
  localidad resuelta o «No encontré esa localidad del SMN». **Volver a Capital Federal** restaura
  el valor inicial. La misma sección muestra el modo actual con un selector (Habitual, Adaptativo,
  Viaje); cambiar el modo o la localidad desde Ajustes no hace ninguna consulta del clima.
- **Adaptativo** reutiliza una posición reciente de Android y solicita una posición puntual si
  hace falta.
- **Viaje** conserva la estación mientras el desplazamiento desde su selección sea menor que
  15 km y siga ofreciendo una observación vigente. Reevalúa al consultar. El menú ofrece
  viajes de 24 horas, 7 días o sin vencimiento. También podés decir «Activá el modo viaje
  durante dos horas» o «Activá el modo viaje hasta el martes». Para un día de la semana,
  el viaje termina al comienzo de la próxima ocurrencia de ese día en la zona horaria del teléfono.
  Tanto el vencimiento como «Desactivá el modo viaje» restauran el modo anterior.

El toque corto en **Ubicación** actualiza la posición; en Habitual, además, pasa a Adaptativo (1.105.0). El toque prolongado abre el
selector de modos. La tarjeta muestra la zona usada, la estación que midió la temperatura,
las antigüedades disponibles y la fecha de vencimiento. El botón **Actualizar** sigue
actualizando los datos meteorológicos de la consulta.

`WeatherLocationPolicy` centraliza la vigencia de la posición (10 minutos), el desplazamiento
para revisar la estación (15 km), el límite para una nueva posición (3 segundos), la pausa
tras un intento fallido (30 segundos) y el radio máximo de selección de estación (150 km).
Viaje se restaura por el vencimiento persistido, al leer el modo, también después de un
reinicio. El archivo privado queda fuera de las copias de seguridad de Android y conserva el
modo, la ubicación habitual por separado, la última posición redondeada y los resultados
meteorológicos recientes. Android admite permiso aproximado y preciso. Las condiciones
programadas de Instinct pueden usar una posición reciente disponible y nunca solicitan una nueva.

La temperatura cruza `tiepre` con el catálogo local de estaciones georreferenciadas del SMN.
Para los pronósticos en viaje, usa el catálogo de localidades del mapa del SMN y elige
la más cercana en el teléfono. Para consultas por ciudad, busca por nombre si hace falta. La selección de estación no
depende de un modelo ni transmite coordenadas al SMN. Si Android o el SMN
no responden, el panel identifica una ubicación sin verificar o una lectura anterior, según
corresponda. Una lectura guardada de otra zona no se reutiliza para la posición actual.

Las condiciones programadas de Instinct («si llueve», «si hace más de N grados») usan la
localidad habitual guardada en modo Habitual, con el mismo camino y el mismo respaldo.

El catálogo incluido deriva del [Listado de estaciones meteorológicas del SMN](https://datos.gob.ar/ar/dataset/smn-listado-estaciones-meteorologicas-smn/archivo/smn_9.1),
publicado bajo [CC BY 2.5 Argentina](https://creativecommons.org/licenses/by/2.5/ar/).

### Verificación en un dispositivo físico

1. Instalá una compilación debug y consultá «¿Qué temperatura hace acá?» en Habitual.
   Verificá que Android no pida acceso a la ubicación y que figure la localidad guardada.
2. Mantené presionado **Ubicación**, activá Adaptativo y concedé solo la ubicación aproximada.
   Consultá temperatura, tocá **Ubicación** y verificá la edad de la posición y el nombre de la estación.
3. Activá Viaje e iniciá un desplazamiento entre ciudades con estaciones del SMN. Volvé a
   consultar el clima después de recorrer más de 15 km. En el mismo modo, consultá por una
   ciudad explícita y luego por «acá». Verificá que cada respuesta indique su lugar.
4. Decí «Activá el modo viaje durante un minuto». Cerrá Insto o reiniciá el teléfono y
   consultá «¿Qué ubicación estás usando para el clima?» después del vencimiento.
   Verificá que haya vuelto al modo anterior y que la ubicación habitual siga disponible.
5. Guardá una lectura, quitá el permiso o apagá la ubicación y repetí la consulta.
   Activá también modo avión y revisá que el dato anterior muestre origen y antigüedad.
6. Enviá desde Instinct `#insto activá el modo viaje hasta el martes`, abrí la propuesta
   y verificá el vencimiento en Insto. Comprobá que el acuse contenga el estado de ejecución.

## Respuestas

Coma decimal, nombre de estación o localidad tal cual lo publica el SMN, hora de la
medición o del período y atribución «Según el SMN» o «SMN».

**Temperatura** (`tiepre`):

- «Según el SMN, en Buenos Aires hay 27,6 grados (medición de las 11:00). La sensación térmica es de 28,2.»
- Si el archivo dice `No se calcula`: «Según el SMN, en Buenos Aires hay 25,7 grados (medición de las 11:00).»
  Si la pregunta era por la sensación térmica: «El SMN no calcula la sensación térmica para Buenos Aires en la medición de las 11:00.»
- Si el campo falta o es inválido: «El SMN no informa la sensación térmica para Buenos Aires en este momento.»
- Si la fila tiene más de tres horas: «La última medición del SMN para Buenos Aires es de hace más de tres horas; no la informo como temperatura actual.»
- Se conserva la precisión publicada: `24` se dice «24», `27.6` se dice «27,6».

Nunca se calcula una sensación térmica propia ni se usan temperaturas del pronóstico
(mínima, máxima o por período) como temperatura actual.

**Lluvia** (`ws1`): la ventana es de **6 horas desde la consulta**. Es una decisión de
experiencia de usuario, no una resolución del SMN. Se informan los bloques publicados que se
superponen con la ventana, como máximo dos, con sus límites originales:

- «Según el SMN, en Capital Federal, para esta tarde (12 a 18) hay entre un 40 y un 70 por ciento de probabilidad de precipitaciones. Para la noche (18 a 24), entre un 10 y un 40 por ciento.»
- Valor publicado cero: «En Capital Federal, para esta mañana (6 a 12), el SMN indica un cero por ciento de probabilidad de precipitaciones.»
- Cruce de medianoche: «… Para mañana a la madrugada (0 a 6), entre un cero y un 10 por ciento.»
- Sin porcentaje verificable: «El SMN no informa una probabilidad de precipitaciones para Capital Federal en las próximas horas.»
- Bloqueo o límite: «El SMN no permitió la consulta automática del pronóstico en este momento.»
- Otro fallo: «No pude consultar el pronóstico actualizado del SMN.»

Prohibido y cubierto por tests: promediar rangos o usar su punto medio; deducir la
probabilidad de `rain06h` (milímetros), de la descripción, la humedad o la nubosidad; tratar
un dato ausente como cero; decir «no va a llover» por falta de datos. `Exact` solo se usa si
el rango publicado tiene `min == max`. El arreglo original se conserva en `originalRange`.

Si `location` no trae nombre, la respuesta dice «la localidad 4864 del SMN»; nunca lo
reemplaza por «Buenos Aires».

## Pronóstico de hoy y de mañana

`WEATHER_FORECAST` muestra una tarjeta (`InfoAnswer.Kind.FORECAST`):

- **Dato:** «13–30 °C» (mínima–máxima). Si falta la mínima (hoy `ws1` puede publicar
  `temp_min: null`) se muestra solo «máx. 30 °C»; nunca se inventa. Un dato ausente no es cero.
- **Leyenda:** «hoy, sáb 5/12 · Capital Federal» (día en la zona del SMN, sin `java.time`).
- **Ícono:** el cielo publicado (`weatherCondition(description)`): para hoy, el de la primera
  franja que falta; para mañana, el de la tarde.
- **Filas por franja** (madrugada, mañana, tarde, noche) con temperatura, cielo y lluvia, y
  viento y humedad como nota cuando `ws1` los publica. Para hoy se omiten las franjas ya terminadas.
- **Acciones:** el otro día («Hoy» o «Mañana», para el mismo lugar) y «Actualizar». Tocar el dato
  abre la app del SMN, como en las otras tarjetas.
- **Fuente:** siempre nombrada en la tarjeta y en `spoken` (la oración completa).

### Fuentes, en orden de preferencia

1. **SMN `ws1`** (`/v1/forecast/location/{id}`). `SmnForecastParser` lee además `temp_min`,
   `temp_max` y, por franja, `temperature`, `weather.description`, `rain_prob_range`, `wind`
   (`direction` y `speed_range`) y `humidity`. **La estructura no está verificada** contra una
   respuesta real (la portada da 403 de Cloudflare desde datacenters): cada campo ausente, `null`
   o de otro tipo queda vacío. La lectura de la lluvia no cambió. Rótulo: «SMN · pronóstico para
   {localidad}».
2. **Modelo numérico del SMN `pron5d`** (`https://ssl.smn.gob.ar/dpd/zipopendata.php?dato=pron5d`,
   sin token). Se toman la mínima y la máxima del día de los pasos de 3 horas y los milímetros
   acumulados; no hay porcentaje ni cielo. Rótulo: «Modelo del SMN (puede diferir del pronóstico
   oficial) · estación {nombre}».
3. **Open-Meteo diario** con las coordenadas del lugar:
   `daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code&forecast_days=2&timezone=America/Argentina/Buenos_Aires`.
   Usa la misma tabla WMO que el respaldo actual. Rótulo: «Open-Meteo (el SMN no está respondiendo)».

### Latencia

La preferencia decide qué se muestra, no cómo se pide. `ws1` y `pron5d` se piden **en
paralelo**. Si `ws1` responde y cubre el día dentro de **2,5 s**, se muestra; si no, se cancela su
pedido en vuelo (corre en el alcance del servicio, así que no se lo espera) y se muestra `pron5d`.
Open-Meteo se pide solo si ninguno de los dos cubre el día. El límite total es de **6 s** hasta
tener una respuesta; después, el dato guardado de ese mismo día o el mensaje de fallo. Con el
enfriamiento de `ws1` o de la portada activo, `ws1` ni se intenta. La búsqueda de la localidad
de `ws1`, cuando hace falta, corre dentro de ese mismo pedido y su plazo. `ssl.smn.gob.ar` es otro
host: el enfriamiento de `ws1` no lo frena. La tarjeta muestra «Consultando el SMN…» mientras tanto.

### Formato de `pron5d` (verificado el 05/12/2026)

HTTP 200 en ~1 s: un ZIP de ~41 KB con `pronostico_5dias20261205.txt` de ~347 KB en **UTF-8**
y CRLF. El encabezado, entre líneas de asteriscos, dice «Producto basado en un modelo de
pronóstico numérico del tiempo, por lo tanto puede diferir del pronostico emitido por el SMN».
Después hay un bloque por estación (**118** ese día): el nombre en mayúsculas con guion bajo
(`AEROPARQUE`, `BUENOS_AIRES`, `CORDOBA_OBSERVATORIO`), una línea `====`, dos líneas de
encabezado, otra línea `====` y 40 filas cada 3 horas durante 5 días:

```
  05/DIC/2026 00Hs.        15.7       329 |  12         0.0
```

(fecha, °C, dirección | km/h, mm). `SmnModelForecastParser` es puro y tiene los mismos
resguardos que `tiepre`, con topes propios: máximo **128 KB** comprimido y **768 KB**
descomprimido contando los bytes realmente inflados, rechazo de HTML, una sola entrada `.txt`
sin rutas. Decodifica en UTF-8 y, si no decodifica, en Windows-1252. Filas ilegibles se
descartan. La estación se mapea por nombre normalizado (guion bajo y punto a espacio, sin
acentos ni paréntesis, sin el sufijo «AERO») contra `smn-stations.tsv`, con cinco alias
explícitos (`AEROPARQUE`, `JUJUY_U_N`, `LA_QUIACA_OBS`, `SANTA_ROSA_DE_CONLARA_AERO`,
`SAUCE_VIEJO_AERO`), y se elige la más cercana al lugar dentro de 150 km. El archivo completo
vive **30 minutos en memoria**, compartido por todas las estaciones; un archivo de más de 48 horas
no se muestra.

## Lluvia hora por hora, avisos del SMN y viajes (1.50.0)

### Lluvia hora por hora (Open-Meteo)

- **Una sola request.** La consulta de respaldo que ya existía (`OpenMeteoFallback.currentUrl`) pide
  ahora 48 horas con `precipitation_probability`, `precipitation` (mm), `weather_code`,
  `wind_speed_10m` y `wind_gusts_10m`, y `timezone=auto`. La temperatura de respaldo, la lluvia de
  respaldo y las preguntas horarias comparten esa respuesta, con la misma clave por punto
  (`fallback:lat,lon`) y 30 minutos de caché.
- **Parseo** (`OpenMeteoParser.parse`): cada valor se valida solo; uno ausente, negativo o fuera de
  rango queda `null`, nunca cero. Las horas se leen con `utc_offset_seconds` de la respuesta; una
  respuesta sin ese dato es `MALFORMED` (sin zona no se pueden leer las horas locales).
- **Preguntas** (`WEATHER_RAIN` con argumento, gramática local en `WeatherIntentParser`):
  `start` («¿a qué hora empieza a llover?»), `stop` («¿cuándo para de llover?»), `next:N` («¿va a
  llover en las próximas dos horas?»), `morning`/`afternoon`/`night` y `tomorrow_*` («¿llueve esta
  tarde?», «¿llueve mañana a la mañana?»), `amount` («¿cuánto va a llover?»), `laundry` («¿puedo
  tender la ropa?») y `hourly` («mostrame el pronóstico por hora»). Todas aceptan «en X».
- **`start` y `stop` suman a Rainbow** desde la 1.111.0: ver «¿Cuándo llueve?» en «Lluvia inminente».
- **Reglas** (`HourlyRain`, puro): una hora es lluviosa con probabilidad ≥ 50 % o con ≥ 0,2 mm y
  probabilidad ≥ 30 %. El inicio y el fin son aproximados: «alrededor de las 16» si la hora tiene
  ≥ 70 % (o, para el fin, < 30 %), y «entre las 15 y las 17» si no. Probabilidad (%), cantidad (mm)
  e intensidad (débil < 2,5 mm/h ≤ moderada < 7,6 mm/h ≤ fuerte) se dicen por separado. Con horas
  sin dato se dice «al menos X mm (faltan datos de N h)».
- **La ropa:** próximas 6 horas. Lluvia probable, ≥ 40 % o ≥ 0,2 mm: «Mejor no». Ráfagas desde
  `HourlyRain.gustKmh` (50 km/h): «Mejor no por el viento». < 20 %, 0 mm, todas las horas con dato y
  ráfagas conocidas: «Sí». Sin probabilidad ni milímetros: «No lo puedo decir». El resto: «Con riesgo».
  La respuesta dice por qué, con los números.
- **En las tarjetas existentes:** la respuesta clásica de lluvia (SMN si su pronóstico está fresco,
  como antes) suma la fila «Por hora · Lluvia probable desde ~16 h · 4 mm · según Open-Meteo»; el
  pronóstico de hoy o de mañana suma esa fila y, si hay, «Ráfagas de hasta 62 km/h alrededor de las
  17». «¿Cómo viene el día?» repite esas líneas debajo del clima. La tarjeta de lluvia ofrece «Por
  hora». Cada agregado espera como mucho 2,5 s; lo que no llega se omite, no se reemplaza por «nada».
- Las respuestas horarias no se guardan como «último dato» (podrían mostrar una lluvia ya pasada).

### Avisos a corto plazo del SMN

- **Endpoint:** `https://ssl.smn.gob.ar/feeds/avisocorto_GeoRSS.xml` (verificado el 08/12/2026:
  HTTP 200, `text/xml`, sin token, mismo host de datos abiertos que `tiepre`). RSS 2.0 en UTF-8; cada
  `<item>` trae título («Aviso Meteorológico a muy Corto Plazo N° 4729 del 08-12-2026 a las 11:53
  HOA.»), una descripción con «AVISO A CORTO PLAZO por ocurrencia de …» y los departamentos,
  `<dc:date>` con zona y `<georss:polygon>` («lat lon lat lon …»). Fixture real:
  `app/src/test/resources/smn/avisocorto-20261208.xml`.
- **No publica vencimiento.** El SMN da a estos avisos entre 2 y 3 horas de validez; Insto usa
  la menor (`SmnAlerts.validMillis` = 2 h): un aviso vencido no se muestra nunca. Un ítem sin fecha
  o sin polígono se descarta.
- **Ubicación:** punto dentro del polígono (ray casting) con las coordenadas del lugar consultado.
- **`ws1`:** `/v1/warning/…` responde 401 sin el token anónimo, igual que cualquier ruta, y la
  portada que da el token devuelve 403 de Cloudflare desde la nube: no se pudo verificar su formato
  y no se usa. `https://ssl.smn.gob.ar/CAP/AR.php` (CAP) existe pero estaba vacío, y
  `zipopendata.php?dato=alertas` trae un `.txt` vacío: tampoco se pudieron verificar. Por eso las
  alertas amarillas, naranjas y rojas por zona **todavía no se consultan**, y la respuesta lo dice.
- **Preguntas:** «¿hay alerta?» (`alerts`) y «¿hay tormentas?» (`storms`). Con el SMN caído:
  «No pude consultar las alertas del SMN.», nunca «no hay». Para tormentas, Open-Meteo puede sumar
  sus horas de tormenta (códigos WMO 95–99) como modelo, pero no contradice un aviso vigente.
- Un aviso vigente aparece primero en la respuesta de lluvia y de pronóstico y en «¿Cómo viene el día?».

### Viajes y zona horaria

- `timezone=auto` en las dos consultas de Open-Meteo; las horas se muestran en la zona del lugar
  (`PlaceClock`), y «hoy»/«mañana» del pronóstico de respaldo es la fecha local del lugar.
- **Fuera de Argentina** (la posición del teléfono; para una ciudad nombrada, ver abajo): a menos de 60 km de una estación del catálogo es Argentina; fuera del rectángulo de
  Argentina no lo es; en el medio decide la zona IANA que devuelve Open-Meteo (`WeatherRegion`). Fuera
  de Argentina Open-Meteo es la fuente principal: no se intenta el SMN ni se lo menciona, y no queda
  como «degradado».
- **Ciudades del exterior (1.106.0).** Un lugar nombrado se busca primero en el SMN. Si no está, o si se dijo otro país
  («Córdoba, España»), `OpenMeteoGeocoder` pregunta a `geocoding-api.open-meteo.com/v1/search` (`name`, `count`, `language=es`,
  `countryCode`; sin clave; datos de GeoNames). `WeatherCities.pick` elige solo si el nombre coincide y hay un único resultado
  o uno con al menos 5 veces más habitantes que el segundo; si no, pide el país. Sin resultados dice que no encontró la ciudad, y
  sin conexión, que no pudo buscarla. La respuesta nombra siempre «Madrid, España» y usa Open-Meteo y la fecha de ese lugar. Las
  12 últimas ciudades encontradas quedan guardadas con sus coordenadas. No pueden ser la localidad habitual. Un nombre que el
  SMN también tiene se toma como argentino si no se dice el país.
- Una consulta por otra localidad («¿cómo va a estar mañana en Basavilbaso?») no cambia la
  ubicación habitual: solo «guardá X como localidad habitual» la cambia.

## Indicador de fuente (Centro de salud)

Cada consulta de temperatura, lluvia o pronóstico registra qué fuente respondió (SMN, Modelo del
SMN, Open-Meteo, dato guardado o ninguna) y, si la preferida falló antes, el tipo de error
(`BLOCKED`, `RATE_LIMITED`, `TIMEOUT`, `UNAVAILABLE`, …). **Centro de salud → Fuentes del clima**
muestra el estado (Operativo; Degradado si respondió un respaldo o un dato guardado después de
una falla; No operativo si no respondió nadie), el último resultado y cuántas veces respondió cada fuente en los últimos días
(`LocalCounters`, como los otros contadores). El último resultado vive en el archivo privado del
clima. Se registra con lo que la consulta ya hizo: ninguna llamada extra a la red. La línea de
fuente de cada tarjeta ya dice cuál respondió.

## Red y seguridad

Código en `app/src/main/java/com/example/phone/weather/`.

- **Transporte:** `SmnTransport` es una interfaz inyectable. En producción,
  `OkHttpSmnTransport` usa `ProviderHttp.get`: GET acotado sobre el mismo pool y dispatcher
  de OkHttp, sin seguir redirecciones, con 4 s para conectar, 8 s para leer y cancelación
  cooperativa. Usa un cliente derivado **sin** el listener de tiempos, y ese listener ya no
  etiqueta hosts ajenos como Gemini o Groq: el SMN no altera `GeminiDiagnostics`.
- **User-Agent honesto:** `Insto/1.12 (Android)`. Sin cookies, sin WebView, sin cloudscraper,
  sin resolver desafíos, sin rotar IP y sin reintentos masivos.
- **Hosts admitidos:** solo `ssl.smn.gob.ar`, `www.smn.gob.ar` y `ws1.smn.gob.ar`, por HTTPS,
  sin usuario ni puerto (`SmnHosts`). `ws2` no se usa. El respaldo pide a `api.open-meteo.com` y la búsqueda de
  ciudades del exterior a `geocoding-api.open-meteo.com`, sin datos de la persona.
- **`tiepre`:** máximo 64 KB comprimido; se rechaza HTML o lo que no empiece con la firma ZIP;
  un único `.txt` sin rutas; máximo 256 KB descomprimido contando los bytes realmente
  inflados (protección contra zip bombs); decodificación `windows-1252`; filas ilegibles se
  descartan, no se adivinan. La fecha usa el mes en castellano y se interpreta en
  `America/Argentina/Buenos_Aires`.
- **Token:** se extrae de la portada (máximo 1 MB) con un patrón acotado, comillas simples o
  dobles. Debe tener tres segmentos base64url y un encabezado JSON con `alg`. Si el payload
  trae `exp`, se renueva con 2 minutos de margen; si no, dura 10 minutos. Un token ya vencido
  es un error. Vive **solo en memoria** (`SmnTokenProvider`, protegido con `Mutex`): nunca en
  preferencias, DataStore, archivos, copias de seguridad ni logs; `toString()` no lo muestra.
  Se envía únicamente a `ws1.smn.gob.ar` como `Authorization: JWT …`.
- **401:** se invalida el token, se renueva **una vez** y se reintenta una vez. Un segundo 401
  es `UNAUTHORIZED`.
- **403, 429, 503 o desafío de Cloudflare** (`cf-mitigated: challenge`, HTML con «Attention
  Required», `cf-chl` o `challenge-platform`): error `BLOCKED` o `RATE_LIMITED`, sin
  reintento, y **enfriamiento en memoria de 30 minutos**. Un bloqueo en la portada o en `ws1`
  enfría ambos hosts: durante ese lapso no se vuelve a pedir la portada.
- **Errores tipados:** `NETWORK`, `TIMEOUT`, `BLOCKED`, `RATE_LIMITED`, `UNAUTHORIZED`,
  `NOT_JSON`, `MALFORMED`, `TOO_LARGE`. Los mensajes no incluyen tokens ni cuerpos.
- **Pronóstico:** `Content-Type` JSON obligatorio y máximo 256 KB.

## Frescura y caché

- Observación de más de 3 horas: no se presenta como actual. Una hora posterior a la actual
  (más de 15 minutos) tampoco se informa.
- Pronóstico cuyo `updated` tiene más de 24 horas: no se informa.
- Se descartan los períodos ya terminados.
- Caché en memoria, compartida por el proceso (`SmnWeatherService.shared`): 5 minutos para el
  `tiepre`, **pero nunca más allá de la próxima hora en punto**, porque el archivo se publica
  por hora; 15 minutos para el pronóstico; 30 minutos para `pron5d`; 10 minutos para Open-Meteo,
  por coordenadas redondeadas a dos decimales (desde 1.50.0 la misma entrada vive 30 minutos y
  sirve también las horas; una temperatura actual se vuelve a pedir si el dato tiene más de 10
  minutos); 10 minutos para el feed de avisos del SMN. Pedidos concurrentes iguales comparten un único
  `Deferred`. Los errores no se guardan en caché (salvo el enfriamiento).
- Sin caché en disco, sin polling, sin workers y sin llamadas al arrancar.

## Asistente flotante

`MainViewModel` intercepta ambas acciones junto a `CALENDAR_QUERY` y llama a
`queryFloatingWeather`, con el mismo patrón que `queryFloatingCalendar`: captura
`floatingGeneration`, pone `FloatingMode.SENDING` con «Consultando el SMN…», lanza
`viewModelScope.launch`, vuelve a lanzar `CancellationException`, descarta la respuesta si
cambió la generación y muestra el texto en `status`. Los fallos van a
`retainDecisionRequest(...)`, que conserva el pedido para reintentar. La red y el parseo corren
en `Dispatchers.IO` **dentro** del servicio, para que el view model se pruebe con un
`WeatherQueries` falso. `PhoneActionExecutor.execute()` sigue siendo síncrono: si una acción
del SMN llegara ahí, se rechaza con un mensaje y no se hace HTTP.

## Rutinas, secuencias, frases y Decisions

- **Rutinas y secuencias: excluidas.** Son respuestas asíncronas sin resultado Android que
  confirmar. `WorkflowRunner.prepare` y `ConfiguredRoutineStore.decode` las rechazan, y el
  panel responde «Las consultas al SMN se hacen de a una, fuera de secuencias. Pedila sola.».
  Un plan de un solo paso con una consulta del SMN se responde directamente.
- **Frases aprendidas:** se pueden asignar manualmente en **IA → Frases aprendidas**, grupo
  «Clima (SMN)». Una frase aprendida llega como `InterpretationResult.Direct` y pasa por la
  misma consulta asíncrona.
- **Gemini Decisions: excluidas.** Los intents tienen `decisions = false`: no aparecen en el
  catálogo de Decisions ni en la extracción de Groq. Solo los activa la gramática local.

## Localidad y copia de seguridad

La localidad habitual se guarda en el archivo privado del clima (`weather-location.json`, fuera
de las copias de seguridad): nombre pedido, nombre resuelto, coordenadas y, si se conoce, la
localidad de `ws1`. Una localidad guardada por una versión anterior sin coordenadas se vuelve a
resolver con el catálogo. Para Capital Federal, la localidad de `ws1` es `4864`
(`smn_id_interno` de «Capital Federal»; no confundir con el campo `smn_id`, donde 4864 es
San Antonio de Paclín): es un dato de catálogo, no un camino aparte. El token nunca se guarda.

## Pruebas

JVM, sin internet (`python3 scripts/test-phone-core.py`):

- `phone/weather/SmnTokenTest`: JWT con comillas simples y dobles, página sin token, JWT
  malformado, `exp` vencido, margen de renovación, reutilización, una sola obtención
  concurrente, enfriamiento de la portada, hosts admitidos y base64url.
- `phone/weather/SmnForecastClientTest`: token solo hacia `ws1`, 401 resuelto con una
  renovación, 401 repetido sin bucle, 403 y desafíos con enfriamiento, portada bloqueada,
  429 y 503, `NOT_JSON`, `MALFORMED`, `TOO_LARGE`, `TIMEOUT`, `NETWORK` y mensajes sin token.
- `phone/weather/SmnOpenDataTest`: el ZIP real, Windows-1252, «No se calcula» frente a
  ausente, precisión publicada, horas por fila, filas ilegibles, HTML, no ZIP, varias
  entradas, rutas, ZIP truncado y zip bomb.
- `phone/weather/SmnForecastParserTest`: estructura (no verificada), períodos `null`,
  `Range`/`Exact`/`Missing`, `rain06h` ignorado, rangos inválidos y fechas.
- `phone/weather/SmnWeatherServiceTest`: textos de Fase 4, observación vieja, caché de
  5 minutos que no cruza la hora, deduplicación concurrente, ventana de 6 horas, cero,
  medianoche, ausencia de datos, pronóstico viejo, bloqueos y caché de 15 minutos.
- `phone/weather/SmnTransportTest`: GET acotado contra un servidor local, sin redirecciones,
  sin tocar `GeminiDiagnostics`, plazo de lectura y errores tipados.
- `phone/WeatherIntentTest`: frases positivas, negativas y fuera de alcance; política de
  seguridad; coordinador sin Gemini; registro, codec y catálogo; exclusión de secuencias y
  rutinas; pronóstico de hoy y de mañana con y sin lugar; «mañana a las 8 poneme una alarma» y
  «lluvia de ideas» sin pronóstico; localidad habitual por voz.
- `phone/weather/SmnModelForecastParserTest`: el `pron5d` real recortado a tres estaciones,
  mínima, máxima y milímetros del día, franjas terminadas, estación más cercana por nombre
  normalizado, filas ilegibles, Windows-1252, HTML, varias entradas, rutas y zip bomb.
- `phone/weather/SmnForecastDayTest`: `ws1` a tiempo (solo la máxima si falta la mínima),
  `ws1` colgado que se cancela y deja el modelo dentro del límite, `ws1` en enfriamiento que ni
  se pide, ambas fallas con Open-Meteo y sus coordenadas, ninguna fuente, día en la zona del SMN y
  parser diario de Open-Meteo.
- `phone/AssistantRoutingTest`: alias del pronóstico en la validación de duplicados.

- `phone/nowcast/RadarRealImagesTest` (1.124.0): cuadros reales de Ezeiza y Mar del Plata del 2/1/2027 por todo el recorrido, uno cortado y uno vencido. Con
  `INSTO_RADAR_LIVE=1`, también contra el sitio.
- `phone/nowcast/RadarHealthTest` y `SinarameRadarTest`: demoras de publicación, fallas por tipo, reintentos, cuadro lento, consultas a la vez y datos móviles.

Robolectric (`FloatingWeatherTest` y `DeviceWeatherQueriesTest`, nivel informativo de CI):
consulta y respuesta en la superficie, fallo que conserva el pedido, respuesta tardía
descartada por generación, pedido fuera de alcance sin consulta y la localidad habitual
guardada usada por el pronóstico y por las condiciones de Instinct.

Falta probarlo en un teléfono real, sobre todo si Cloudflare permite la portada desde una IP
móvil argentina.

## Lluvia inminente (prueba, 1.107.0; radar desde 1.109.0; pregunta desde 1.111.0; regla 2 desde 1.112.0; sonido y dibujo desde 1.115.0; tormentas y regla 3 desde 1.116.0; regla 4, entrega, sombra y medición desde 1.118.0; fuentes independientes y regla 5 desde 1.119.0; seguimiento, aviso de final y radar en la tarjeta desde 1.120.0; segunda lectura del radar, en sombra, desde 1.121.0; radar a pedido y salud por radar desde 1.124.0)

Un aviso unos 15 minutos antes de que empiece a llover donde está el teléfono, para medir durante dos o tres semanas si el
pronóstico minuto a minuto de Rainbow Weather acierta, y compararlo con el radar argentino en cada lluvia. Es independiente del
«Aviso de lluvia» de la mañana y de las tarjetas. Está en Ajustes › Sugerencias proactivas, apagado, y no se enciende sin clave.

**Código.** Todo vive en `phone/nowcast`. Sin Android ni reloj: `RainNowcast.kt` (interfaz `RainNowcastSource`, regla, ritmos,
horario, topes y estado), `NowcastLog.kt` (registro y resumen), `StationRain.kt` (descripciones del SMN con lluvia), `RadarSites.kt` (radares, proyección y cuadros que se piden) y
`RadarReading.kt` (colores, ecos fijos, movimiento y llegada) y `RainOutlook.kt` (la respuesta a «¿Cuándo llueve?»). Con red o disco: `RainbowNowcast.kt`, `SinarameRadar.kt` y
`RainNowcastScheduler.kt` (alarma, receiver, notificaciones). `RainNotice.kt` tiene el canal y las vistas del aviso.
Desde la 1.118.0: `NowcastStep.kt` (el paso «estado + datos de la consulta → estado + decisión» y los umbrales, `RuleSet`), `NowcastConfidence.kt`,
`RadarCells.kt`, `NowcastShadow.kt` y `NowcastRecording.kt` (reglas en sombra y reproducción), `NowcastRecorder.kt` (sus archivos), `RainPhases.kt`
(la tira) y `NowcastStatus.kt` (lo que dicen Ajustes y el Centro de salud). Desde la 1.119.0: `ForecastPrint.kt` (huella de un pronóstico) y
`NowcastExport.kt` (el diagnóstico para compartir). Desde la 1.123.0, todos puros: `NowcastData.kt` (si dos consultas son la misma observación),
`RainEnd.kt` (si la lluvia terminó) y `NowcastQuestion.kt` (qué sirve para contestar una pregunta a mano). La pantalla es `ui/screens/RainNowcastSettings.kt`.

**Fuente.** `GET https://api.rainbow.ai/nowcast/v1/precip-global/{lon}/{lat}`, con la clave en `Ocp-Apim-Subscription-Key`
(guardada con `GroqKeyStore`, proveedor `rainbow`; desde la 1.122.0 viaja cifrada en la copia completa). Una consulta por ciclo, hasta 128 KB, sin
redirecciones ni reintentos y con 8 segundos en total (7 en la alarma). Desde la 1.125.0 los límites salen del tiempo de quien llama (`ProviderHttp.Limits.json`): la lectura vence antes
que la espera, y solo así OkHttp comprueba una conexión HTTP/2 que no responde. De `forecast[]` se leen los tiempos, `precipRate` y `precipType`. Un valor
ausente o inválido es `null`, nunca cero. Un tipo desconocido con lluvia cuenta como precipitación. `summary` no se usa.
**No verificado:** ninguna respuesta real, por falta de clave; el formato sale de la especificación del pedido.

**Datos nuevos o repetidos (1.112.0).** Al mismo tiempo, `GET https://api.rainbow.ai/tiles/v1/snapshot?layer=precip-global`, con la
clave en el mismo encabezado y 2 segundos como máximo. Devuelve `{"snapshot": segundos UTC}`. Según su documentación no descuenta del
cupo, así que no cuenta en `NowcastUsage`. Una falla no afecta la consulta ni pausa nada.

**La misma observación (1.123.0)** (`NowcastData`). Un solo criterio para confirmar, retirar, dar por terminada o más fuerte una lluvia, para la
confianza y para las reglas en sombra:

| Consultas | Es |
| --- | --- |
| mismo snapshot, con igual o distinto contenido | una sola observación. Si el contenido cambió, puede ser una renovación a medias: se actualiza lo que se muestra y no confirma nada |
| otro snapshot, con igual o distinto contenido | una observación nueva: un pronóstico puede ser estable |
| sin snapshot en alguna | nueva, salvo que llegue a menos de 5 minutos de la anterior y diga lo mismo (`ForecastPrint`). Al ritmo de la alarma cada una cuenta |

**No verificado:** que el
pronóstico por punto use el mismo snapshot que los mapas (no está documentado) y que el pedido no descuente del cupo.

| Respuesta | Qué hace |
| --- | --- |
| 401, 403 | detiene las consultas a Rainbow hasta cambiar la clave o que «Probar» funcione |
| 429 | espera lo que indique `Retry-After`; si no lo indica, 6 horas |
| 404 | sin cobertura: no consulta a 25 km o menos de ese punto durante 6 horas; en otro lugar consulta normalmente (1.118.0) |
| ejecución que agota los 15 segundos | queda registrada como «sin tiempo» y reintenta (1.118.0) |
| red, demora, 5xx, respuesta ilegible o con demasiados huecos | prueba de nuevo a los 10 minutos; desde la cuarta falla seguida, al ritmo normal |
| tope propio (200 por día, 9.000 por mes, contados antes de consultar) | espera al día o al mes siguiente |

Ninguna falla se toma ni se muestra como «no llueve»: no retira un aviso y no borra la consulta anterior. La clave, las esperas, el tope y las
fallas de Rainbow frenan solo a Rainbow: el radar sigue con su propio próximo momento (1.119.0). Sin ninguna clave guardada la función no se puede
encender; una guardada y rechazada no la apaga.

**Datos vencidos (1.119.0; regla 6 desde la 1.123.0).** Con un snapshot conocido de más de 30 minutos (`NowcastConfidence.SNAPSHOT_AGE`), para la lluvia es
como si Rainbow no hubiera respondido: no inicia, confirma, termina, prolonga ni modifica nada, y no es acierto, omisión ni observación seca. Hasta la
1.122.0 no avisaba, pero sí dejaba anotado que llovía, y eso podía callar el aviso siguiente. Quedan la consulta (`Why.STALE`), la grabación con sus
minutos, el consumo y que la fuente respondió; Ajustes y el Centro de salud dicen de qué hora son los datos. El radar sigue su camino. Vale igual para la
consulta real, la reproducción y la sombra (`NowcastInput.usable`). Sin snapshot la antigüedad es desconocida y todo sigue como antes. Los huecos del pronóstico no frenan un aviso: el comienzo ya pide 5 minutos
mojados conocidos de 8.

**¿El snapshot dice la verdad? (1.119.0).** La documentación no dice que el pronóstico por punto use el snapshot de los mapas, y se piden en
paralelo. `ForecastPrint` guarda una huella de los minutos que dos pronósticos del mismo punto tienen en común, desde 60 minutos compartidos, y
`NowcastUsage` cuenta por mes cuántas veces cambió el contenido con el mismo snapshot o siguió igual con otro. Dos tramos secos iguales no cuentan:
no prueban nada. Los contadores solo miden; la huella además ayuda cuando falta el snapshot (arriba).

**Consultas a mano (1.119.0).** «Probar», «¿Cuándo llueve?» y «¿Cuándo para?» comparten con el monitoreo solo lo de la clave: aceptada o rechazada,
cupo y consumo. Su última respuesta va aparte (`manualAt`), y una falla de red no programa reintentos ni cuenta como falla del monitoreo.

**Ubicación.** La posición real, en cualquier modo del clima, redondeada a 3 decimales y en este orden (`NowcastPlace.phone`):

1. la última, si tiene hasta 10 minutos;
2. una puntual de hasta 3 segundos;
3. la última conocida, de hasta 60 minutos;
4. el punto de la última consulta hecha con posición real, de hasta 60 minutos. Volver a usarlo no lo rejuvenece;
5. la localidad habitual. También si se quitó el permiso de ubicación: entonces no se usa ningún punto anterior del teléfono.

`WeatherFixResolver` no cambió: las tarjetas y las preguntas siguen igual. No usa el punto anclado de `deviceTarget`. El estado guarda
solo el punto redondeado de la última consulta. El registro no guarda coordenadas.

**Dos orígenes separados (1.112.0).** La posición real y la localidad habitual tienen cada una su `rainAt` y su aviso (`rainAt` y
`warned`; `homeRainAt` y `homeWarned`). Una consulta de un origen no mueve, retira ni confirma un aviso del otro, ni usa su última
consulta. Lo único que mira del otro es si tiene un aviso vivo de esa misma lluvia a 10 km o menos, para no avisarla dos veces. Los casos de la
localidad habitual se resumen aparte.

**El lugar de cada lluvia (1.118.0).** La lluvia vista, el aviso y lo que vio el radar guardan su punto redondeado en el estado. A más de
`SAME_PLACE_KM` (10 km, un criterio del dueño y no una medición) lo guardado es de otra lluvia: el aviso vivo queda **abandonado**, sale de la
pantalla y no cuenta como retirado, acierto ni error, ni se pregunta por él. Entre 2 y 10 km sigue su curso; confirmar pide 2 km o menos. El
registro no lleva coordenadas: un identificador de episodio, que cambia al superar esa distancia, evita unir lluvias de lugares distintos. El
punto de un aviso se borra cuando terminó y ya no se puede tocar. La posición conserva la hora en que se leyó y si era aproximada.

**Regla** (`NowcastRules`, con todas las constantes). Empieza a llover en el primer minuto de un tramo con 5 de 8 minutos de al
menos 0,3 mm/h. «Llueve ahora» es que ya empezó o que faltan menos de 3 minutos, al segundo (1.116.0). Avisa si no llueve ahora, si faltan entre 3 y 25 minutos y si se cumple una de estas razones, que queda registrada:

| Razón | Cuándo |
| --- | --- |
| confirmada | la consulta anterior (de hasta 25 minutos, a no más de 2 km y con otros datos) previó lo mismo con hasta 15 minutos de diferencia |
| intensa | el máximo de esos 8 minutos llega a 2,5 mm/h |
| sin poder consultar los alrededores | el máximo está entre 1 y 2,5 mm/h y respondieron menos de 3 de los 4 puntos (1.118.0, `UNCHECKED`; antes quedaba como intensa) |
| alrededores | el máximo está entre 1 y 2,5 mm/h y al menos 3 de 5 puntos prevén el comienzo con hasta 15 minutos de diferencia |
| tardía | faltan menos de 13 minutos, otra consulta no llegaría a tiempo, y 12 de los 20 minutos desde el comienzo tienen 0,3 mm/h o más |
| radar | faltan 13 minutos o más, o el máximo llega a 1 mm/h; «Usar el radar para confirmar» está encendido y el radar, con calidad alta o media (1.119.0), prevé llegada con hasta 20 minutos de diferencia |

**Alrededores (1.112.0).** Cuatro consultas en paralelo a 2,5 km al norte, sur, este y oeste, con 3 segundos en total. Solo se hacen
cuando deciden un aviso en ese momento: no si ya lo confirma la consulta anterior o el radar, si es la misma lluvia de otro aviso o
si la regla tardía ya se cumple. Cuentan en `NowcastUsage` antes de salir. Si no coinciden y faltan 13 minutos o más, espera la
próxima consulta; si faltan menos, vale la regla tardía. Si responden menos de 3 de los 4, o ya hubo más de 160 consultas en el día u
8.000 en el mes, avisa con la razón «sin poder consultar los alrededores». Se guarda cuántos puntos respondieron. Una falla nunca hace perder un aviso.

**Intensidad (1.112.0).** La regla mira 8 minutos. El texto usa el máximo hasta el fin de la lluvia (`RainOutlook.dryFrom`, 15 minutos
secos) o hasta 60 minutos desde su comienzo. Las categorías son las de `HourlyRain.intensityOf`. Si cambia la categoría, se actualiza la misma
notificación aunque la hora sea la misma. Si pasa a fuerte con datos nuevos (otro snapshot, o sin snapshot), suena una vez más, aunque se haya
descartado, también si la lluvia empieza ya fuerte (1.116.0). `Warned.sounded` guarda lo más intenso que sonó: fuerte, débil y fuerte suena una vez.
Todo otro cambio es en silencio y solo si está en pantalla.

**Una lluvia, un aviso.** El estado guarda la última consulta que marcó «llueve ahora» (`rainAt`) y el último aviso (`warned`: id,
comienzo original, comienzo mostrado, si sigue vivo y si fue retirado). Es la misma lluvia si el comienzo previsto está a menos de
40 minutos de `rainAt` o del comienzo mostrado de un aviso no retirado; si no, es otra y puede avisarse. Un minuto suelto con lluvia no cuenta.
Excepción (1.116.0): si lo visto en esa lluvia fue solo débil y lo que viene es moderado o fuerte, y más que lo ya anunciado, es noticia y se
avisa con las razones de siempre. Después de una lluvia moderada, una pausa y otra más fuerte siguen siendo la misma lluvia.

**Un aviso vivo** termina cuando empieza a llover o 15 minutos después de la hora que muestra. Mientras tanto:

| El comienzo | Qué pasa |
| --- | --- |
| se atrasa hasta 30 minutos o se adelanta menos de 40, respecto del mostrado | se actualiza la misma notificación, sin sonido y solo si sigue en pantalla |
| desaparece o se atrasa más, antes de la hora mostrada, en una consulta | nada: queda la duda |
| lo mismo en dos consultas válidas seguidas, a 25 minutos o menos y con datos distintos | se retira y deja de contar como «la misma lluvia» |

Si la lluvia vuelve, la duda se borra. Una falla ni la confirma ni la borra (1.112.0). Con un aviso dado a menos de unos 10 minutos
del comienzo, la segunda consulta llega después de la hora mostrada y el aviso queda.

Después de un retiro, y hasta 60 minutos después del comienzo original, el siguiente aviso solo sale con la razón «confirmada». El
título lleva la hora («Lluvia probable cerca de las 14:35», de a 5 minutos). Con la localidad habitual por falta de ubicación, el
texto lo dice. La notificación se va sola 15 minutos después de la hora mostrada, o más tarde si la lluvia se sigue (ver «Seguimiento»). Al tocarla abre «¿Cuándo llueve?» del lugar del
aviso, en cualquier modo del clima. El intent lleva solo el id (1.118.0): el lugar sale del estado en disco, así que sirve con el proceso
nuevo o en otra ciudad. Si ya no estás ahí, la respuesta lo dice; si el lugar ya no está guardado, responde por el actual y lo aclara.

El estado de 1.107.0 a 1.111.0 se lee: `episode` y `drySince` se ignoran y `live` pasa a ser un aviso vivo. Lo que no decía de qué
origen era sirve para los dos en la regla, y su punto no se usa como posición del teléfono.

**«Se larga fuerte» (1.116.0).** Mientras llueve, si una lluvia fuerte sostenida (3 de 5 minutos con la categoría fuerte) empieza entre 3 y 25
minutos, y lo más intenso visto en esta lluvia o ya anunciado es menos que fuerte. Lo visto (`Fall.peak`, por origen) es el máximo de los
primeros 3 minutos de cada consulta con lluvia y se reinicia tras 40 minutos sin lluvia. Lo anunciado vale hasta 60 minutos después de su
comienzo, salvo que se haya retirado. Vive en `Fall.heavy`, aparte de `warned`, que termina cuando empieza a llover. Se corre en silencio hasta
30 minutos, se retira tras dos consultas seguidas con datos distintos que no lo muestran y termina cuando empieza lo fuerte o 15 minutos
después de la hora mostrada. Después de un retiro, y hasta 60 minutos después de su primer comienzo, hacen falta dos consultas que lo muestren.

**«Viene más fuerte» (1.118.0).** Si ya se anunció lluvia fuerte y viene una mucho peor: el máximo nuevo llega a 15 mm/h, es al menos el doble de
lo anunciado (en mm/h), empieza entre 3 y 25 minutos y sale de datos nuevos. Una vez por lluvia. Son umbrales del dueño (`WORSE_MM_H`,
`WORSE_TIMES`).

**«Está empezando a llover» (1.116.0).** Es una omisión detectada con la consulta anterior de hasta 25 minutos y un máximo de 2,5 mm/h o más en
los primeros 8 minutos. Una vez por lluvia; no se corre ni se retira y vence a los 15 minutos. También sale si la lluvia era más débil, paró y
vuelve más fuerte que lo visto y lo anunciado. Se registra como omisión, con la marca `late`: no suma a los aciertos ni a «previó».

**Escenas (1.116.0).** Con «No avisar durante una escena», lo fuerte se muestra igual, sin saltear No molestar. Un aviso normal silenciado queda
pendiente (`Warned.waiting`, con sus palabras). Cuando la escena termina, por la persona, por su hora o por «hasta que…», `SceneRunner.over` llama en segundo
plano a `RainNowcastScheduler.sceneOver`: si no hay otra escena y todavía no llegó la hora, lo muestra con sonido y sin consultar, y el registro
pasa de SILENCED a POSTED. El planificador consulta `SceneRunner.active()` con su candado tomado, así que nunca hay que llamarlo con el de
`SceneRunner`. Si el proceso muere, lo muestra la ejecución siguiente. «Está empezando a llover» no queda pendiente.

**Entrega (1.118.0).** Un aviso se recupera si todavía sirve y nunca se duplica. Se guardan la decisión y `PENDING`, se publica y se guarda el
resultado: `POSTED` (Android lo aceptó con el canal habilitado; no quiere decir que se haya visto), `BLOCKED` (permiso, app o canal), `FAILED`,
`SILENCED`, `RETRACTED` o `ABANDONED`, más la marca `opened`. En la ejecución siguiente, al rearmar o al recuperar el permiso o el canal, uno
`PENDING`, `BLOCKED` o `FAILED` se publica una vez con el mismo id si la lluvia todavía no debía empezar, no se retiró ni se abandonó y no está en
pantalla. Si ya pasó la hora, se cierra sin mostrarlo. `RainNowcastScheduler.gate` es la única función que decide si se puede notificar.

**Recuperar, solo en su lugar (1.119.0).** Antes de publicar un aviso pendiente se compara su punto con la última posición conocida por Android, de
hasta 10 minutos y sin pedir una nueva: a 10 km o menos sale, más lejos se abandona y sin posición espera a la próxima consulta. Vale también para
«Se larga fuerte», los avisos de la localidad habitual y los que soltó una escena.

**Ejecuciones (1.118.0).** El estado guarda las últimas 24, sin lugar: hora prevista, inicio, fin y resultado. Con inicio y sin fin es una
interrumpida. Después de una falla por red, un trabajo con condición de red (`JobIds.RAIN_NOWCAST_NETWORK`) puede adelantar la consulta, nunca a
menos de 10 minutos de la ejecución anterior.

**Omisión detectada.** Rainbow marca lluvia ahora, no hubo lluvia ni la hora de un aviso no retirado a menos de 40 minutos (hasta 1.115.0 también contaban los retirados) y la consulta anterior, de hasta 60 minutos y a no más de
2 km, no marcaba lluvia en curso. Se registra una vez. Si es débil no se notifica. Con la primera consulta, una más vieja o un
traslado no se registra nada: no se sabe cuándo empezó.

**Ritmo.** Cada 20 minutos. Cada 10 mientras haya un aviso vivo, si Rainbow muestra lluvia en 90 minutos, si Open-Meteo da 10 % o más en 3 horas o si hay un
aviso a corto plazo del SMN en ese punto (`SmnWeatherService.hourly` y `alerts`, con sus cachés). El 10 % sale de un año de partes
METAR de Aeroparque contra Open-Meteo: una hora antes de llover, el ritmo rápido habría estado activo en el 89 % de los comienzos
(76 % con 30 %), a cambio de estarlo el 34 % del tiempo en vez del 22 %. Fuera del horario (7:00 a 23:00) no consulta: son 96
consultas por día como máximo, más las de los alrededores. Hay una sola alarma pendiente, a 10 minutos o más de la ejecución anterior.
Cada fuente tiene su próximo momento (`nextCheckAt` y `radarCheckAt`) y la alarma va al más cercano (1.119.0). Mientras Rainbow funciona coinciden; con
Rainbow frenado, el radar sigue cada 20 o 10 minutos, o cada 60 si no hay un radar a su alcance, y esas ejecuciones no gastan cupo. La misma alarma sirve
para «¿Llovió?»; de 23:00 a 7:00 una pregunta nunca la adelanta. Si una ejecución despierta por una pregunta, la próxima consulta vence
en 10 minutos o menos y la anterior fue hace 10 o más, consulta en esa misma ejecución.

**Alineación con los datos nuevos (1.118.0).** Rainbow publica que renueva sus datos cada 10 minutos: consultar más seguido gasta cupo en la misma
respuesta, así que no hay ritmos de 5 o 3 minutos. Con la antigüedad del snapshot, una función pura mueve la consulta a un minuto después de la
renovación: en ritmo tranquilo la adelanta hasta 10 minutos y en ritmo atento no la demora más de 2. Sin snapshot, todo queda como antes. También
pasan a ritmo atento un comienzo que se movió más de 15 minutos entre datos distintos y un radar de calidad alta o media que ve llegar lluvia.
Se cuentan las consultas que trajeron datos repetidos. **No verificado:** cada cuánto se renuevan de verdad.

**Tiempos.** Una ejecución tiene 15 segundos: hasta 3 para la ubicación, 7 para Rainbow y 3 para los alrededores. Open-Meteo, el
SMN y el radar van al mismo tiempo que Rainbow, con 6. Un aviso que ya cumple la regla sale sin esperarlos, salvo que el radar sea lo
que lo confirma; lo que digan después se agrega sin sonido. Siempre en este orden: estado, registro y notificación.

**En reposo (1.125.0).** Una alarma permitida en reposo da unos 10 segundos de red y procesador desde que Android la entrega. Si el teléfono está en reposo y Insto no está exento de la
optimización de batería, `NowcastWindow` reparte ese tiempo: la ubicación sigue con hasta 3 segundos, y Rainbow, el radar y los alrededores tienen lo que queda menos uno para guardar. Open-Meteo, el
SMN y la estación se consultan a la vez, porque después no habría red, pero con la respuesta principal solo se los espera un segundo más; si llegan tarde, ajustan el ritmo. Sin tiempo para los
alrededores, el aviso sale como cuando no responden y no se gasta cupo. Fuera de ese caso, los tiempos son los de siempre.

**Registro de ejecuciones (1.125.0).** `NowcastRuns.kt`: `NowcastTrace` escribe cada ejecución y `NowcastRunStore` la guarda en `noBackupFilesDir/rain-nowcast-runs`, un archivo por día, 7 días y 1,5 MB como máximo, con
escritura atómica. Se guarda al empezar, al quedar guardado lo esencial y al final: una sin final es un proceso que murió. La primera vez incorpora las ejecuciones que había en el estado, que
quedan donde estaban. La alarma lleva en su intent para cuándo se puso (`Punctuality.tag`), cuándo correspondía y quién la puso. De ahí salen la demora por volver a ponerla tarde, la del disparo, la
espera interna y el trabajo. No se suma a Puntualidad, así que no cambia el veredicto sobre los recordatorios. En reposo, Android puede decir que no hay red cuando solo la retiene: por eso se guarda también el estado del teléfono.
`NowcastFault.kt` tiene la causa de cada fallo, aparte de `NowcastError`, que es lo único que miran las reglas.

**Cuando vuelve Internet (1.125.0).** Con el proceso vivo, `CapabilityHealthRuntime` avisa a `RainNowcastScheduler.online`, que adelanta la alarma que ya existe: a 5 segundos, o a 10 minutos de la ejecución
anterior si no pasaron. Nunca consulta desde ahí, así que una red que va y viene da una sola ejecución. Si vuelve en medio de una, se mira al terminar. El `JobScheduler` queda de respaldo si el
proceso murió. Rainbow y el radar se adelantan cada uno por su propio fallo. Si no se puede guardar el estado, la próxima alarma queda a 10 minutos.

**Duración y cantidad (1.116.0).** El detalle es «Fuerte · unos 40 min · 8 mm», con `RainOutlook.read` y `RainOutlook.lasts`. Fin conocido: «unos 40 min»,
de a 5, y desde una hora «alrededor de 1 h 20», de a 10. Si la lluvia sigue donde terminan los datos: «al menos 1 h · al menos 8 mm», redondeado
para abajo. Fin desconocido: sin duración. Sin cantidad, o con menos de 0,1 mm, no se dice. En «Se larga fuerte» se cuenta desde que empieza lo
fuerte; en «Está empezando a llover», desde ahora. La fuente va en el encabezado, y ahí también la localidad habitual, que en el detalle va
al final para que en una línea angosta no se corte otra cosa.

**Aviso del SMN.** Si hay uno a corto plazo vigente en el punto, el texto expandido del aviso de lluvia suma su línea
(`SmnAlertText.line`). Si el SMN falla, no dice nada. No crea notificaciones propias.

**Canal y sonido (1.115.0).** El aviso sale por `insto_rain_nowcast_sound`, con `res/raw/insto_rain.ogg` e importancia alta para que se
despliegue al llegar. Android no deja cambiar el sonido de un canal creado y, si se recrea uno borrado con el mismo id, recupera lo
anterior: por eso el id es nuevo. `RainNoticeChannel.ensure` lo crea y borra el viejo (`insto_rain_nowcast`). Si la importancia del viejo
era menor que la predeterminada, la persona lo había silenciado o bloqueado y el nuevo la conserva. Corre antes de cada notificación y,
si todavía existe el canal viejo, unos segundos después del arranque. El sonido o la vibración elegidos a mano en Android no se
trasladan. El archivo se hizo con `scripts/make-rain-sound.py` (sintetizado, sin muestras ajenas) y va versionado: no se genera al compilar.

**Dibujo (1.115.0).** `RainNoticeViews` arma dos vistas con `DecoratedCustomViewStyle`: cerrada (dibujo de 36 dp) y desplegada (64 dp, con el
detalle y la línea del SMN sin cortar). RemoteViews admite pocas vistas; el movimiento sale de un `ProgressBar` indeterminado cuyo dibujo es
un `animated-vector` en bucle (`notification_rain_light`, `_moderate` y `_heavy`). La variante usa la misma categoría que el texto
(`HourlyRain.intensityOf`). Cada grupo de gotas se repite cada cierta distancia y baja exactamente eso: el bucle no salta y el primer
cuadro, el que queda con las animaciones apagadas, ya es lluvia. El dibujo es blanco y el layout lo tiñe con `notification_primary`
(las gotas, al 83 %, equivalen a `notification_secondary`): con los colores escritos en el vector, al pasar a modo oscuro quedaban los del
claro. Cerrada, el título y el detalle se achican para no cortar la hora ni pasar de 48 dp con cualquier tamaño de letra. El título, el detalle y el texto con el SMN siguen en los extras. Si no se
pueden armar las vistas, sale la notificación anterior y queda anotado en `SwallowedFailures`.

**Fases, confianza y fuentes (1.118.0).** Desplegada, la notificación suma comienzo y final posible, lo más fuerte, una tira de hasta 6 fases, la
confianza y las fuentes. La misma tira y las filas «Más fuerte», «Confianza» y «Fuentes» van en «¿Cuándo llueve?» y «¿Cuándo para?», solo si hay
dato. Un tramo sin datos se dibuja distinto de uno seco y nunca vale cero.

**«Ver ejemplo» (1.115.0).** Con el aviso encendido, muestra la misma notificación por el mismo canal, con «Ejemplo · » en el título, otro id
y un minuto de vida. Desde la 1.122.0 recorre una sola lluvia (`NowcastExample.LIFE`): el aviso, lloviendo, aflojando y paró, una etapa cada 7 segundos, sin
sonido después de la primera y con el mismo final en todas. Cerrada o tocada, no vuelve. «Ver otro aviso» pasa por los demás (`OTHERS`), uno por toque:
«Para cerca de las…» (por su canal), solo por radar, «Se larga fuerte», «Viene más fuerte», con pausa y sin datos, «Está empezando a llover», débil y fuerte. No consulta nada ni toca el estado, el registro, los contadores o la
alarma. Al tocarla solo se cierra. Si falta el permiso o el canal está bloqueado, la pantalla lo dice.

**Seguimiento (1.120.0)** (`RainFollow`, puro). La misma notificación acompaña la lluvia hasta que termina. Recibe la lectura, la decisión y los datos
que esa consulta ya tenía: no consulta, no cambia el ritmo ni agrega alarmas, y `NowcastRules.decide` no lo conoce.

| Etapa | Cuándo | Qué dice |
| --- | --- | --- |
| prevista | hay un aviso vivo y todavía no llueve | lo de siempre |
| lloviendo | una consulta la marca | «Llueve, hasta cerca de las 16:10», intensidad y tira desde ahora |
| aflojando | bajó de categoría y no vuelve a subir en el pronóstico | «La lluvia afloja, hasta cerca de las 16:10» |
| por parar | el final está a 20 minutos o menos | «Por parar, cerca de las 16:10» |
| dudosa (1.123.0) | ya no parece llover, pero el final no está confirmado | «Parece que está parando · Todavía puede lloviznar», o cuándo puede volver |
| paró | el final está confirmado | «Ya no llueve», con la ventana seca o la pausa |

**El final (1.123.0)** (`RainEnd`, uno solo para el seguimiento y para «Avisar cuando esté por parar»). Comienza con 5 de 8 minutos de lluvia; que deje de
cumplirlos no es que terminó. Termina enseguida si los próximos 30 minutos son conocidos y secos; con solo 15, y sin otra lluvia a la vista, cuando lo
repite una segunda observación, también sin snapshot. Gotas salteadas, una pausa corta o minutos sin dato la dejan dudosa: sin sonido, y hasta 40
minutos después de la última consulta con lluvia, porque más tarde sería otra. Si vuelve, sigue la misma notificación. Lo guardado por versiones anteriores se lee.

Todas cambian la notificación sin sonido y solo si sigue en pantalla: cerrada o tocada no vuelve, y sin aviso previo no se crea. Un aviso fuerte
pendiente o uno que sale en la misma consulta tienen prioridad. Cada etapa la renueva hasta 30 minutos después de la última respuesta; «paró» dura 30
minutos como máximo o hasta que termina la ventana. Una falla o datos de más de 30 minutos no la renuevan. Hay una sola lluvia seguida
(`NowcastState.follow`), con el lugar del aviso: a más de 10 km se abandona y sale de la pantalla. Un aviso solo por radar no cambia de etapa hasta que
Rainbow vea esa lluvia.

**«Avisar cuando esté por parar» (1.120.0)** (`RainStop`, puro; `nowcast.stop_alerts`, apagado). Una vez por lluvia, haya o no aviso previo: «Para cerca de
las 16:10» y «Seco hasta cerca de las 17:20». Hace falta que haya llovido en dos observaciones distintas (1.123.0: la misma consultada dos veces es una), o en una con lluvia moderada o fuerte; que el final esté a 20
minutos o menos, o recién confirmado (`RainEnd`); que después haya una ventana seca; y que dos consultas con datos distintos coincidan en el final con 15 minutos o
menos de diferencia, o que la segunda ya la vea seca. Si en la misma consulta sale otro aviso, espera a la siguiente. Canal `insto_rain_stop`, con el sonido
común del teléfono, e id 47_004. Al salir saca la notificación del seguimiento. Con una escena (y «No avisar durante una escena») o sin poder
publicarse se pierde. Si el final se mueve, cambia sin sonido mientras siga en pantalla. Al tocarlo abre «¿Cuándo para?» de su lugar.

**No verificado** en un teléfono: el sonido, la fluidez, el texto con duración y cantidad, el aviso al terminar una escena, la pantalla bloqueada y cómo queda en Android 16 de Motorola.

**Alarmas en reposo.** En el código de Android 16 (`AlarmManagerService`), cada app tiene 72 alarmas exactas por hora mientras el
teléfono está en reposo, y esas alarmas no cuentan para el límite por uso de la app. Esta función usa como mucho 6. Las inexactas
tienen un cupo aparte y mucho más chico (7 por hora; 1 en Android 13). Por eso, sin permiso de alarmas exactas, usa una alarma
común y deja ese cupo a los temporizadores y recordatorios. En reposo, la app tiene red unos 10 segundos después de cada alarma:
si no alcanza, sigue en el próximo ciclo. **No verificado** en un teléfono.

### Radar SINARAME (1.109.0)

**Fuente.** `GET https://radares.hidricosargentina.gob.ar/cache/{radar}/{yyyyMMddHHmmss}.png`, con la hora argentina y un cuadro
cada 10 minutos. Es un visor público sin API documentada: puede cambiar. No lista los cuadros; un 404 es un cuadro que no existe,
todavía o nunca. Aparecen unos 11 minutos después de su hora, a veces 21, con huecos («Publicación real», abajo). Son PNG de 512 × 512 en Web Mercator, unos 0,94 km por píxel. Hasta 128 KB por imagen, sin redirecciones, al
mismo tiempo que Rainbow y con 7 segundos en total (6 hasta la 1.123.0). La dirección lleva el radar y la hora, nunca la ubicación. La tabla de radares y
la leyenda son de [smn-ar-ha](https://github.com/pabloantonelli/smn-ar-ha) (licencia MIT, copiada en `RadarSites.kt`).

**Qué radar.** El más cercano a la posición que se usa para Rainbow, a 180 km o menos de su centro. Si no tiene cuadros útiles o todavía aprende, prueba el segundo (1.118.0): nunca más de dos por consulta, dentro del mismo límite. Cada radar tiene sus cuadros y
su máscara: al cambiar no se mezclan ni se pierden.

**Ecos fijos.** Edificios y sierras se ven siempre: sobre el centro de Buenos Aires hay 45 a 55 dBZ con cielo despejado. Cada radar
aprende una máscara: los píxeles con 15 dBZ o más en al menos la mitad de los cuadros secos, ensanchada 1 píxel. Un cuadro es seco
con menos de 2.621 píxeles de 20 dBZ o más; de los demás no aprende. Hacen falta 36; hasta entonces, «aprendiendo» y sin dato.
Desde los 72, los cuadros viejos pierden peso. Un píxel enmascarado es desconocido, nunca seco. Las máscaras están comprimidas en
`noBackupFilesDir/rain-radar-masks`, 3 como máximo; una dañada se aprende de nuevo.
El 29/12, Patquía (RMA15) y Termas de Río Hondo (RMA11) tenían siempre más de 2.621 píxeles por las sierras, y Villa Reynolds
(RMA16) quedaba en el límite: con este umbral, ahí el radar puede no terminar nunca de aprender y queda sin dato. Sigue así en la 1.118.0: subir
el umbral podría hacer aprender una lluvia extendida como eco fijo, y no hay una prueba con cuadros reales que muestre que no pasa.

**Una imagen vacía no es cielo despejado (1.121.0).** Con cielo seco, el cuadro con menos color de 20 radares tuvo 1.803 píxeles con algún eco (RMA9). Uno con
menos de 500 no sirve, igual que uno con valores extremos en casi toda la imagen (`RadarReading.useless`): no enseña, no cuenta como seco y no se guarda. Queda leído, para no
pedirlo otra vez. Si era el más nuevo, vale el anterior mientras tenga 35 minutos o menos; si no hay, es sin dato. Uno que haya guardado la 1.120.0 se
saltea al leer y en la tarjeta dice «no se pudo leer». El umbral es criterio del dueño. **No verificado** con una imagen vacía real ni en un teléfono.

**Descargas mientras aprende** (1.111.0). En cada consulta, hasta 12 cuadros no leídos de las últimas 4 horas, los más nuevos
primero y de a 4 a la vez, dentro del mismo límite de tiempo. Lo que no llegó se pide en la siguiente. Un 404 de un cuadro de más
de 60 minutos no se vuelve a pedir. Los cuadros leídos se recuerdan 5 horas, más que esa ventana, para no aprender dos veces el
mismo. De 4 horas salen unos 23 cuadros y los 36 necesarios se completan con los nuevos, uno cada 10 minutos: sin huecos y al
ritmo tranquilo, 2 horas y 40 minutos. Una máscara de 1.109.0 sigue sirviendo: da por leído todo lo anterior a lo que recordaba.

**Publicación real (medida el 2/1/2027, 02:53 a 03:20 UTC).** El sitio sube un lote cada 10 minutos, en el minuto x1:16: el cuadro aparece 11 min 16 s
después de su hora, en los 18 radares medidos. `Last-Modified` dice cuándo se publicó. Un cuadro que falta suele aparecer en un lote siguiente, a los
21 o 31 minutos, o nunca.

| Radar | Cuadros publicados en las últimas 9 horas (de 54) | Notas |
| --- | --- | --- |
| RMA1, RMA9, RMA13, RMA14 | 53 | solo faltaba el más nuevo |
| RMA4, RMA5, RMA7, RMA8, RMA10 a RMA12, RMA15 a RMA17, RMA19, RMA20 | 49 a 52 | huecos sueltos |
| RMA2 (Ezeiza) y RMA6 (Mar del Plata) | 55 y 54 en 48 horas | nada de más de 9 horas: el sitio perdió o no guardó lo anterior |
| RMA3 y RMA18 | 25 y 14 | fallas largas |

Los cuadros de RMA2 pesan unos 27 KB y los de RMA6 unos 20 KB; cada pedido tarda 0,75 a 1,2 segundos. Es una sola madrugada seca: no dice cómo publica con tormenta.

**Cuándo se pide (1.124.0).** Un cuadro se pide recién cuando se espera que esté: a los 11 minutos o a lo que ese radar viene tardando
(`RadarHealth.lag`, entre 8 y 20). Antes se pedía a los 10, y el más nuevo daba 404 casi siempre. Con Rainbow frenado, la alarma del radar cae un
minuto después de cada lote; con Rainbow andando la alarma es la misma de siempre.

**Descargas con la máscara aprendida.** Los que falten de los últimos 50 minutos (1.119.0), **igual con Wi-Fi y con datos móviles** (1.124.0): unos 2 por
consulta tranquila y 1 por consulta atenta. La frecuencia se adapta con el ritmo que ya existía: 10 minutos con lluvia cerca, 20 sin ella. Desde 1.119.0
hasta la 1.123.0 una conexión medida y tranquila recibía un cuadro cada seis horas, y el radar no podía tener dato. Entre las 7 y las 23 son hasta 96 cuadros
por día y por radar: 2,7 MB con el peso de Ezeiza. Se baja menos en estos casos, y cada uno queda contado con su motivo (`RadarSkip`):

- ya están todos los recientes: no se pide nada;
- tres consultas seguidas sin nada: solo los 2 más nuevos, y el resto apenas aparece uno;
- 5 MB de datos móviles en el día: solo los 2 más nuevos en ritmo tranquilo; con lluvia cerca o al preguntar, todos;
- el sitio pidió esperar (`Retry-After`, o 10 minutos tras un 429): nada hasta entonces.

Dos que consultan el mismo radar a la vez comparten la descarga. Los cuadros quedan 70 minutos en `rain-radar-frames` y se borran al apagar la función.

**Fallas (1.124.0).** «Todavía no publicada» (404) no es una falla y no se reintenta. Sin conexión, sin respuesta a tiempo, error del sitio (con su código
HTTP) y cuadro ilegible o cortado se distinguen en el registro, en el Centro de salud y en la tarjeta. Hay hasta 2 reintentos por consulta, a los 400 ms,
solo ante lo pasajero (red, tiempo, 5xx sin `Retry-After`, PNG cortado). Cada cuadro tiene su límite (3,5 segundos; 5 al preguntar): uno lento no frena a los otros, y lo que llegó
se usa. Si el primer radar tarda más de 1,5 segundos, el segundo arranca sin esperarlo. Un PNG cortado no se lee ni se marca como leído. Si la red vuelve
y Rainbow está frenado, el trabajo de red recupera el radar.

**Al preguntar (1.124.0).** «¿Cuándo llueve?», «¿Cuándo para?» y «Actualizar» buscan los cuadros que falten del radar (`RainNowcastScheduler.seek`), con hasta 12 segundos y
sin demorar la respuesta: la tarjeta sale con «Buscando una imagen reciente del radar…» y se completa sola. Vale **a cualquier hora**: el horario solo dice cuándo consulta
y avisa por su cuenta. No cambia el ritmo, los avisos, el registro ni la última consulta automática, y solo suma a la salud del radar. Quien vuelve a preguntar
dentro de los 20 segundos comparte la búsqueda, y un cuadro que no estaba no se vuelve a pedir por 45. «Actualizar» también pide Rainbow de nuevo, pero solo si ya
puede haber datos más nuevos que los que tiene, para cuidar el cupo. Con la función apagada no busca nada. Mientras aprende, sigue sin mostrar imágenes.

**De noche.** Se evaluó seguir bajando fuera del horario y se descartó: serían unas 24 alarmas y 48 cuadros (1,3 MB) por noche para nadie. Una pregunta a las 4
baja hasta 5 cuadros de los últimos 50 minutos (unos 140 KB, 1 a 2 segundos) y con eso ya tiene la secuencia para medir el movimiento. El aprendizaje
se recupera a la mañana, porque el sitio guarda más de 4 horas.

**Frescura.** El límite sigue en 35 minutos. Un cuadro más viejo no se muestra, tampoco si vence con la tarjeta abierta, y nada más viejo lo reemplaza. Lo que dijo el radar en la última
consulta deja de usarse cuando vence su cuadro (hasta la 1.123.0 podía usarse 15 minutos más). Los anteriores sirven solo para medir el movimiento del último.

**Salud por radar** (`RadarHealth`, en el estado; los 3 últimos radares, 7 días): último cuadro publicado y cuándo apareció, última descarga, demoras, disponibilidad,
pedidos antes de tiempo, cuadros que nunca salieron, fallas por tipo y código, reintentos, bytes (y los de datos móviles) y lo que se salteó, con el motivo.
No decide ningún aviso: solo cuándo pedir y cuánto.

**Otras fuentes de radar (revisadas el 2/1/2027).** RainViewer es gratis para uso personal, pero sus mapas de cobertura dan **sin cobertura** en Buenos Aires, Mar del
Plata, Resistencia y Paraná. El radar del SMN responde 403 (`www.smn.gob.ar`, `estaticos.smn.gob.ar`) o 401 (`ws1.smn.gob.ar`) y no hay un permiso para usarlo. No hay una
alternativa equivalente: la redundancia sigue siendo el segundo radar SINARAME cercano.

**Movimiento y llegada** (`RadarReading`, con todas las constantes). Compara el último cuadro con el de 20 o 30 minutos antes en una
ventana de 256 × 256 alrededor del punto y busca el desplazamiento de mayor correlación, hasta 130 km/h. Después mira, de 5 en 5
minutos, qué lluvia del último cuadro llegaría al punto. El comienzo se cuenta desde la hora del cuadro y solo vale entre 3 y 35
minutos desde ahora. Si el radar ya ve lluvia encima, da el primer momento de ese margen.

| Resultado | Cuándo |
| --- | --- |
| llega lluvia | más del 30 % de los píxeles conocidos de un cuadrado de 7 × 7 con 28 dBZ o más |
| no ve lluvia | la ventana casi no tiene ecos, o nada de lo que se mueve llega al punto. Hace falta conocer el 50 % de la ventana y el 60 % del camino (1.118.0) |
| sin dato | fuera de alcance, aprendiendo, último cuadro útil de más de 35 minutos, falta el anterior, no se pudo medir el movimiento o todo el camino está enmascarado |

**Calidad (1.118.0).** Alta: cuadro de hasta 20 minutos, 85 % conocido, correlación de 0,6 y tres cuadros seguidos. Media: hasta 30 minutos,
65 %, 0,4 y dos. Baja: el resto. Sin dato: no hay lectura. `RadarNote.trusted` (alta o media) es la única función que dice si sirve para operar
(1.119.0): para confirmar, para mover un aviso solo por radar, para «el radar también la ve» y para el ritmo. Lo de calidad baja se registra y no suma
entre los aciertos del radar. El aviso solo por radar sigue pidiendo alta.

**Segunda lectura, con vecinos (1.121.0, solo en sombra).** Con 51 cuadros secos de Ezeiza del 1/1/2027, la máscara tapa cerca del 80 % de los píxeles a
menos de 5 km del centro de Buenos Aires: en el 7 × 7 del lugar quedan 3 conocidos y hacen falta 10. Con lluvia lenta eso alcanza para quedar sin dato: a
20 km/h, en el 22 a 25 % de las direcciones; a 10 km/h, en el 31 a 44 %. En Mar del Sud (RMA6) no pasa. La segunda lectura solo cambia ese cuadrado: si
tiene menos de 10 conocidos, crece de a 1 píxel por lado hasta 15 × 15 (unos 6,6 km para cada lado) y usa el primero que llega a 10, con los mismos 28 dBZ y 30 %.
Si no llega, sigue desconocido; un píxel tapado nunca cuenta como seco ni como mojado. Usa los cuadros ya leídos y el movimiento ya medido. Se guarda en
`RadarNote.neighbors` solo cuando hizo falta agrandar, y la mira únicamente la regla en sombra «Radar con vecinos»: confirmar, avisar solo con el radar, la
confianza, el ritmo, el registro, «Después», la tarjeta y los textos siguen con la primera. **No verificado** con lluvia real ni en un teléfono: se midió
con un solo día seco. Mirar más lejos puede ver una lluvia que pasa al lado.

**Para qué se usa.** Por defecto trabaja en sombra: registra y no cambia ningún aviso. Con «Usar el radar para confirmar» encendido
suma la razón «radar» de la tabla de arriba. Nunca frena ni retira un aviso, y solo no genera ninguno: en una prueba previa con 8
radares acertó el 78 % y anticipó el 31 % de las llegadas. Si Rainbow no responde o no tiene cobertura, el radar
registra igual su predicción, una por lluvia (1.118.0). «Avisar también solo con el radar (experimental)» está apagado; encendido, el aviso dice
«según el radar», pide calidad alta y usa el mismo estado, id y control de duplicados. Una falla del radar no afecta la consulta.

**En la tarjeta (1.120.0)** (`RadarPicture`, puro; `RadarPictureView`). Al tocar un aviso, y en «¿Cuándo llueve?» y «¿Cuándo para?» para el lugar propio, un
recorte de unos 120 km de lado. Sale del último cuadro en `rain-radar-frames`, con la máscara aplicada (`SinarameRadar.picture`), y se
lee aparte, con la tarjeta ya en pantalla. Desde la 1.124.0 busca los nuevos y se actualiza sola. En grises: cuanto más marcado, más fuerte (desde 15, 28, 40 y 50 dBZ). Lo enmascarado y lo que queda fuera del
cuadro van rayados, nunca como seco. Dos anillos, a 20 y 40 km. La flecha sale solo si el movimiento se midió con ese mismo cuadro, en ese lugar, y el
radar es confiable (`trusted`); si además ve llegar lluvia, suma una línea punteada desde donde vendría. Sin máscara aprendida, sin un cuadro de 35 minutos o menos o con uno vacío (1.121.0), un
renglón dice por qué. `InfoAnswer` lleva solo el punto (`RadarAsk`), nunca la imagen.

### Confianza (1.118.0)

`NowcastConfidence` es pura y no decide avisos: se muestra y se registra, sin porcentajes.

A favor: (a) dos consultas con datos distintos coinciden en 15 minutos o menos; (b) el radar con calidad alta o media prevé la llegada con 20
minutos o menos de diferencia; (c) hay un aviso a corto plazo del SMN en el punto; (d) Open-Meteo da 50 % o más en esa hora; (e) coinciden los
alrededores. En contra: un radar con calidad alta o media que no ve lluvia, un comienzo que se movió más de 15 minutos y alrededores que no coinciden.

| Nivel | Cuándo |
| --- | --- |
| indeterminada | huecos en más del 20 % de la primera hora, o snapshot de más de 30 minutos |
| alta | (a) y además (b) o (c), sin nada en contra |
| media | al menos una de (a), (b), (c) o (e), y no más de una en contra |
| baja | el resto; (d) no sube el nivel por sí sola |

Rainbow puede usar los mismos radares que SINARAME: que coincidan **no es una prueba independiente**.

### Reglas en sombra (1.118.0)

Fusión (la confianza alta o media decide), localizada (pide menos coincidencia de los alrededores y pesa más por donde llega la lluvia), células
(sigue los núcleos de 35 dBZ o más en tres o más cuadros), solo radar (calidad alta, aunque Rainbow no responda) y radar
con vecinos (1.121.0: igual que solo radar, con la segunda lectura cuando existe). Cada una tiene su estado y sus
resultados. Desde la 1.123.0 (versión 4) las dos reglas de cada comparación se reproducen sobre las mismas consultas. Corren después de publicar el aviso real y dentro del tiempo de la ejecución; si no alcanza, se saltean y se anota. No consultan, no
notifican y no cambian ningún aviso. **Ninguna pasa a operativa sola**: la pantalla dice cuándo alcanzó el criterio y lo decide el dueño.

**Grabación.** Cada consulta se graba en `noBackupFilesDir/rain-recordings`, comprimida y sin coordenadas: solo el desplazamiento en km. Hay una
memoria de 3 horas y se conserva como episodio, de 2 horas antes a 90 minutos después, lo que tuvo una predicción, una omisión, una lluvia del radar
o un aviso que solo una regla en sombra habría dado. Máximo 60 episodios o 3 MB. Desde la 1.119.0 cada consulta guarda también lo que dijo la
estación del SMN, si el registro la había consultado; moverse más de 10 km corta el episodio, y lo que dos episodios comparten se cuenta una vez. La pantalla y el criterio están en [`LAB.md`](LAB.md).

### «¿Cuándo llueve?» y «¿Cuándo para?» (1.111.0)

`SmnWeatherService.hourlyRain` pide a la vez Open-Meteo y `RainNowcastScheduler.minutes`, que espera a Rainbow 6 segundos como
máximo. Si Rainbow no responde, o sus datos tienen más de 30 minutos (1.123.0), contesta Open-Meteo solo. Si falla Open-Meteo, alcanza con Rainbow, salvo en el
exterior: ahí la hora local la da Open-Meteo.

**Qué se envía.** Con la clave guardada, y aunque el aviso esté apagado, las coordenadas del lugar redondeadas a 3 decimales. En
Adaptativo o Viaje, la posición real (`WeatherFixResolution.position`, la misma del aviso) y no el punto anclado de las tarjetas; en
Habitual, la localidad habitual; una ciudad nombrada, las suyas. No se consulta con la clave rechazada, en pausa o con el tope
alcanzado. Cada consulta cuenta en `NowcastUsage` antes de salir y sus fallas quedan como en «Probar». Un lugar sin cobertura se guarda aparte
(`unserved`, 1.119.0): no frena al monitoreo. La pregunta no toca la última consulta de la regla, los
avisos, el registro ni el ritmo. La respuesta se guarda 5 minutos en memoria por punto redondeado, junto
con la de la alarma (1.112.0); la alarma nunca lee ese mapa. Al tocar el aviso vale el pronóstico que lo generó o lo
actualizó por última vez, hasta 10 minutos; si venció o Android cerró el proceso, consulta de nuevo ese lugar (1.118.0).

**De cuándo son los datos (1.123.0).** El snapshot se pide en paralelo, dentro de los mismos 6 segundos y sin contar en el cupo. La antigüedad se mira al
contestar, también para lo guardado. El pronóstico propio de un aviso tocado se muestra aunque haya vencido, pero dice de qué hora es y que ya no es
actual. Si no se sabe la antigüedad, no se afirma que no va a llover («Rainbow no marca lluvia en…, pero no se sabe de qué hora son sus datos») ni una
ventana seca en «Después». La confianza de la última consulta se hereda solo si coinciden el lugar, la lluvia y el pronóstico (`NowcastQuestion.trust`).

**Cálculo** (`RainOutlook`, puro). El comienzo es el de la regla. El fin es el primer tramo de 15 minutos seguidos sin lluvia; si no
aparece, «al menos hasta las…»; con huecos en el medio, no se dice. La cantidad solo se dice si no faltan minutos.

| Falta | Se dice |
| --- | --- |
| hasta 60 minutos | «en unos 25 minutos, cerca de las 14:35», de a 5 |
| 1 a 2 horas | «cerca de las 15:40», de a 10 |
| 2 a 4 horas | «entre las 16 y las 17» |
| 4 a 48 horas | lo de Open-Meteo, con su probabilidad |
| más de 48 horas | el primer día con 50 % o más del pronóstico diario, sin hora; si no hay, hasta qué día no es probable |

**Después (1.120.0)** (`RainOutlook.after`). Desde el final de la lluvia hasta el próximo comienzo, leído como lo lee la regla. Con 30 minutos o más es una
ventana seca («seco hasta ~17:20»); con menos, una pausa («vuelve ~16:30»). Si los datos terminan antes, «al menos hasta las…»; con huecos que
puedan esconder un comienzo, nada. Tampoco se dice con datos de más de 30 minutos, ni si dentro de la ventana un radar confiable ve llegar lluvia u
Open-Meteo da 50 % o más en una hora que cae ahí en más de la mitad. En la respuesta hablada va solo si se ve volver la lluvia.

Si Rainbow no ve lluvia y Open-Meteo la da como probable dentro de esas horas, se dicen las dos cosas y no hay un dato grande. La
fila «Radar» repite la última lectura del aviso si tiene hasta 15 minutos y fue a no más de 2 km; no descarga nada. «Aciertos» sale
solo para el lugar propio y desde 10 predicciones de Rainbow con respuesta. La fuente y la hora de los datos van al pie; si no se sabe, la de la consulta.

«¿Falta mucho para que pare?» se entiende como lluvia solo hasta 2 minutos después de una respuesta de lluvia (`FollowUpResolver`).

### De cuándo es cada dato (1.124.0)

`SmnWeatherReply.time` dice qué es la hora de una respuesta. La hora de la consulta nunca se presenta como la del dato.

| Fuente | Lo que dice |
| --- | --- |
| Estación del SMN | «Medición de hace…» |
| Pronóstico del SMN | «Pronóstico de hace…», con la hora en que lo actualizó |
| Rainbow, con snapshot | «Pronóstico de hace…», con la hora del snapshot |
| Rainbow sin snapshot y Open-Meteo | «Consultado hace…; la fuente no informa la hora de su pronóstico» |
| Temperatura de Open-Meteo | «Estimación del modelo de hace…»: no es una medición |
| Radar | la hora del cuadro |

Hasta la 1.123.0 Open-Meteo decía «datos de las 14:10» con la hora en que se lo había consultado.

### Medición

Hay un registro por lluvia (hasta 200), aunque hablen las dos fuentes, sin coordenadas. Distingue predicción de Rainbow, predicción
solo del radar, omisión anotada a mano y omisión detectada, y guarda qué dijo el radar, el comienzo que preveía, la edad del cuadro
y qué radar era. En una omisión, vale lo que dijo en la última consulta si tenía 30 minutos o menos. Registros de la misma lluvia, a
menos de 30 minutos, se unen: una omisión detectada que también se anota a mano queda confirmada. Los archivos de 1.107.0 a 1.117.0 se leen.

El registro conserva el comienzo original para medir y, aparte, el corregido. A los 70 minutos del corregido (20 hasta 1.111.0) pregunta «¿Llovió?» sin sonido, si no se resolvió antes; de 23:00 a 7:00 espera a la mañana. Sin respuesta en 3 horas queda
«sin respuesta». Cuenta como preguntada recién cuando Android aceptó la notificación (1.119.0): con el canal bloqueado queda pendiente hasta 12 horas
y se reintenta en las ejecuciones siguientes, sin despertar al teléfono por eso. En una omisión detectada, «No» la descarta: fue un falso «llueve ahora».

**Resultado automático (1.112.0).** Entre 10 minutos antes y 70 después del comienzo previsto se compara lo que Rainbow marca como
«llueve ahora» con la observación de la estación del SMN más cercana, a 25 km o menos (`SmnWeatherService.observations`, con su caché).

| Rainbow y la estación | Resultado |
| --- | --- |
| los dos con lluvia | llovió, sin preguntar |
| los dos sin lluvia, con datos de toda la ventana | no llovió, sin preguntar |
| se contradicen o falta un dato | se pregunta «¿Llovió?» |

«Toda la ventana»: consultas con respuesta sin huecos de más de 25 minutos ni de más de 10 en las puntas, y todas las horas en punto de
la estación. Si el teléfono se alejó más de 2 km entre dos consultas, se pregunta. El archivo del SMN trae solo la última hora de cada
estación, así que se lee en cada consulta de la ventana. Tienen lluvia las descripciones «{cielo} con lluvia», «con lluvia en la hora
anterior» y «con llovizna en la hora anterior», tomadas de `tiepre-20261120.zip`. Una tormenta, la nieve, una precipitación a la vista
o una descripción desconocida son «sin dato». La respuesta de la persona siempre manda. Se guarda aparte (`auto`).

**Según vos y automático, aparte (1.118.0).** Cada resultado tiene su cuenta y no se suman en un porcentaje; si existen los dos, vale el de la
persona. Se guarda la distancia a la estación del SMN: a varios kilómetros es un indicio, no lo que pasó en el lugar. «Aciertos» suma falsos
avisos, lluvias sin prever, aciertos por nivel de confianza, abandonados e intensificaciones (según lo que después marcó Rainbow).

**Anticipación (1.118.0).** La mediana desde que se publicó el aviso hasta la primera señal de lluvia. Es aproximada: se consulta cada 10 minutos.

**Entrega y disponibilidad (1.118.0).** Publicados, abiertos, bloqueados, fallidos, silenciados y abandonados van aparte. Una lluvia prevista cuyo
aviso no llegó no es un error del pronóstico: «Está lloviendo y no me avisó» la anota con la causa de entrega. También se cuenta qué parte de las
consultas de los últimos 30 días respondieron Rainbow y el radar.

**Avisos de final (1.120.0).** Lista aparte en el registro (`stops`, hasta 60): final previsto, primera consulta seca y si volvió a llover antes de lo
prometido, con 10 minutos de margen. Se cumplió si la primera consulta seca llegó hasta 25 minutos después del final previsto y no volvió a llover. Sin
consultas por más de 45 minutos, o en otro lugar, queda sin resultado. Un renglón de «Aciertos» lo resume y aclara que es según Rainbow. No suma en
aciertos, omisiones ni reglas en sombra.

**Retirados.** No cuentan como acierto, error ni lluvia prevista: «3 avisos retirados · llovió en 1». Si igual llovió, cuenta entre las
lluvias que no previó. Si después del retiro se vuelve a avisar una lluvia a menos de 40 minutos, sigue el mismo registro, salvo que ya
tenga respuesta.

**Causas (1.116.0).** El estado guarda las consultas de la alarma de los últimos 90 minutos (12 como máximo, sin coordenadas): hora, error, si
marcaba lluvia, comienzo, máximo y el motivo (`NowcastRules.Why`) que da `decide`. `NowcastRules.cause` elige la primera que valga:

| Causa | Cuándo |
| --- | --- |
| aviso retirado | había uno para esa lluvia y se retiró |
| la frenó la regla | una consulta la preveía con hasta 20 minutos de diferencia; se guarda el motivo |
| menos de 3 minutos | la consulta que la marcó decía que todavía no había empezado |
| sin consulta | ninguna con respuesta en los 25 minutos anteriores; si se sabe, dice por qué |
| Rainbow no la vio | hubo consulta con datos vigentes y no la preveía |
| sin datos útiles | en esos 25 minutos solo hubo datos vencidos (1.123.0) |
| falló la entrega | estaba prevista y el aviso no llegó a mostrarse (1.118.0) |
| causa desconocida | hubo un aviso, o lo guardado no alcanza para saberlo |

Una omisión cuyo aviso se retiró usa el mismo registro: esa lluvia cuenta una vez. «Se larga fuerte» tiene su tipo (`HEAVIER`) y su renglón: no
se pregunta, no entra en «acertó» ni en «previó» y no se une con otros. Los archivos de 1.115.0 y anteriores se leen; lo que no decían queda sin causa.

**Versión de la regla.** Cada registro lleva `NowcastRules.VERSION` (6 desde la 1.123.0), que solo sube cuando cambia `decide`. Los que no la tienen son de
la 1. El resumen cuenta la versión actual y deja las anteriores en un renglón.

**Error típico.** La mediana de los minutos entre el comienzo previsto y la primera consulta que marcó lluvia, desde 10 lluvias. Es
aproximado: se consulta cada 10 minutos.

El resumen tiene un renglón por fuente, y uno por radar si hubo más de uno. «Acertó» cuenta las predicciones con respuesta;
«previó», las lluvias: las que tuvieron «Sí» y las omisiones anotadas. Para el radar solo cuentan los casos en los que tenía dato.
Los porcentajes aparecen desde 10 casos.

**Para sacarla:** borrar `phone/nowcast`, su pantalla y sus pruebas, y las líneas que nombran `nowcast`, `rainbow` o `rain-radar`
(Manifest, `InstoApplication`, `AssistActivity`, `GroqKeyStore`, respaldo, Centro de salud, contadores e índice de Ajustes).
`DeviceWeatherQueries.homePlace` y `stationRain` solo existen para esto. Para la
pregunta: el parámetro `minutes` de `DeviceWeatherQueries` y de `SmnWeatherService.hourlyRain`, que vuelve a `HourlyRain.answer`, y
los argumentos `start_here` y `stop_here`. Las frases nuevas siguen sirviendo con Open-Meteo. Para sacar solo el radar: `RadarSites.kt`, `RadarReading.kt`,
`SinarameRadar.kt` y sus pruebas, lo que `RainNowcastScheduler`, `NowcastRules`, `NowcastState` y `NowcastLog` hacen con `RadarNote`,
su interruptor y las líneas que nombran `radar_confirms`, `rain-radar` o `NOWCAST_RADAR`.
