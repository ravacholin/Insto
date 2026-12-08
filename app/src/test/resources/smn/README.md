# Fixtures del SMN

- `tiepre-20261120.zip`: respuesta **real** de
  `https://ssl.smn.gob.ar/dpd/zipopendata.php?dato=tiepre`, descargada el 20/11/2026
  a las 13:00 (hora de Buenos Aires) con una petición GET normal. Se guarda tal cual: un
  ZIP con `estado_tiempo20261120.txt` en Windows-1252, CRLF y sin encabezado. Contiene
  filas de las 09:00, 11:00, 12:00 y dos del 19/11 a las 21:00.
- `forecast-4864.unverified.json`: **no verificado**. La portada del SMN respondió
  HTTP 403 «Attention Required! | Cloudflare» a una petición normal, así que no se
  obtuvo el token anónimo ni una respuesta real de `ws1`. El JSON se construyó con la
  estructura que describen clientes independientes (`updated`, `location`, `type`,
  `forecast[]` con `date` y los períodos `early_morning`, `morning`, `afternoon`,
  `night`, cada uno objeto o `null`, con `rain_prob_range: [min, max]`). Los valores
  son de ejemplo. Incluye a propósito un período `null`, uno sin `rain_prob_range`
  (pero con `rain06h`) y uno con `rain_prob_range: null`.
- `pron5d-20261205.zip`: respuesta **real** de
  `https://ssl.smn.gob.ar/dpd/zipopendata.php?dato=pron5d`, descargada el 05/12/2026 con
  una petición GET normal (HTTP 200, sin token, 41 166 bytes, una entrada
  `pronostico_5dias20261205.txt` de 347 298 bytes en UTF-8 y CRLF, 118 estaciones).
  **Recortada** a tres estaciones para que el fixture sea chico: se conservan sin cambios
  el encabezado de asteriscos y los bloques completos de `AEROPARQUE`, `BUENOS_AIRES` y
  `CORDOBA_OBSERVATORIO` (40 filas cada uno), y se volvió a comprimir con el mismo nombre
  de entrada (9 152 bytes descomprimidos). `SmnForecastDayTest` y
  `SmnModelForecastParserTest` lo usan; en `BUENOS_AIRES` el 5/12 va de 13,4 a 30,0 °C y el
  6/12 de 16,7 a 32,2 °C con 0,3 mm.

`SmnForecastDayTest` reutiliza `forecast-4864.unverified.json` corriendo sus fechas al 5 y
6 de diciembre en memoria; el archivo no cambia.

Ningún fixture contiene tokens.

- `avisocorto-20261208.xml`: respuesta **real** de
  `https://ssl.smn.gob.ar/feeds/avisocorto_GeoRSS.xml`, descargada el 08/12/2026 cerca de las
  11:55 (hora de Buenos Aires) con una petición GET normal (HTTP 200, `text/xml`, sin token).
  Cinco avisos a muy corto plazo en Formosa, Chaco y Salta emitidos entre las 10:46 y las
  11:53, cada uno con `dc:date` y `georss:polygon`. El feed no publica vencimiento.
  `SmnAlertsTest` lo usa.
