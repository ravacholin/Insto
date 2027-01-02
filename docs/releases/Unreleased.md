# Insto 1.125.0

Versión Android 165.

- **«Lluvia inminente» dice por qué falla.** Cada error guarda su causa real: sin Internet, DNS, conexión, TLS, conexión reutilizada que no respondió, falta de tiempo, error HTTP con
  su código, respuesta inválida o datos vencidos. Las reglas y el ritmo de las consultas no cambian.
- **Siete días de mediciones.** Cada ejecución guarda cuándo estaba prevista, cuándo llegó la alarma, cuánto esperó, qué hizo cada fuente y cómo estaba el teléfono. No guarda lugares ni claves.
- **Exportar diagnóstico, siempre.** El botón aparece aunque no haya lluvias grabadas o todo falle. El informe del Centro de salud suma un resumen de la lluvia.
- **Con el teléfono en reposo,** Rainbow, el radar y el guardado entran en los 10 segundos que da Android. La estación y las señales secundarias ya no los demoran.
- **Cuando vuelve Internet,** la próxima consulta se adelanta al primer momento permitido, 10 minutos después de la anterior, y se hace una sola vez. Rainbow y el radar se recuperan por separado.
- **Conexiones muertas.** La lectura de Rainbow vence antes que la espera de Insto, así la conexión que no responde se descarta. Ningún tiempo de espera aumentó.
- **Sin espacio para guardar,** la próxima alarma queda puesta igual. Antes la cadena de consultas se cortaba hasta volver a abrir Insto.
- En el Centro de salud, «Demora de Android» pasa a llamarse «Demora desde la hora prevista», y cada fuente muestra su último intento, su último fallo y cuántas veces respondió.

# Insto 1.124.0

Versión Android 164.

- Al preguntar por la lluvia, o con «Actualizar», Insto busca imágenes nuevas del radar en el momento, a cualquier hora. La tarjeta sale enseguida y se completa sola.
- Con datos móviles el radar se descarga igual que con Wi-Fi: se terminó el límite de una imagen cada seis horas. Desde los 5 MB de datos móviles en un día baja menos, salvo con lluvia cerca.
- Una imagen lenta o una falla pasajera ya no deja al radar sin las demás, y el segundo radar no espera de más.
- Cuando no hay imagen, la tarjeta dice la causa: todavía no publicada, sin conexión, sitio lento, error del sitio o imagen ilegible. Una imagen de más de 35 minutos no se muestra nunca.
- El Centro de salud muestra cómo viene publicando el radar, sus fallas y lo que Insto decidió no descargar. El diagnóstico de lluvia exportado también.
- Open-Meteo y Rainbow ya no presentan la hora de la consulta como la hora de los datos.

Falta verificarlo en un teléfono.

# Insto 1.123.1

Versión Android 163.

- **«¿Cuándo llueve?» entra en la píldora.** Una respuesta más alta que el panel ahora se desliza con el dedo, hasta los botones y «Cerrar», y ya no tapa
  el campo ni el micrófono. En pantallas altas el panel crece para mostrar más. Vale también para el pronóstico, la agenda, las listas y los resultados.
- **El radar, más compacto en la píldora.** El mapa va a la izquierda y su explicación al lado. En Insto Main sigue como estaba.

# Insto 1.123.0

Versión Android 162.

- **«Lluvia inminente» ya no se confunde con datos viejos.** Si lo que manda Rainbow tiene más de 30 minutos, no cambia nada: ni da por empezada una
  lluvia ni calla el aviso siguiente. Ajustes y el Centro de salud lo dicen. El radar sigue igual.
- **«Ya no llueve», solo cuando está confirmado.** Gotas salteadas, una pausa corta o minutos sin dato muestran «Parece que está parando», sin sonido. Si la
  lluvia vuelve, sigue la misma notificación; si la cerraste, no reaparece. «Ver otro aviso» suma el ejemplo.
- **Mirar dos veces el mismo dato cuenta una vez** para confirmar, retirar o dar por terminada una lluvia.
- **«¿Cuándo llueve?» sabe de cuándo son los datos.** Si vencieron, contesta con Open-Meteo. Si no se sabe la hora, no asegura que no va a llover. Al tocar un
  aviso con un pronóstico vencido, lo muestra y aclara que ya no es actual.
- **El laboratorio de lluvia compara mejor.** Las dos reglas se miden sobre los mismos episodios, y cuál avisa antes se mide entre sus avisos para la misma
  lluvia confirmada. Las mediciones empiezan de nuevo; los episodios grabados y «Aciertos» se conservan. Ninguna regla se activa sola.
- **«Aciertos»** suma la causa «sin datos útiles» para las lluvias que pasaron mientras Rainbow solo tenía datos viejos.

# Insto 1.122.0

Versión Android 161.

- **La copia completa lleva las claves que faltaban.** Las de Rainbow Weather y Google Routes viajan cifradas, como las de Groq y Gemini. Al
  restaurarla, «Lluvia inminente» queda como la tenías. «Copia sin secretos» no las lleva.
- **Más ajustes en la copia.** La categoría «Inicio, apariencia y otros ajustes» suma qué muestran Inicio y «Mi día», el movimiento, las notificaciones
  en curso, la pausa del audio, Insto Context, el modo de «Cómo llegar», el reconocimiento de música y la demora del agente. Conviene exportar una
  copia nueva: las anteriores se leen igual, pero no traen esto.
- **«Ver ejemplo» muestra el aviso como es ahora.** Una lluvia entera en medio minuto, en la misma notificación: el aviso, llueve, afloja y ya no
  llueve. Si la cerrás, no vuelve. «Ver otro aviso» pasa por los demás y empieza por los más nuevos.
- **Centro de salud.** «Lluvia inminente» dice si «Avisar cuando esté por parar» está encendido y, si Android bloquea su categoría, da el botón para
  activarla. «Métricas y registros» suma «Últimos dictados», con las partes sin transcribir.
- **Búsqueda y ayuda.** Ajustes encuentra lo nuevo de la lluvia y el Laboratorio. «¿Qué podés hacer?» suma eventos de todo el día, recordatorios mensuales
  o varias veces por día y «Lluvia inminente».

# Insto 1.121.0

Versión Android 160.

- **El radar en el centro de Buenos Aires, a prueba.** Ahí los edificios tapan casi todo lo que el radar tiene cerca, y con lluvia lenta a veces no puede
  contestar. La regla nueva «Radar con vecinos» mira en ese caso los píxeles más cercanos. Solo calcula y registra: no cambia ningún aviso. Se ve en
  Centro de salud › Laboratorio › Lluvia y en «Exportar diagnóstico». Se midió con un solo día seco; falta verla con lluvia.
- **Una imagen vacía del radar ya no pasa por cielo despejado.** No cuenta como «no veo lluvia» ni se muestra como un mapa limpio. Insto usa la anterior, si
  todavía sirve, o dice que no tiene dato.
- **Las mediciones de las reglas en sombra empiezan de nuevo.** Los episodios grabados se conservan.

# Insto 1.120.0

Versión Android 159.

- **El aviso acompaña la lluvia hasta que termina.** La misma notificación pasa, sin sonido, por «Llueve, hasta cerca de las…», «La lluvia afloja»,
  «Por parar» y «Ya no llueve». Si la cerrás o la tocás, no vuelve. Si Insto se queda sin datos, se va sola.
- **Cuánto tiempo seco queda.** «¿Cuándo llueve?» y «¿Cuándo para?» suman la fila «Después»: hasta qué hora sigue seco o cuándo vuelve la lluvia. Si
  los datos no alcanzan, no lo dice.
- **«Avisar cuando esté por parar»,** en Ajustes › Lluvia inminente, apagado de fábrica. Avisa una vez por lluvia, con el sonido común del teléfono,
  cuando después quedan 30 minutos secos o más. «Aciertos» muestra aparte cuántas veces se cumplió, según Rainbow.
- **El radar alrededor tuyo.** La tarjeta que se abre al tocar el aviso, «¿Cuándo llueve?» y «¿Cuándo para?» muestran la última imagen ya descargada,
  en grises. Lo rayado es donde el radar no puede ver. Si no hay imagen, dice por qué.
- **«Ver ejemplo»** suma cuatro: lloviendo, aflojando, paró y «Para cerca de las…».
- No hay más consultas ni alarmas que antes, y las reglas que deciden los avisos de lluvia no cambian.

# Insto 1.119.0

Versión Android 158.

- **El radar ya no depende de Rainbow.** Si Rainbow rechaza la clave, se queda sin cupo o falla, el radar sigue consultando. Para que avise solo hace
  falta «Avisar también solo con el radar». No hay más alarmas que antes.
- **El radar mira también cuando nadie anuncia lluvia.** Con wifi baja unos 2 cuadros por consulta, hasta 12 MB por día como techo teórico. Con una
  conexión medida sigue con uno cada 6 horas mientras no haya lluvia cerca.
- **Ningún aviso con datos viejos ni para un lugar que ya dejaste.** Con datos de Rainbow de más de 30 minutos no avisa, no confirma y no retira. Un
  aviso pendiente sale solo si seguís a 10 km o menos de su lugar.
- **«¿Llovió?» no se pierde.** Si la notificación estaba bloqueada, la pregunta espera y aparece cuando la habilitás, una sola vez.
- **Un radar de mala calidad ya no confirma** una lluvia ni suma aciertos.
- **Centro de salud más claro.** Rainbow y el radar tienen cada uno su estado, y se ven los avisos que no se pudieron entregar. Preguntar a mano ya no
  hace que diga «Funciona».
- **Laboratorio de lluvia más honesto.** Si llovió lo decís vos o la estación del SMN; Rainbow queda como estimación y no cuenta para proponer una
  regla. Las mediciones de las reglas en sombra empiezan de nuevo.
- **«Exportar diagnóstico»** en Laboratorio › Lluvia: un archivo sin claves, coordenadas, lugares ni fechas, que ves antes de compartir.

# Insto 1.118.0

Versión Android 157.

- **«Lluvia inminente» sabe dónde es cada lluvia.** Si viajás a más de 10 km, lo anterior ya no frena un aviso nuevo. Donde Rainbow no tiene
  cobertura deja de consultar ahí, no en todos lados. Al tocar un aviso, la respuesta es la de su lugar aunque te hayas ido.
- **Un aviso que no salió se recupera.** Si Android lo bloqueó o cerró Insto justo antes, aparece después si todavía sirve, y nunca dos veces.
- **Consulta cuando hay datos nuevos,** con los mismos topes. Después de quedarse sin red, puede volver a consultar antes.
- **«Viene más fuerte cerca de las 15:40».** Si ya te había avisado lluvia fuerte y viene una mucho peor, avisa una vez más.
- **Cómo va a ser la lluvia.** La notificación desplegada, «¿Cuándo llueve?» y «¿Cuándo para?» muestran una tira con las fases, lo más fuerte,
  la confianza y las fuentes. Un tramo sin datos se ve distinto de uno seco.
- **El radar es más prudente.** Solo dice que no ve lluvia si conoce suficiente cielo, dice su calidad y prueba un segundo radar si el primero no
  sirve. Sigue midiendo aunque Rainbow no responda.
- **«Aciertos», más claro.** Lo que contestaste vos y lo automático van por separado, con falsos avisos, anticipación, entrega y respuestas de cada
  fuente. Los aciertos se cuentan de nuevo, porque cambió la regla; los anteriores quedan en su renglón.
- **Reglas nuevas, a prueba.** Cuatro reglas calculan en segundo plano y no avisan nada. Centro de salud › Laboratorio › Lluvia las compara con la
  actual y dice cuándo juntaron casos suficientes. «Avisar también solo con el radar (experimental)» viene apagado.
- **Centro de salud.** «Lluvia inminente» dice si funciona de verdad, no solo si hay una clave, con un botón para cada problema.

# Insto 1.117.0

Versión Android 156.

- **El dictado terminado, con los mismos botones redondos que al grabar.** «Mandar a…», «Nota», tu asistente y «Copiar» son círculos con su
  nombre abajo, en una sola fila. El último que usaste va primero y en blanco.
- **Cerrar es un círculo; Editar e IA comparten una cápsula.** «Deshacer» se suma ahí como flecha cuando hay algo para deshacer.
- **Al editar o pedirle algo a la IA,** cancelar y aceptar son la cruz y la tilde. Las sugerencias de la IA y «Reintentar» también son
  redondeadas.

# Insto 1.116.0

Versión Android 155.

- **«Se larga fuerte cerca de las 15:40».** Si ya llueve y viene una lluvia fuerte de verdad, «Lluvia inminente» avisa. Una sola vez, y no lo
  repite si ya te había avisado que iba a ser fuerte.
- **Una llovizna ya no tapa la tormenta.** Si paró de lloviznar y en un rato viene lluvia moderada o fuerte, avisa como si fuera otra lluvia.
- **«Está empezando a llover».** Cuando la lluvia aparece encima, sin tiempo para anticiparla, avisa igual si es moderada o fuerte. No cuenta
  como acierto.
- **Vuelve a sonar si pasa a fuerte.** Un aviso débil o moderado que se vuelve fuerte suena una vez más, aunque ya lo hayas cerrado. Los demás
  cambios siguen sin sonido.
- **Cuánto dura y cuánta agua cae.** «Fuerte · unos 40 min · 8 mm». Si falta un dato, no lo dice.
- **Las escenas ya no se comen los avisos.** Lo fuerte se muestra igual. Lo demás espera: si la escena termina antes de que llueva, aparece en
  ese momento.
- **Por qué se perdió cada lluvia.** «Aciertos» cuenta las omisiones por causa, y «Está lloviendo y no me avisó» te la dice: «Anotado. Rainbow
  no la veía.»
- **Los aciertos se cuentan de nuevo,** porque cambió la regla. Los anteriores quedan en su renglón.

# Insto 1.115.0

Versión Android 154.

- **«Lluvia inminente» suena a lluvia.** Unas gotas y una lluvia corta, hechas para Insto, en vez del sonido del teléfono.
- **Se ve al llegar.** El aviso se despliega arriba de la pantalla. Si después cambia la hora o la intensidad, se actualiza sin sonar.
- **La lluvia se ve caer en la notificación.** Una nube y gotas en movimiento: pocas y lentas si va a ser débil, más y más rápidas si va
  a ser moderada o fuerte. Al abrirla se lee el detalle completo y, si hay, el aviso del SMN.
- **«Ver ejemplo»**, en Ajustes › Sugerencias proactivas › Lluvia inminente. Muestra el aviso tal como llega, con una intensidad distinta en
  cada toque, y se va solo al minuto. No consulta el pronóstico ni cuenta en los aciertos.
- **Si habías cambiado el sonido o la vibración de este aviso en Android, hay que volver a hacerlo:** Android obliga a crear una
  categoría nueva para cambiar el sonido. Si lo habías silenciado o bloqueado, sigue así.

# Insto 1.114.1

Versión Android 153.

- **Groq ya no falla junto con Gemini por una conexión caída.** Desde la 1.114.0 Groq salía antes de que Gemini terminara de fallar y
  podía usar una conexión igual de muerta: «Groq tardó demasiado» con Internet andando. Ahora sale siempre por una conexión nueva.
- **«¿Llueve pronto?» se entiende en el teléfono**, sin preguntarle a ningún modelo: también «¿va a llover ya?», «¿llueve en breve?» o
  «¿llueve pronto en Rosario?». Abre la misma tarjeta que «¿Cuándo llueve?».
- **Una pregunta por el clima dicha de otra forma** ya no debería ofrecerse para ChatGPT: Gemini y Groq tienen la indicación expresa de
  leerla como clima.
- **Cambiar de red no arrastra las fallas de la anterior.** Dos demoras en un wifi malo dejaban a Gemini en pausa 30 segundos también
  después de pasar a datos móviles. Una cuota agotada sí se respeta.
- **Insto dice por qué no contestó Gemini.** «Gemini alcanzó su cuota. Lo sugirió el intérprete de respaldo», o «Groq tardó demasiado…
  Antes, Gemini no se pudo conectar.» Antes solo se veía la última falla.

# Insto 1.114.0

Versión Android 152.

- **Eventos de todo el día y de varios días.** «Agendá rodaje del 10 al 14 de enero», «agendá feria mañana todo el día» o «agendá
  cumpleaños de Ana el 3 de febrero». El último día está incluido. La tarjeta muestra los días y, al editarla, cambia el primero y el
  último, sin horas. El evento se termina de guardar en el Calendario, como siempre.
- **Pregunta solo lo que falta.** Si un evento no tiene hora, Insto pregunta «¿A qué hora? También podés decir "todo el día"». Si das un
  rango de días y una hora, pregunta cuál de las dos cosas quisiste decir.
- **Recordatorios mensuales.** «El 5 de cada mes a las 10 de la mañana pagar el alquiler» o «el último día de cada mes». Si el mes no
  tiene ese día, avisa el último.
- **Varios avisos por día, en un solo recordatorio.** «Todos los días a las 9 y a las 21», «cada 8 horas desde las 8 de la mañana» o «cada
  2 horas de 9 a 21». Se puede cada 1, 2, 3, 4, 6, 8 o 12 horas. La tarjeta muestra las horas y cuándo es el primero.
- **Lo que no se puede guardar, se dice.** «Durante 7 días», «hasta el viernes», «cada 15 días» o «el primer lunes de cada mes» no se
  guardan a medias: Insto nombra esa parte y no hace nada.
- **Menos espera cuando Gemini tarda.** En «IA primero», si Gemini no contestó en un segundo y medio, Insto le pregunta también a Groq y
  usa la primera respuesta que sirva. Las consultas a ChatGPT y las tareas para el Dot siguen saliendo con la lectura de Gemini siempre
  que llegue a tiempo. El Centro de salud cuenta cuántas veces se consultó a Groq por demora y cuántas se usó su respuesta.

# Insto 1.113.2

Versión Android 151.

- **El lugar del clima, por su nombre.** En la portada de Insto Main dice «Mar del Plata», sin «Zona de». Si el nombre es largo, sigue en
  una segunda línea en vez de cortarse.

# Insto 1.113.1

Versión Android 150.

- **Menos pedidos que terminan en la interpretación local teniendo Internet.** Insto reutilizaba conexiones que habían muerto mientras
  el teléfono dormía o que la red había cortado sin avisar. Ahora las renueva antes de usarlas. Si Gemini falla por eso, Groq sale por una conexión nueva
  en el mismo pedido.
- **Una conexión caída no suspende al proveedor.** Antes, dos seguidas dejaban a Gemini o a Groq en pausa por 30 segundos. Un proveedor
  lento de verdad se sigue suspendiendo.
- **El Centro de salud lo dice por su nombre:** «Una conexión que había quedado abierta dejó de responder».
- **La voz prueba Internet aunque Android todavía no haya confirmado la red.** Lo intenta hasta 4 segundos y después transcribe en el
  teléfono. Sin red, va directo al teléfono. El audio se conserva siempre y «Solo local» no sube nada.

# Insto 1.113.0

Versión Android 149.

- **El dictado no pierde nada.** Cada frase se guarda en el teléfono apenas la decís, y su audio se borra recién cuando el texto está
  escrito. Una pantalla apagada, un toque, un cierre o una falla de red ya no se llevan lo dicho.
- **«Reintentar».** Si una parte no se pudo transcribir, la tarjeta dice cuántas faltan y las vuelve a intentar con un toque. El texto
  va a su lugar, o al final si ya lo habías cambiado.
- **La pantalla no se apaga mientras dictás.** A los 2 minutos sin voz vuelve a su tiempo normal. Si salís o la apagás, el dictado se
  detiene y al volver dice por qué.
- **Un dictado nuevo no borra el anterior.** Queda en Notas › Últimos dictados. «Cerrar» también lo guarda; solo «Descartar» borra.
- **«Últimos dictados»**, en Notas: hasta 20, por 30 días. Se abren en la misma tarjeta y se borran de a uno, con «Deshacer», o todos.
  No viajan en ninguna copia.
- **Notas de hasta 20.000 caracteres**, con sus párrafos y su puntuación. Las largas se ven plegadas. Una que no entra no se guarda
  recortada: Insto dice por qué.
- **WhatsApp de hasta 20.000 caracteres.** La confirmación muestra el texto entero. Los mensajes de más de 512 caracteres, que antes nunca
  se enviaban solos, ahora se verifican completos. Si WhatsApp recorta el texto, no se envía y se avisa.
- **Un solo micrófono para todo el dictado.** Ya no se cierra y se abre en cada pausa. Una frase de más de 5 minutos se parte y sigue.

# Insto 1.112.0

Versión Android 148.

- **Lluvia inminente: no se pierden ni se borran avisos correctos.** Para retirar un aviso hacen falta dos consultas seguidas sin esa
  lluvia. Si el teléfono no consigue una posición nueva, usa la última de hasta una hora antes que tu localidad habitual, y lo que
  se ve en un lugar no toca los avisos del otro.
- **Menos avisos apurados por una lluvia débil.** Sale enseguida desde 2,5 mm/h. De 1 a 2,5 mm/h consulta también 4 puntos a 2,5 km
  y avisa si la mayoría coincide. Si no responden, avisa como antes. Esas consultas cuentan en el cupo.
- **Dice la intensidad de toda la lluvia.** Una que empieza suave y se hace fuerte se anuncia como fuerte. Si cambia, se corrige la
  misma notificación, sin sonido.
- **No confirma dos veces con los mismos datos.** Le pregunta a Rainbow cuándo renovó su pronóstico.
- **Vuelve a probar antes.** Después de una falla consulta a los 10 minutos, y mientras hay un aviso en pie, también. De noche, una
  pregunta pendiente ya no despierta el teléfono.
- **El aviso abre su mismo pronóstico** durante 10 minutos.
- **«¿Llovió?» pregunta menos.** Si Rainbow y la estación del SMN más cercana coinciden, se responde sola. La pregunta llega a los 70
  minutos. Los avisos retirados van aparte, y los aciertos se cuentan desde esta versión, con los anteriores en un renglón. Desde
  10 lluvias muestra el error típico de la hora.

# Insto 1.111.0

Versión Android 147.

- **«¿Cuándo llueve?» y «¿Cuándo para?» miran minuto a minuto.** Con la clave de Rainbow guardada, combinan su pronóstico de las
  próximas 4 horas con el de Open-Meteo. Cuanto más lejos está la lluvia, menos precisa es la respuesta, y si las dos fuentes no
  coinciden lo dice. Estas preguntas envían a Rainbow las coordenadas del lugar, redondeadas a unos 100 metros, aunque el aviso
  esté apagado. Sin clave, responde Open-Meteo, como antes.
- **Frases nuevas.** «¿Está por llover?», «¿en cuánto llueve?», «¿falta mucho para que llueva?», «¿cuánto falta para que pare de
  llover?». Después de una respuesta de lluvia, también «¿falta mucho para que pare?».
- **Lluvia inminente: cada lluvia tiene su aviso.** Una segunda lluvia separada por 40 minutos o más ya no queda sin avisar. Si el
  comienzo se corre, se actualiza la misma notificación, sin sonido. Un minuto suelto de lluvia ya no cuenta como «llueve ahora».
- **El aviso dice la hora.** «Lluvia probable cerca de las 14:35». Si usó tu localidad habitual por falta de ubicación, lo aclara.
  Al tocarlo abre «¿Cuándo llueve?» para ese lugar.
- **El radar aprende antes.** En menos de 3 horas en vez de unas 12.

# Insto 1.110.0

Versión Android 146.

- **El dictado tiene sus dos círculos.** Mientras dictás, y también mientras transcribe lo último, abajo quedan solo el botón
  redondo, grande y al centro, para terminar, y a su lado un círculo de grafito con una cruz para cancelar. Se van el campo
  de texto, las herramientas y la cruz chica de arriba.
- **Atrás funciona en el dictado.** Desde «Editar» o «IA» vuelve al texto; desde el texto o mientras dictás, sale del dictado.
  Antes cerraba Insto o volvía a la pill con el dictado abierto.
- **No se pierde texto por un toque.** Si ya hay palabras dictadas, la cruz y atrás preguntan antes de descartar.

# Insto 1.109.0

Versión Android 145.

- **Lluvia inminente anota también lo que se le escapa.** Si empieza a llover sin aviso previo, lo registra una sola vez y después
  pregunta «¿Llovió?». Una pausa corta ya no dispara un aviso nuevo.
- **Avisa lluvias débiles que ve tarde.** Si ya no hay tiempo para una segunda consulta, avisa cuando la lluvia parece sostenida.
- **Consulta más seguido.** Cada 20 minutos en vez de 30, y cada 10 desde un 10 % de probabilidad en las próximas 3 horas.
- **El aviso del SMN en la misma notificación.** Si hay uno a corto plazo vigente en el lugar, aparece al expandirla.
- **Radar argentino como segunda fuente.** Usa el radar SINARAME más cercano, con su propio aprendizaje, y lo compara con Rainbow
  en cada lluvia. No se le envía la ubicación. Por defecto solo registra; «Usar el radar para confirmar» permite que adelante el
  aviso de una lluvia débil. Nunca frena un aviso.
- **Resumen por fuente.** Cuánto acertó y cuántas lluvias previó cada una, con las omisiones aparte.

# Insto 1.108.0

Versión Android 144.

- **El dictado se termina con el botón redondo.** El círculo animado de la pill y de Insto Main ya no queda gris mientras
  dictás: sigue tu voz, termina el dictado al tocarlo y muestra cuando transcribe lo último. Se va el botón rectangular
  «Terminar», «Descartar» pasa a ser una cruz arriba a la derecha y el texto gana ese lugar.

# Insto 1.107.0

Versión Android 143.

- **Lluvia inminente (prueba).** Un aviso unos 15 minutos antes de que empiece a llover donde está el teléfono, con el
  pronóstico de Rainbow Weather. Está en Ajustes › Sugerencias proactivas, apagado, y necesita una clave propia de Rainbow.
  Al encenderlo, las coordenadas del teléfono se envían a Rainbow, redondeadas a unos 100 metros.
- **Mide si acierta.** Después de cada lluvia prevista pregunta «¿Llovió?», sin sonido y nunca entre las 23:00 y las 7:00. En
  Ajustes está el resumen, «Está lloviendo y no me avisó» y el botón para borrar el registro.
- **Un aviso por lluvia.** Si el pronóstico cambia antes de empezar, el aviso se retira solo. Durante una escena no avisa, pero
  registra el caso.
- El «Aviso de lluvia» de la mañana y las tarjetas del clima no cambian.

# Insto 1.106.0

Versión Android 142.

- **Un día ya no se toma por una ciudad.** «Clima para el sábado», «para el finde» o «para año nuevo» buscaban una localidad
  con ese nombre. «Clima en casa» usa tu localidad habitual.
- **Pronóstico de cualquier día hasta 7 días y del fin de semana.** «Clima el sábado», «para el jueves 31», «el viernes en Mar
  del Plata», «¿va a llover el domingo?». Si no hay datos de ese día, lo dice: nunca muestra otro.
- **La tarjeta de otro día no espera la temperatura de ahora.** Aparece con lo pedido y se completa después.
- **Insto Main muestra el último clima apenas se abre,** en gris y con su antigüedad. Si el teléfono estaba sin red, vuelve a
  consultar cuando la red regresa; si falló la fuente, a los 2, 5 y 10 minutos. Deslizar Hoy hacia abajo también lo actualiza.
- **Preguntar por el cronómetro no lo arranca.** «¿Cuánto lleva?», «¿cómo va?» y «mostrame el cronómetro» solo responden.
  «Cronómetro», «poné» y «abrí el cronómetro» lo siguen iniciando.
- **«¿De la mañana o de la tarde?» se pregunta en el teléfono,** sin consultar a la IA, cuando es lo único que falta en un
  evento, una alarma o un recordatorio. En un recordatorio con día, también si falta la hora.
- **Clima de ciudades de otros países.** «Clima en Madrid», «en Córdoba, España». Usa Open-Meteo y la fecha de ese lugar. Si
  hay varias ciudades parecidas, pide el país. La localidad habitual sigue siendo argentina.
- **Recordatorios antes o después de un evento.** «Recordame mandar la tarea 15 minutos antes de la clase con Juliana»,
  «cuando termine la reunión con Juan». Muestra el evento y la hora exacta antes de guardar. Si el evento cambia de hora, el
  aviso también; si se borra, avisa a la hora que tenía y lo aclara. Son para una sola vez.

# Insto 1.105.0

Versión Android 141.

- **De viaje, Insto nombra un solo lugar.** La portada, «clima», la lluvia, mañana y «Mi día» usan la misma ubicación y el
  mismo nombre. Antes cada dato buscaba la suya y podía decir la estación, la localidad del pronóstico o «Zona de…».
- **Si te movés más de 5 km, cambian todos juntos** y la portada vuelve a consultar. Sin una posición verificada queda el
  último lugar: no vuelve solo a la localidad habitual.
- **Tocar «Ubicación» en modo Habitual pasa a Adaptativo.** Antes cambiaba la tarjeta y dejaba la portada en tu ciudad.
  «Volvé a mi ubicación habitual» o el toque largo lo deshacen.
- **Las mismas fuentes en todos lados.** «Tu día» muestra el mismo pie que la tarjeta. Si el SMN tarda, por 6 horas se
  conserva su último pronóstico, en lugar de saltar a su modelo o a Open-Meteo. Fuera del país, una falla ya no lo devuelve al SMN.
- **Tres tarjetas: hoy, mañana y lluvia.** «Clima», «¿qué temperatura hace?», «sensación térmica», «pronóstico de hoy» y la
  temperatura de Insto Main abren la de hoy. Cada una lleva a las otras dos.
- **Insto Main toma cada lectura nueva de las tarjetas,** vuelve a preguntar al abrirlo y revisa la temperatura cada 10
  minutos. Podía quedar 30 minutos atrasado. También se actualiza al cambiar la localidad habitual.
- **«Clima» suelto se entiende en el teléfono,** también «clima de mañana» y «clima en Rosario».
- **«Tu día» tiene un solo botón,** «Actualizar clima». Los lugares se escriben con tildes.

# Insto 1.104.0

Versión Android 140.

- **La evaluación del Laboratorio sigue aunque salgas de la pantalla.** Al volver ves el progreso, los resultados parciales
  y Cancelar. Nunca corren dos a la vez.
- **Cada frase terminada queda guardada.** Si Android cierra Insto, podés continuar sin repetirlas, siempre que no hayan
  cambiado la versión, el corpus ni los modelos. La frase que estaba en curso se vuelve a pedir.
- **El informe separa cada paso:** primer intento, después del respaldo y después de los reintentos del Laboratorio. Agrega
  el tiempo real y cuánto se esperó por la cuota.
- **Quedarse sin tiempo ya no cuenta como una falla de Gemini.** Un pedido que agotó su plazo antes de llamar no suspende el
  servicio. Una demora real de Gemini sigue contando.
- **Las estadísticas de IA dicen lo que pasó.** Un pedido complejo cuenta como complejo, una respuesta que Insto no pudo
  usar cuenta como descartada y Groq suma un éxito solo cuando su respuesta se pudo leer.
- **Personalizado:** «IA primero» mira el modelo que le toca a cada pedido. Antes, con la extracción a cargo del teléfono,
  ignoraba el modelo elegido para pedidos complejos.

# Insto 1.103.1

Versión Android 139.

- **La biblioteca de Spotify vuelve a sincronizarse completa.** Los álbumes guardados se piden de a 20, porque los 50
  juntos podían pasar el tamaño máximo que Insto acepta. Si falla una página, se usan las anteriores.
- **Un tema que quitaste de favoritos desaparece del catálogo aunque fallen los álbumes.** Antes, una falla de los álbumes
  conservaba también los temas viejos.
- **Las fallas de una versión anterior ya no se muestran como actuales.** Pasan a «Evidencia desactualizada» hasta que uses
  la función otra vez, y la primera falla nueva cuenta como una. Los totales históricos no cambian.
- **Lo que falló hace más de una semana ya no aparece como «Disponible»** solo porque su configuración está bien.
- **«Todavía no se usó» aparece solo en lo que nunca se usó.** Para el resto, la pantalla, la voz y el informe dicen lo
  mismo: que ya se usó y qué falta para darlo por verificado.
- **Una falla al publicar el catálogo del agente dice su causa:** sin red, límite de pedidos, error del servidor, respuesta
  inválida o credencial rechazada. Antes, casi todas decían que el servidor estaba caído.
- **El catálogo del agente se publica solo cuando cambia algo:** una regla, una rutina, un permiso, la configuración o el
  problema de una función. Antes salía también cada vez que se renovaba la fecha de una comprobación. Después de una
  publicación fallida, el próximo intento vuelve a publicar.

# Insto 1.103.0

Versión Android 138.

- **El Centro de salud dice lo que pasa, no lo que está configurado.** Una función que falla varias veces seguidas aparece
  como «Degradada» o «Fallando» aunque su clave, su permiso y su configuración estén bien. Antes, a los 15 minutos una
  comprobación de configuración la devolvía a «Disponible».
- **Una falla aislada no es un aviso.** Va a «Fallas aisladas» y sube a «Para revisar» si se repite. Lo que falló y volvió a
  funcionar queda en «Se recuperaron».
- **«Evidencia desactualizada» ya no se confunde con «Sin verificar».** Y cuando Insto no prueba algo solo, dice por qué
  (reproduciría música, mandaría un mensaje, encendería un dispositivo).
- **Spotify y la música cuentan lo que de verdad pasó:** la reproducción y la sincronización de tu biblioteca tienen su
  propia fila, con las sincronizaciones a medias aparte.
- **Un corte es un incidente.** El historial junta lo que falló por la misma causa, con su comienzo, su cierre y las
  funciones que tocó, y solo culpa a un servicio externo cuando hay evidencia.
- **Informe técnico, esquema 2.** Suma métricas de 1 hora, 24 horas, 7 días y por versión instalada, llamadas reales a la IA
  por función, proveedor y modelo, el recorrido de los últimos pedidos, regresiones entre versiones y recomendaciones. Los
  porcentajes y percentiles salen solo con casos suficientes. Los campos anteriores siguen igual y no lleva textos ni claves.
- **Las cuentas no mezclan todo.** Un rechazo por contenido, una cancelación o un pedido que no llegó a salir dejaron de
  contar como falla. Los totales viejos se conservan; hasta esta versión incluían esos casos.
- **El envío al agente ya no depende de qué parte de Insto se use primero.** Según el orden de arranque, el transporte de
  Slack podía quedar sin definir.

# Insto 1.102.0

Versión Android 137.

- **Con «IA primero», un destino claro sale sin tarjeta.** «Averiguá cuánto sale inscribir una película en Berlinale» va al
  Dot y «Dame cinco ejercicios de subjuntivo» a ChatGPT, como en «Clásica». Siguen preguntando los pedidos ambiguos, los que
  traen texto compartido, los que mezclan una acción del teléfono con una tarea y los que interpretó el respaldo.
- **«Lo sugirió el intérprete de respaldo» aparece solo cuando es cierto.**
- **Con el teléfono bloqueado, nada sale al Dot ni a ChatGPT.** Insto te pide desbloquearlo y manda ese pedido una sola vez,
  sin volver a escucharlo ni a interpretarlo. Si cancelás, pasa un minuto o hacés otro pedido, no sale nada y no perdés lo que
  escribiste o grabaste. Linterna, volumen, música, temporizadores y escenas siguen igual.
- **Bloqueado, tampoco se muestra ni se lee lo que pediste antes.** «¿Ya respondió?» te dice solo el estado.
- **Laboratorio.** La evaluación suma 30 frases de destino (187 en total), cuenta como error preguntar por un destino claro
  («preguntó de más») y avisa si algo saldría con el teléfono bloqueado.

# Insto 1.101.0

Versión Android 136.

- **Las notas nunca se borran solas.** El máximo de notas sueltas pasa de 100 a 1000 y, si se llena, Insto no guarda la
  nueva, no toca las que tenés y te lo dice. Lo que escribiste o dictaste no se pierde. Al sumar una copia, avisa cuántas
  notas quedaron afuera. «Deshacer» devuelve siempre la nota borrada.
- **«Anotá que viene el plomero y recordame…» guarda la nota.** Antes decía «Esa nota ya estaba» y no la guardaba. Si no
  hay lugar para la nota, tampoco guarda el recordatorio y lo avisa.
- **La copia de Insto admite hasta 8 MB** (antes 1 MB), para que entren mil notas largas. Las copias anteriores se leen igual.
- **«¿Cómo viene mañana?» muestra los recordatorios de mañana**, no los de hoy. Los que se repiten salen en cada día que
  les toca, y los que esperan un lugar o un estado, solo si no vencen antes. Inicio sigue mostrando los de hoy.
- **Las escenas se sugieren también para eventos lejanos.** Insto mira las próximas 24 horas (antes 6): a las 21:00 ya deja
  programada la sugerencia para la clase de las 9:00. Sin eventos que coincidan, vuelve a mirar en 12 horas, y también cuando
  cambia el calendario. Las reglas no cambian: 5 minutos antes, silencio de 23 a 7 y nada se activa solo.

# Insto 1.100.0

Versión Android 135.

- **La accesibilidad vuelve sola después del banco.** Con un permiso que se da una sola vez desde una computadora, Insto
  reactiva su accesibilidad al salir de la app bancaria, al terminar los 2 minutos de la pausa manual o al abrir Insto.
  «Reactivar accesibilidad» y el ícono de dinero la reactivan sin pasar por los ajustes de Android.
- **Los pasos están en Ajustes › Modo banco**, con el comando para copiar, el estado real, la última reactivación, un
  interruptor y «Probar». Sin el permiso, todo sigue como antes.
- **Con cuidado:** no reactiva con una app bancaria adelante, no toca los servicios de otras apps y, si apagaste la
  accesibilidad vos, no la enciende. Si Android no la reconecta, prueba una vez más y te deja el camino de siempre.

# Insto 1.99.4

Versión Android 134.

- **Menos espera cuando Gemini no contesta.** Con Groq configurado, Insto pasa a él a los 4 segundos, no a los 6,5.
- **Un recordatorio no toma la hora de otro evento.** «Agendá dentista el jueves a las 15 y recordame llevar los estudios»
  pregunta a qué hora recordártelo.
- **«Si llueve, pausá la música»** dice que no puede esperar una condición; ya no ofrece mandarlo a ChatGPT o al agente.
- **Instrucciones más claras para el modelo:** mensajes a otras personas, música sin nombre y títulos de una sola palabra.
- **Evaluación:** dos formas de escribir el mismo día en la agenda cuentan como iguales.

# Insto 1.99.3

Versión Android 133.

- **El Centro de salud ya no pide «Superposición en pantalla».** Insto no usa ese permiso (la píldora flotante funciona con
  el de accesibilidad) y por eso Android no lo mostraba en la lista. El aviso era un error y desaparece solo.

# Insto 1.99.2

Versión Android 132.

- **Dos errores que encontró la evaluación con IA real.** «Poné música» dentro de un pedido doble ya no elige Spotify si no lo
  nombraste. Y «mové la clase del martes al miércoles», dicho un miércoles, la pasa al miércoles siguiente al evento, no a hoy.
- **Instrucciones más claras para el modelo:** pedidos indirectos («está muy fuerte»), acciones a las que les falta un dato y
  prohibiciones que son parte de un mensaje.
- **La evaluación explica más:** muestra qué hubiera dicho Insto en cada error y qué frases no pudo leer ningún modelo.

# Insto 1.99.1

Versión Android 131.

- **«IA primero» llega al modelo.** En la 1.99.0 Gemini rechazaba las llamadas nuevas (error HTTP) y casi todos los pedidos
  terminaban en la gramática del teléfono. La llamada ya no lleva el esquema de respuesta: la forma va en las instrucciones, y
  el teléfono revisa la respuesta igual que antes.
- **La evaluación del Laboratorio separa las fallas.** Una llamada sin respuesta ya no cuenta como pedido mal interpretado, y
  el informe dice qué proveedor falló y por qué. Va más despacio para respetar los límites gratuitos, reintenta cuando los
  alcanza y ya no marca al proveedor como «No operativo» en el Centro de salud.

# Insto 1.99.0

Versión Android 130.

- **IA primero.** El teléfono resuelve solo lo que entiende completo. Lo demás lo interpreta un modelo en una sola llamada,
  y Insto revisa los datos, pide confirmación cuando corresponde y ejecuta. Antes, «agregá pan a la lista del súper y mandale
  a mamá que llego tarde» terminaba como el nombre de una lista.
- **Nada queda a medias en silencio.** Si una parte del pedido no se puede hacer, Insto dice qué entendió y qué falta, y no
  hace nada. Sin conexión, si leyó solo una parte, lo avisa antes de hacerlo.
- **Más pedidos a la vez y más formas de decirlos.** Recordatorios, notas, listas, mensajes, temporizadores y brillo se
  pueden combinar en un plan. El clima se sigue pidiendo solo. Las fechas como «el lunes 28», «en dos semanas» o
  «Nochebuena» se convierten y se verifican.
- **«No me dejes olvidar de…»** pide un recordatorio; ya no se confunde con una prohibición.
- **Bien al primer intento.** El Centro de salud muestra cuántos pedidos salieron bien de una en los últimos 7 días, por
  teléfono y por modelo, y cuánto tardaron. No guarda lo que dijiste.
- **Laboratorio.** «Evaluar el corpus con IA real» compara los dos caminos sobre 157 frases, sin ejecutar nada.
- **Para volver atrás:** Ajustes › Modelos de IA › Interpretación › Clásica. Es una opción temporal.

# Insto 1.98.0

Versión Android 129.

- **Notas y recordatorios en la copia de Android.** Tus notas, listas y recordatorios (con hora y por estado) entran en la
  copia de seguridad del teléfono. Al instalar Insto en un teléfono nuevo con esa copia, vuelven solos, una única vez, con
  sus alarmas. Los que ya vencieron no vuelven. Se apaga en Ajustes › Copia de seguridad, y al apagarlo se borra esa copia.
  No lleva claves, órdenes del Dot, historial ni otros ajustes.
- **Última copia completa.** Ajustes › Copia de seguridad dice cuándo exportaste la última. Si pasaron más de 30 días, o
  nunca hiciste una, lo recuerda una línea ahí y en el Centro de salud, sin notificaciones. Cuenta solo la copia con claves y
  con todas las categorías que tienen datos.
- **Escenas interrumpidas.** Si Android cierra Insto en medio de una escena, igual termina a su hora o con «terminá modo X» y
  devuelve No molestar, el timbre y el brillo. Lo que cambiaste a mano se respeta: también el brillo automático que volviste
  a activar, y otra app que esté sonando. Un temporizador o un mensaje que pudo haberse hecho no se repite, y la tarjeta lo dice.
- **Recordatorios por estado sin permiso de notificaciones.** Esperan a que lo des. Antes se daban por cumplidos sin mostrarse.

# Insto 1.97.0

Versión Android 128.

- **Eventos que se repiten.** «Agendá clase todos los martes a las 18», «los lunes y miércoles», «de lunes a viernes» o
  «todos los días» preparan un evento que se repite, desde la próxima fecha que corresponde. La vista previa lo dice
  («los martes a las 18:00 · empieza el mar 29/12») y el Calendario lo recibe antes de guardar. Editarlo, corregirlo o
  pedirlo otra vez no pierde la repetición.
- **Lo que no se puede repetir se dice.** Con «hasta marzo», «cada dos semanas» o «todos los meses» Insto no prepara
  nada. Antes podía quedar un evento único.
- **Títulos limpios.** «Agendá reunión este viernes a las 15» se llama «reunión», y «examen el martes 29 de diciembre»,
  «examen». Si el día de la semana no coincide con la fecha, Insto pregunta.
- **Encontrar el evento.** «La clase de Juliana» encuentra «Clase con Juliana», «el evento dentista» busca «dentista» y
  «la reunión de las 10» busca a las 10 y a las 22. Cancelar y mover siguen pidiendo confirmación.
- **Recordatorios en otro orden.** «Recordame cuando llegue a casa regar las plantas» ya funciona, también con comas,
  con «que» y con «al llegar a casa».
- **Música.** «Más bajo», «bajito», «más fuerte» y «más alta» cambian el volumen; «otra vez» y «de nuevo» siguen con lo que
  sonaba. Aleatorio, o con una hora o una demora, se avisa que no está disponible. Antes todo eso se buscaba como canción.
- **Notas.** «Anotá en la lista del súper tomate» agrega a esa lista. «Anotá pan y recordame mañana a las 9 de la mañana
  comprarlo» anota «pan» y ofrece el recordatorio; si una parte no se entiende, no guarda nada.
- **Apodos.** «La reunión es larga» ya no busca un contacto ni pide el permiso: «X es Y» es un apodo solo si Y es alguien
  de tus contactos.

# Insto 1.96.0

Versión Android 127.

- **Temporizador y cronómetro en las notificaciones.** El tiempo se ve grande, en el cuerpo, con el nombre y la hora de
  fin debajo. Antes estaba en letra chica en el encabezado.
- **Sin la barra de progreso.** Marcaba mal: dependía de que Insto la corrigiera cada minuto y Android demoraba esa
  corrección en segundo plano. La cuenta la lleva el sistema y no depende de Insto.

# Insto 1.95.0

Versión Android 126.

- **Órdenes del Dot que se perdían.** Un aviso de Slack que llega durante la espera entre lecturas ya no se descarta: queda
  una sola lectura para cuando termine la espera, y se respeta el límite que pide Slack.
- **Escenas sugeridas por wifi.** Insto detecta la llegada y la salida aunque ya estuvieras conectado al abrirlo, sin
  repetir la sugerencia. El aviso de lluvia que espera Internet ya no se pisa con esto.
- **La música no vuelve sola.** Si una escena termina por su hora o su condición, la música queda en pausa. Vuelve solo si
  terminás la escena vos o tocás «Deshacer».
- **Temporizador de las escenas.** Es el de Insto, con su nombre. Reintentar la escena no lo duplica y terminarla no lo
  cancela.
- **Copia de Insto más completa.** Suma escenas, reemplazos de texto, preferencias de destino y ajustes de las sugerencias.
  Las copias anteriores se siguen restaurando. Un dato inválido se omite y se avisa, y el resto se restaura.
- **Menos envíos a la bitácora.** Bloquear o desbloquear el teléfono ya no genera un envío propio.
- **Alertas de ubicación olvidadas.** Las que ya no usa ningún recordatorio, escena ni «hasta que…» se quitan también
  después de que Insto se reinicia.

# Insto 1.94.0

Versión Android 125.

- **Recordatorios a una hora.** «Recordame a las 8 de la noche sacar la basura», «recordame el 15 de enero a las 10 de la
  mañana renovar el carnet», «avisame a las 20:00 que saque la basura», «haceme acordar mañana a las 9 de la mañana de llamar
  a Juan». También se repiten: «todos los días», «de lunes a viernes». Se resuelven en el teléfono, sin IA ni red.
- **Pregunta solo lo que falta.** «Recordame comprar pan» pregunta cuándo. «Recordame mañana sacar la basura» pregunta la
  hora. Antes de guardar muestra el texto, el día y la hora.
- **El aviso** trae «Hecho» y «Recordarme en 10 min». Si el teléfono estaba apagado, avisa una sola vez al volver y dice la
  hora original. Si cambia la zona horaria, se conserva la hora elegida.
- **Los dos tipos juntos.** «¿Qué recordatorios tengo?», «borrá el recordatorio de la basura», Ajustes → Recordatorios, el
  resumen del día y la copia de Insto incluyen los recordatorios a una hora.

# Insto 1.93.0

Versión Android 124.

- **Alarmas que se repiten.** Los días van antes o después de la hora: «de lunes a viernes», «los días de semana», «los
  lunes y miércoles», «los fines de semana», «despertame todos los días a las 7 de la mañana».
- **Más formas de decir la hora.** «8 y 10 de la mañana», «20 y 15», «al mediodía», «a medianoche» y «3 de la madrugada».
- **«Despertame a las 7» ya no pregunta.** Entre las 4 y las 11, sin otro dato, es de la mañana. «Alarma a las 7» sigue
  preguntando.
- **«El sábado a las 9» es un solo día.** El Reloj recibe una hora, no una fecha: Insto pone la alarma solo si esa hora
  llega antes ese día. Si no, lo explica y no crea nada.
- **Eventos con final y en otro orden.** «Agendá reunión mañana de 15 a 17», «agendame mañana a las 15 reunión con Juan».
  «Agendá reunión mañana a las 15 en Expanish» guarda el lugar en el título. Un horario al revés o incompleto se pregunta.
- **«El próximo martes» nunca es hoy** y ya no queda «próximo» en el título. «Agendá reunión el martes a las 9», dicho un
  martes a las 10, es para el martes siguiente. «¿Qué tengo el martes?» puede seguir siendo hoy.
- **Pedidos que se entendían mal.** «Contame 10 minutos» pone un timer. «Llamá a Juan ahora» busca a Juan. «Llamá a Juan en
  10 minutos» explica que Insto no programa llamadas. «Subí el volumen de la música» sube el multimedia, y el del timbre
  o la alarma no se toca. «Poné otro timer de 10 minutos» suma uno a los que ya corren.

# Insto 1.92.0

Versión Android 123.

- **Fechas sin año.** «Agendá dentista el 15 de enero» dicho en diciembre es el 15 de enero que viene. Vale para crear,
  consultar, cancelar y mover, con «15 de enero» y «15/1». Hoy sigue siendo hoy y un año dicho se respeta. «Mostrame mi
  agenda desde el 28 de diciembre hasta el 5 de enero» cruza el año. Si la fecha no es de este año, la respuesta o la
  confirmación muestra el año.
- **Duraciones que se entendían y después se rechazaban.** Andan «sumale 5 minutos al timer», «adelantá 30 segundos»,
  «retrocedé 15 segundos», «cancelá el timer de 10 minutos» y «modo clase por 45 minutos». Una duración distinta de la
  pedida se sigue rechazando.
- **El texto de un mensaje ya no se toma como una condición.** «Mandale un mensaje a Juan que diga si puede mañana» y
  «…que diga avisame cuando llegues» llegan a la confirmación con el texto completo. «Si llueve, mandale un mensaje a
  Juan…» sigue sin hacerse.

# Insto 1.91.0

Versión Android 122.

- **Limpieza de la parte que interpreta tus pedidos.** Se van experimentos que ya habían dado su respuesta y código sin
  uso. Los pedidos se entienden igual que antes, salvo los del punto siguiente.
- **Cuatro familias de pedidos se resuelven siempre en el teléfono, sin consultar a la IA:** «seguí contando el tiempo»,
  «dejá de contar el tiempo», «pará lo que estoy escuchando» y «prepará una foto con la cámara». Antes había que
  activarlas desde «Reglas en prueba».
- **Perfil Inteligente:** se retira. Si lo tenías elegido, queda Automático con el resto de tu configuración.
- **Ya no están** el modo sombra, las comparaciones de modelos y de arquitecturas, «Reglas en prueba» ni «Operaciones
  anticipadas» del Centro de salud. El resumen de llamadas a la IA queda en «Llamadas a la IA».
- **«Arquitectura de Decisions»:** queda solo la clásica y se va el selector. En la prueba completa del 22/12/2026 acertó el
  destino en 295 de 300 pedidos, contra 293 de la multidimensional, y en 50 de 50 tareas del agente, contra 45 de 50.
- **Se conservan** los casos del Laboratorio, el Laboratorio de enrutamiento, «Lo que resolvió la IA» y las frases y
  correcciones que enseñaste. Los respaldos anteriores se restauran igual.

# Insto 1.90.0

Versión Android 121.

- **«Cuánto falta para…» ya no es siempre un viaje.** Calcula una ruta solo si decís «llegar», una dirección con altura
  o esquina, o un lugar guardado. «¿Cuánto falta para que suene el timer?» consulta el temporizador. Lo demás («para
  navidad», «para mi cumpleaños») sigue el camino normal.
- **Tu agenda no va a ChatGPT por una regla del teléfono.** «¿Qué es lo próximo que tengo en la agenda?» se responde con tu
  calendario. Lo mismo vale para mensajes, notificaciones, alarmas y contactos: ninguna regla local los manda a ChatGPT.
- **«Llamá a mamá por WhatsApp» ya no marca por teléfono.** Insto dice que todavía no hace llamadas de WhatsApp y que podés
  pedir «llamá a mamá».
- **«Subí el volumen 10» sube diez puntos.** Antes lo dejaba en 10 %. «Al 10» y «a 10» siguen siendo el valor exacto.
- **Alarmas:** entiende «8 menos cuarto», «menos diez» y «menos cinco», y «despertame en 20 minutos» o «dentro de 8 horas».
  Si pasan más de 24 horas, lo explica y no la pone.
- **Volumen y brillo sin repreguntar:** «poné el volumen en 30», «subí el volumen un poco», «subí el brillo al máximo».
- **Más pedidos sin consultar a la IA:** «subí el brillo» (20 puntos), «sacá el silencio», «poné el celu en vibrador», «cuánta
  batería me queda», «pasá de canción» y «avisame en 10 minutos que saque la pizza».
- **Las preguntas generales se reconocen mejor:** «¿Quién es el mejor director argentino?» ya no se confunde con un pedido
  del teléfono.
- **Un registro dañado ya no borra los demás** en los envíos al agente, el seguimiento de pedidos y la bitácora. Se deja
  de lado solo ese, se guarda una copia del archivo, el adjunto se conserva y queda anotado en el Centro de salud.

# Insto 1.89.1

Versión Android 120.

- **Solo para teléfonos de 64 bits:** Insto deja de llevar las bibliotecas de 32 bits. No se puede instalar en un
  teléfono cuyo Centro de salud no muestre `arm64-v8a` en «Procesador».

# Insto 1.89.0

Versión Android 119.

- **Un temporizador dañado ya no borra los demás.** Se descarta solo ese y los otros siguen. Si no se puede leer nada de
  la lista, Insto guarda una copia aparte antes de escribir encima.
- **Aviso de temporizador perdido:** si uno terminó hace más de 15 minutos y el teléfono no pudo sonar (apagado, por
  ejemplo), aparece una notificación sin sonido con su nombre o duración y la hora en que terminó. Es una sola aunque
  sean varios, y no se repite. Hasta 15 minutos de atraso suena como siempre.
- **Otras apps ya no pueden darle órdenes internas a Insto.** Desde afuera solo entra texto o contenido compartido
  («Entender con Insto», texto seleccionado). Una app ajena tampoco puede hacer que Inicio abra el micrófono.
- **App más liviana:** la versión para instalar deja de llevar bibliotecas para procesadores que no son de teléfonos.
  El Centro de salud muestra qué procesador tiene el tuyo («Procesador»), también en «Copiar informe».
- **«Abrí tal app»:** la lista de apps se lee una vez, en segundo plano, y se actualiza cuando
  instalás, borrás o deshabilitás una, o cambiás el idioma.
- **Un pedido se interpreta en 12 segundos como máximo**, contando todas las consultas. Antes algunas revisiones
  empezaban a contar aparte. Si el tiempo se acaba, queda lo que ya se había entendido.
- **Accesibilidad, con menos eventos:** mientras no hay un envío automático en curso, Insto solo recibe los cambios de ventana.
  Lo demás se activa al preparar un envío de WhatsApp o de ChatGPT y se apaga al terminar.
- **El historial de envíos se guarda en segundo plano**, en orden y antes de que el pedido salga. Si cerrás el panel
  justo en ese momento, el pedido no sale y el historial lo dice.

# Insto 1.88.0

Versión Android 118.

- **La onda de grabación ya no puede cerrar Insto:** si el lienzo quedaba más bajo que una barra, el cálculo del alto
  fallaba. Es la causa probable, sin confirmar, de los cierres del 12/12 y del 14/12. Con tamaño normal se ve igual.
- **El registro de cierres dice la causa real:** guarda el motivo, el estado y la importancia que dio Android, y los
  muestra en «Ver cierres» y «Copiar informe». Distingue pantalla abierta de servicio activo y, si hubo varios tipos de
  cierre en la semana, cuenta cada uno. Los errores silenciosos llevan la fecha del último.
- **Un archivo que sube ya no frena un texto para el Dot.** Se conserva el orden entre los textos y dentro de cada hilo.
- **Sin token de Slack, la cola espera sin gastar batería** y sigue sola apenas guardás uno. Los vencimientos se avisan
  igual.
- **El comentario largo de un archivo llega entero:** antes se cortaba a los 3900 caracteres sin avisar. Ahora va como
  un segundo archivo del mismo mensaje, así el Dot lo toma como un solo pedido.
- **Un acuse nuevo no espera el reintento de otro envío** (podía demorarse hasta 15 minutos).
- **Un solo aviso por envío que no salió**, con sus acciones. Antes podían aparecer dos.
- **Menos lecturas:** los pedidos en espera ya no se releen cada vez que cambia la señal.

# Insto 1.87.0

Versión Android 117. Incluye también lo de «Sin versión todavía», más abajo.

- **Los pedidos al Dot salen al volver la red:** un pedido hecho sin señal espera hasta 2 horas y sale solo, una vez.
  Antes vencía a los 30 minutos sin haberse intentado.
- **«Mandar todos»:** con dos o más envíos en «Pedidos en espera», se mandan juntos desde el panel, Inicio o la
  notificación. Resolver uno ya no esconde que quedan otros.
- **Los envíos en espera no se pierden:** duran 24 horas, no ocupan el lugar de los pedidos del panel e Insto avisa una
  vez, sin sonido, cerca de una hora antes de que venzan.
- **La cola y el estado ya no se pisan:** compartían el número de trabajo de Android, y programar uno podía frenar al otro.
- **Cambio de red:** al pasar de wifi a datos (o al revés), Insto cierra las conexiones que habían quedado abiertas sin
  uso, para que el primer pedido no espere por una que ya no sirve. Lo que está en curso no se corta.
- **Qué compilación tenés:** Ajustes (al final) y el Centro de salud muestran versión, código y commit, y el registro de
  cierres los guarda.

# Sin versión todavía: dictado, cuentas y aprendizaje

- **Ajustes, ordenados:** ocho categorías cortas (Asistente y panel, Inicio y apariencia, Voz e IA, Agente y ChatGPT,
  Personal, Automatización, Servicios y Mantenimiento) en lugar de un cajón de diez secciones llamado «Puesta en
  marcha». El buscador muestra una sola lista, sin repetidos, y primero lo que se llama como lo que escribiste.
  - Todo lo que se envía solo en ChatGPT está junto, en **Agente y ChatGPT › Envío en ChatGPT**, con su diagnóstico.
  - **Panel y formas de abrirlo** suma el botón flotante y la tecla de volumen, que funcionaban sin control a la vista,
    y «Abrir teclado», que estaba en Transcripción.
  - Insto Context pasa a Personal; los atajos según tus hábitos, a Automatización; responder WhatsApp, a Servicios.
  - Transcripción, Interpretación y Frases aprendidas se abren directo, y guardar una clave desde Ajustes no te saca de
    esa pantalla. El diccionario personal se edita en un solo lugar.
  - Se fueron dos interruptores que no hacían nada: «Volver a Maps o Waze» (Insto vuelve siempre a la app anterior) y
    «Modo de voz nocturno». Una copia de seguridad vieja se restaura igual y los saltea.
- **«Abrí los ajustes del clima» abre los ajustes del clima:** también «abrí los ajustes de lugares» y las demás
  secciones de Insto, que terminaban en «No encontré una aplicación…». El wifi, el Bluetooth, la pantalla y el resto de
  los ajustes de Android siguen como estaban, y una app instalada con ese nombre gana.
- **«Si podés» ya no es una condición:** «si podés prendé la linterna», «cuando puedas apagá el wifi» o «che, si no es
  molestia, poné una alarma a las 7» se resuelven en el teléfono, sin Internet y sin IA, igual que la orden sin la
  cortesía. Una condición de verdad («si llueve…») sigue sin ejecutarse. Ver
  [`docs/INTERPRETACION-HIBRIDA.md`](../INTERPRETACION-HIBRIDA.md#fórmulas-de-cortesía-sin-decisions).
- **Cancelar corta de verdad:** varias lecturas y guardados seguían de largo al cancelarse, como si solo hubieran
  fallado. Ahora se detienen, y un guardado o una restauración de copia que se cancela a mitad de camino vuelve a lo que
  había.
- **Un audio cancelado no se envía:** si se cancela mientras se transcribe la grabación del botón de Inicio, no queda
  nada en la cola del agente y el archivo temporal se borra. Si la transcripción falla de verdad, el audio se manda como
  siempre, y lo que la cola ya aceptó sale aunque cierres Insto.
- **Red: si una dirección no conecta, se prueba la siguiente:** cuando Gemini, Groq, Slack, Spotify u otro servicio
  tiene varias direcciones y la primera no abre la conexión, Insto prueba las demás dentro del mismo plazo, sin que una
  que no responde lo gaste todo. Solo se repite la conexión: un pedido que pudo haber salido nunca se manda dos veces.
- **Las palabras ya no rechazan pedidos:** «cuando abre el museo», «cuando vence mi próxima factura», «si llueve,
  ¿conviene salir en bici?», «imaginate un mundo sin internet» o «si baja el dólar avisame» ya no se rechazan por tener
  un «cuando», un «si», una cita o una hipótesis: van a ChatGPT o al agente según corresponda. Una acción del teléfono
  con condición («apagá el wifi cuando llegue a casa») sigue sin ejecutarse, ahora con cualquier lectura que la
  proponga, y el mensaje dice por qué. Ver
  [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md#intención-y-lenguaje).
- **Modo sombra más firme y llamadas a IA a la vista:** la sombra reserva su presupuesto antes de llamar y lo devuelve
  si no llega a hacerlo, compara de a una, cede el paso a los pedidos que estás esperando, se corta al borrar o apagar,
  no suma al día siguiente y separa en el informe los pares con el mismo modelo de los que cambian modelo y
  arquitectura a la vez. El Centro de salud muestra las llamadas a IA de los últimos pedidos por función, proveedor y
  modelo: útiles, fallidas, canceladas y desperdiciadas, sin textos. Ver
  [`docs/RENDIMIENTO-DECISIONS.md`](../RENDIMIENTO-DECISIONS.md#llamadas-por-pedido).
- **ChatGPT: clic aceptado no es enviado:** después de enviar, Insto solo mira (sin volver a tocar nada) si la
  consulta apareció en la conversación, y lo anota en el diagnóstico. «Compartir diagnóstico» incluye ahora los
  últimos 30 intentos con sus etapas, sin textos. La consulta sigue «Derivada»: sin estados ni avisos nuevos. Ver
  [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md#envío-automático-en-chatgpt).
- **ChatGPT envía solo:** con «Enviar consultas en ChatGPT automáticamente» activo y la Accesibilidad de Insto, una
  consulta derivada aparece enviada en ChatGPT sin tocar Enviar. Insto reconoce mejor la caja y el botón (inglés y
  español, teclado abierto o cerrado, varios campos), compara consultas largas completas (sin el límite de 512
  caracteres), no se confunde con una pregunta igual del historial, y si el clic de Accesibilidad falla prueba un único
  toque sobre el mismo botón. Una ráfaga de eventos ya no demora el envío. Las capturas esperan a que la imagen esté en
  el compositor. Sin estados ni avisos nuevos. Ver
  [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md#envío-automático-en-chatgpt).
- **Laboratorio, modo sombra y calibración (PR 4):** el Laboratorio de enrutamiento ofrece una prueba rápida (30
  frases) y una completa (300) que comparan las arquitecturas de Decisions, con la opción de sumar Decision 1. Se
  pueden cancelar y reanudar. El modo sombra está apagado por defecto. Activo, compara una muestra de tus pedidos con
  la arquitectura multidimensional sin demorar ni cambiar lo que hace Insto, dentro de límites diarios y por unos días.
  Las diferencias se revisan en el teléfono, y el informe se copia, se comparte o se exporta en JSON o CSV sin textos
  por defecto. Los umbrales solo se recomiendan, con datos suficientes. Ver
  `docs/DECISIONS-MULTIDIMENSIONAL.md` (retirado en 1.91.0).
- **Decisions más liviano (PR 3):** cuando Decisions ya eligió la categoría, la extracción de Gemini pide solo el
  esquema de ese comando con un presupuesto de salida menor y rechaza una propuesta de otro tipo. Si el parser local
  puede leer los datos de una oración del pedido, no se hace la llamada generativa. La verificación de Groq aparece
  como etapa propia en el Centro de salud y ya no se cuenta como «Parser local». Ver
  [`docs/RENDIMIENTO-DECISIONS.md`](../RENDIMIENTO-DECISIONS.md).
- **Decisions multidimensional (experimental, PR 2):** en Modelos de IA, «Arquitectura de Decisions» elige entre
  Clásica (predeterminada, sin cambios) y Multidimensional experimental: un solo pedido con siete preguntas
  independientes (destino, intención, pedido, prohibición, condición, compuesto, contexto) y una política determinista
  que solo puede volver la decisión más cuidadosa. Se cambia sin reiniciar. El Laboratorio compara Decision 1 clásica,
  Decision 2 clásica y Decision 2 multidimensional sin ejecutar nada. Ver
  `docs/DECISIONS-MULTIDIMENSIONAL.md` (retirado en 1.91.0).
- **Gemini Decision 2, robustez (PR 1):** cada pedido conserva sus modelos aunque cambies Ajustes mientras se
  interpreta; Solo local sigue cortando en el acto. Un rechazo de seguridad del proveedor (Decisions, Gemini o Groq)
  ya no se reintenta con otro proveedor: se muestra como tal. «Probar conexión», «Probar IA» y «Probar» en Modelos de
  IA muestran lo mismo: modelo configurado, solicitados, el que respondió, por qué cambió y la clase de error. Decisions
  ya no recibe categorías duplicadas (`open_app`/`app_open`, `end_mode`/`temporary_mode_end`); los nombres viejos se
  siguen leyendo. Las pruebas del Laboratorio usan circuitos propios y no suspenden nada del panel. Ver
  [`docs/MODELOS-IA.md`](../MODELOS-IA.md#rechazos-de-seguridad).
- **Modelos de IA:** Ajustes → Voz e IA → Modelos de IA reúne qué modelo usa Insto en cada función: clasificación,
  enrutamiento, extracción, verificación, pedidos complejos, interpretación alternativa, reescritura de dictados,
  contexto e imágenes, y los tres reconocedores. Hay cuatro perfiles. Automático (recomendado) usa los mismos modelos
  que antes, así que no cambia nada si no lo tocás. Rápido usa el menor razonamiento y no pide segundas opiniones,
  pero la verificación sigue activa. Solo local garantiza que nada salga hacia Gemini o Groq: lo corta en el envío
  mismo. Personalizado deja elegir modelo, respaldo y razonamiento por función. Solo se ofrecen modelos compatibles,
  y las combinaciones inválidas se corrigen solas. Las opciones técnicas, «Probar» y el diagnóstico están en
  «Opciones avanzadas»: modelo configurado, último que respondió, disponibilidad, latencia media, tasa de éxito y
  motivo del último cambio. El diagnóstico usa los números que Insto ya medía, sin llamadas extra. La configuración
  viaja en el respaldo y se conserva al actualizar: si habías elegido un motor de transcripción a mano, empezás en
  Personalizado. El selector «Modelo de Decisions» de Interpretación pasó a este centro. Ver
  [`docs/MODELOS-IA.md`](../MODELOS-IA.md).
- **Gemini Helium reemplaza a Gemini 4 Hydrogen en Modelos de IA:** `gemini-helium` (estable, plan gratuito) se puede
  elegir en Personalizado para extracción, pedidos complejos, reescritura de dictados y contexto e imágenes, como
  principal o como respaldo. Tiene cinco niveles de razonamiento (mínimo, bajo, medio, alto y muy alto) y empieza en
  «Mínimo». El nivel se manda siempre, porque el de Google es «alto». Si tenías Hydrogen como principal o respaldo, pasa
  solo a Helium con el mismo nivel, el mismo respaldo y el mismo perfil, también desde respaldos viejos. El historial
  lo sigue nombrando como Hydrogen. Con más razonamiento, los pedidos a Gemini reservan más presupuesto de salida
  para que la respuesta no se corte. Nuevo en Centro de salud: «Comparación de extracción», Helium contra 3.5 Flash-Lite
  con las mismas 24 frases (latencia total, P50 y P95, precisión, respuestas válidas, errores y tokens). No cambia
  ningún predeterminado. Ver [`docs/MODELOS-IA.md`](../MODELOS-IA.md#gemini-helium).
- **Gemini Decision 2:** Decisions usa `gemini-decision-2` por defecto y guarda `gemini-decision-1` como respaldo de
  compatibilidad. El respaldo se usa solo cuando Google rechaza el modelo mismo, dentro de los mismos 4 s, y un modelo
  rechazado no se vuelve a pedir durante 10 minutos. Una respuesta válida sigue siendo un solo pedido. Los errores de
  clave, cuota, red o formato no reintentan otro modelo. `noul` acepta todo el intervalo [0; 1], y los umbrales (0,85,
  0,92 y 0,95, y 0,95 en accesos directos) no cambian. En Ajustes → Voz e IA → Modelos de IA (Personalizado →
  Clasificación) se puede volver a «Gemini Decision 1». Las instalaciones existentes pasan solas a Automático, sin volver a cargar
  la clave. Ajustes y «Probar IA» muestran el modelo configurado y el que respondió, y un respaldo de Decision 1 no
  cuenta como prueba correcta de Decision 2. El Laboratorio de enrutamiento compara los dos modelos con un corpus
  rioplatense, solo si lo autorizás y sin ejecutar nada. La calibración con la API real queda pendiente. Ver
  [`migracion-gemini-decision-2.md`](migracion-gemini-decision-2.md).
- **Dictado (lápiz):** en la pill y en Insto Main, el lápiz junto a la captura transcribe todo lo que decís, frase
  por frase, hasta que lo tocás de nuevo; entonces aparece el texto completo, seleccionable y con «Copiar» al
  portapapeles. Usa el mismo micrófono y el motor de transcripción elegido en Ajustes; no interpreta, no ejecuta ni
  envía nada. Ver [`docs/DICTADO-Y-CUENTAS.md`](../DICTADO-Y-CUENTAS.md).
- **Dictado sin texto inventado:** una frase en la que Gemini Live no escuchó ninguna palabra (ruido, una tos) ya no
  se «recupera» con otro motor, que inventaba frases como «Gracias por ver el video». Ver
  [`docs/TRANSCRIPCION-GEMINI-LIVE.md`](../TRANSCRIPCION-GEMINI-LIVE.md).
- **Cuentas en el teléfono:** «¿cuánto es 25 por 4?», «raíz cuadrada de 144», «el 15 % de 2300», «2^10» se
  resuelven al instante, sin IA ni red, y se muestran como respuesta («Cuenta»).
- **«Ahora» sin pedidos de Slack:** la pill y la sección AHORA de Insto Main ya no muestran los pedidos al agente que
  están en seguimiento por Slack (ni sus filas, ni el conteo «N pedidos en seguimiento», ni sus botones). Si eso era
  lo único, la sección no aparece. El seguimiento, las respuestas, las notificaciones y lo que dice «¿qué tengo
  puesto?» no cambian; los envíos en cola (`OUTBOX`) se siguen mostrando.
- **ChatGPT:** Insto marca la consulta como «Derivada» al abrir ChatGPT y termina sin esperar confirmación. Actividad
  reciente muestra destino, hora, consulta y estado. Las entradas antes marcadas como inciertas se actualizan a
  «Derivada», con su historial y la opción de corregir la interpretación.
- **Actividad dice «En curso» mientras comprueba:** una acción que Insto todavía estaba ejecutando o comprobando
  (una alarma que se está poniendo, la música que tarda en arrancar) aparecía en la Bitácora como «SIN VERIFICAR» y en
  Inicio como acción sin confirmar, mientras la pill decía «Comprobando…». Ahora figura «EN CURSO» y su botón solo
  revisa el estado (nunca la repite). Si Insto se cierra en ese momento, al volver queda «sin verificar», como antes.
- **Segundo plano sin hilos de más:** cuando se juntaban más de 64 tareas urgentes (alarmas, envíos pendientes), cada
  una de más arrancaba un hilo propio, sin límite: una ráfaga de 300 llegó a 236 hilos a la vez en la prueba. Ahora
  esperan en la cola, en orden y sin perderse, y mientras la cola está desbordada se suman a lo sumo dos hilos de
  emergencia, solo para lo urgente (seis en total como máximo).
- **La Mac desde Insto (Omniremote):** «Pausá Spotify en la Mac», «Traé YouTube al frente en la iMac», «Pasá de
  canción en la Mac», «Abrí este video en la iMac», «Bajá diez puntos el volumen de la computadora», «¿A qué volumen
  está la iMac?», «¿Está reproduciendo Spotify en la Mac?», «Apagá la pantalla de la Mac». Solo Spotify (app o web) y
  YouTube o YouTube Music en Chrome; Apple Music queda fuera. Si hay dos reproductores posibles, Insto pregunta en vez
  de adivinar. «Subí el volumen de la tele» sin cantidad también funciona en televisores que lo admiten. Ajustes →
  Omniremote muestra qué admite cada dispositivo. Ver [`docs/OMNIREMOTE-MAC.md`](../OMNIREMOTE-MAC.md).
- **Omniremote al primer intento:** cuando Omniremote estaba cerrado, el primer comando podía fallar como
  «inaccesible» y el segundo funcionar. Ahora conectarse tiene su propio tiempo y la orden conserva el suyo.
- **Un solo micrófono:** el orbe de Inicio no graba mientras el desgrabador escucha, y el desgrabador no arranca
  mientras el orbe graba.
- **Silencio con Groq:** un audio sin habla ya no cuenta como falla de Groq ni se manda al reconocimiento local: se
  dice «No te entendí bien», como con Gemini.
- **Nada guardado se pierde por una lectura fallida:** si un archivo de Insto no se puede leer en un momento (un error
  del almacenamiento, no un archivo dañado), agregar algo ya no lo reemplaza por solo lo nuevo. Vale para la Actividad,
  los envíos al agente y sus adjuntos, los pedidos en espera y sus audios, las órdenes programadas, las listas, los
  contactos, los nombres de música, el seguimiento de pedidos y las reglas activadas: el alta se rechaza y
  lo anterior queda. Ver [`docs/AUDITORIA-2026-12.md`](../AUDITORIA-2026-12.md).

- **Aprendizaje bidireccional:** «Lo que no entendí» pasa a llamarse **«Aprendizaje»** y guarda también los pedidos
  que Insto entendió mal (destino o acción equivocados), con lo que entendió. «Enseñar» abre un editor único: resolverlo
  en Insto (con una acción y sus datos), mandarlo a ChatGPT o al agente, solo esa frase o pedidos parecidos, con vista
  previa. Guardar no ejecuta ni envía nada. Lo corregido se aplica la próxima vez antes de la lectura que se equivocó,
  sin IA; nunca le gana a la seguridad ni a un destino dicho. «Lo aprendido» lista y permite editar o borrar cada
  corrección y destino. «Corregir interpretación» desde la etiqueta de destino de la pill, Actividad reciente y la
  Bitácora; por voz, «Corregí la interpretación anterior» o «Eso era para Insto». Ver
  [`docs/APRENDIZAJE.md`](../APRENDIZAJE.md).

- **Desgrabador en Insto Main:** el lápiz de la pill abre Insto Main directo en el desgrabador, ya escuchando (pide
  el micrófono una sola vez si hace falta). Todo el trabajo con el texto (leer, editar, pedirle algo a la IA, mandarlo)
  pasa ahí, con la pantalla entera; al editar o escribir la instrucción, el compositor se hace a un lado para que el
  teclado no tape nada. Un dictado en curso o un texto por leer nunca se pisan ni se duplican. La pill ya no dibuja el
  dictado. Ver [`docs/DICTADO-Y-CUENTAS.md`](../DICTADO-Y-CUENTAS.md#desde-la-pill-186).
- **Correcciones antes que las capacidades del panel:** una corrección guardada para unas palabras ahora también le
  gana a cuentas, catálogo, notas, recordatorios, resúmenes, feriados, clima y búsquedas, que antes respondían primero.

- **Pedidos completos:** reenviar, corregir, repetir o enseñar un pedido usa siempre el texto completo; si ya no
  está, Insto lo dice y lo abre para editarlo, nunca manda una versión cortada. El registro vence también al leerlo
  y ante cambios de hora.
- **Entregas más seguras:** los estados no retroceden, un reintento es un intento nuevo, una tarjeta de destino
  cerrada o editada queda registrada como tal, y cerrar el panel no pierde una entrega que ya estaba en cola. ChatGPT
  solo cuenta como enviado lo que aparece de nuevo después de tocar Enviar.
- **Selector de destino:** junto al lápiz, en la pill y en Insto Main: Auto (como siempre), Insto (solo el teléfono),
  ChatGPT o el agente. Vale para ese pedido y vuelve a Auto en la sesión siguiente. Ver
  [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md).
- **Laboratorio de enrutamiento:** Ajustes → Agente → Enrutamiento automático. Analiza cómo se enrutaría un pedido
  con el mismo sistema, sin ejecutar ni enviar nada; análisis local sin llamadas externas o completo con
  autorización.

# Insto 1.84.0

Versión Android 116. Enrutamiento consolidado. Detalle en [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md), sección «Consolidación».

- **Negaciones de destino:** «No al Dot», «No se lo mandes al Dot», «No, mejor al Dot», «No a ChatGPT, al Dot»,
  «Mejor no» se entienden como corresponde, también sin puntuación o con errores de transcripción. Una mención
  negada nunca cuenta como destino explícito.
- **Condiciones y contenido:** «cuando» dentro de una pregunta indirecta, de un texto que se pide escribir o de un
  mensaje para otra persona ya no bloquea el pedido.
- **Fronteras más claras** entre ChatGPT, el agente y el teléfono (ejemplos contrastivos en Decisions y reglas
  locales para «mandá este correo» o «¿cuándo vence mi próxima factura?»).
- **ChatGPT:** una sola fachada de entrega, ajuste propio para enviar consultas automáticamente y verificación del
  envío con evidencia (un compositor vacío ya no basta).
- **Continuidad y correcciones:** «Decile también que…», «¿Ya respondió?», «Eso era para ChatGPT», «Repetí el último
  pedido en ChatGPT», «Siempre mandá este tipo de pedidos al Dot». Nada se reenvía en silencio.
- **Actividad reciente** en Insto Main y etiqueta de destino en la pill («LOCAL», «CHATGPT», el agente), con «Por qué
  fue ahí».
- Sin extracción especulativa en pedidos claramente externos.

# Insto 1.83.0

Versión Android 115. Enrutamiento semántico universal: todo pedido que no es una orden del teléfono va a **ChatGPT**
(consulta), al **Dot** (tarea) o queda **por decidir**, con la misma llamada a Gemini Decisions que ya elegía la acción
local. Detalle en [`docs/ENRUTAMIENTO-SEMANTICO.md`](../ENRUTAMIENTO-SEMANTICO.md) y cifras en
[`docs/metrics/external-routing.md`](../metrics/external-routing.md).

- **Categorías nuevas en Decisions:** `general_query`, `delegated_task`, `ambiguous` y `unsupported` reemplazan a la
  categoría genérica del agente. Un aviso sobre un evento futuro («avisame cuando anuncien una muestra nueva») ya no
  se rechaza como condición; una condición sobre una acción del teléfono, sí.
- **El teléfono primero:** seguridad, confirmaciones, destino explícito («Preguntale a ChatGPT…», «Mandáselo al
  Dot…»), acciones locales, frases aprendidas, destinos aprendidos y consultas o tareas inequívocas se resuelven sin
  Gemini. Un pedido mixto («bajá el volumen y revisá mis correos») no se ejecuta a medias ni se delega entero.
- **Resultado tipado** (`InterpretationResult.External`) con destino, modo, base, confianza y motivo, en lugar de la
  consulta genérica. Un timeout o un error nunca se entregan solos.
- **Confianza:** entrega directa desde 0,95 con margen, confirmación entre 0,85 y 0,95, elección por debajo.
- **ChatGPT con texto:** la consulta completa se abre en la app oficial y, con el envío automático activado, se envía
  solo si Accesibilidad verifica el compositor. Sin portapapeles ni API. «Abierta», «preparada», «enviada» e
  «incierta» son estados distintos.
- **Tarjeta de destino:** ChatGPT, el Dot, mandar el audio, editar o cancelar, también por voz («Mandáselo al Dot»,
  «Preguntale a ChatGPT», «No, dejalo», «Mejor te explico», «Es una orden del teléfono»). Ya no aparece una oferta
  de mandar al agente mientras Gemini interpreta.
- **Ajustes → Agente → Enrutamiento automático:** interruptores general, de ChatGPT y del Dot, y los destinos
  aprendidos («Siempre a …», solo con autorización), con «Olvidar» y copia de seguridad.
- **Centro de salud:** contadores por destino, base, entregas automáticas, confirmadas y corregidas, fallos y estados
  de ChatGPT, sin texto.

Pruebas: `SemanticRoutingTest`, `DestinationCuesTest`, `ExternalRoutingPolicyTest`, `DestinationPreferencesTest`,
`ExternalDeliveryTest` (JVM) y `DestinationRoutingFlowTest` (Robolectric). Pendiente en el teléfono: la entrega de
texto a la app real de ChatGPT y la verificación de su compositor sin imagen.

# Insto 1.82.0

Versión Android 114. Insto Carbon 3.1: Insto Main y el transcriptor rediseñados con los fundamentos de Carbon 3.0, sin
tokens ni componentes nuevos. Sin cambios de comportamiento: mismas acciones, destinos, permisos y `testTag`; los
motores de transcripción, el enrutamiento, Slack y el Dot no cambian. Detalle en [`docs/CARBON.md`](../CARBON.md)
(«Carbon Main» y «Carbon Dictation») y capturas antes/después en
[`docs/screenshots/carbon-3.1`](../screenshots/carbon-3.1/README.md).

- **Cabecera de instrumento.** La hora en mono grande, la fecha corta y lo pendiente («2 EN CURSO · 1 POR DECIDIR»)
  en una sola fila; búsqueda y Ajustes juntos en un pozo. TalkBack la lee como una frase.
- **Navegación en el compositor.** Las cinco pestañas bajan al compositor, sobre un pozo con una placa que sigue a la
  página; la palabra se achica antes de cortarse con letra grande. Se ocultan con el teclado y al dictar.
- **Ritmo de profundidades.** Leyendas de sección con filete e índice; AHORA en pozos, decisiones y última respuesta
  en placas, estados vacíos en un pozo con guion. El estado del compositor pasa a la fila de herramientas y el
  compositor queda más bajo.
- **Carbon Dictation.** En Main el dictado toma la página: el texto manda (22 sp, interlínea 1,5), se captura en un
  pozo con la traza de la voz real y una cabeza de escritura, lo provisional va aparte en cursiva, y al terminar el
  pozo se disuelve y el texto queda en la placa para revisar. «Terminar» es la acción principal; el primer destino
  también. Conteo de palabras, edición en pozo, «IA» con el texto atenuado y una línea de luz, falla con barra roja y
  la frase de recuperación.
- **Movimiento.** Transiciones según el perfil Carbon; con movimiento reducido, instantáneas y la traza quieta.

# Insto 1.81.0

Versión Android 113. Insto Carbon 3.0: un solo sistema de diseño para toda la app. Sin cambios de comportamiento: las
pantallas conservan sus acciones, sus `testTag` y su lógica; cambia cómo se ven y cómo cuentan el estado real.

- **Una sola fuente de verdad.** Radios por rol (`InstoCarbon.Radius`: superficie 28, placa 20, campo 16, elección
  12, compacto 8, control 2) y `AppShapes` construido con ellos; tinta (`InstoCarbon.Content`), espaciado y roles
  tipográficos (`datum`, `figure`) en `Carbon.kt`. La pill e Inicio dejan de tener copias propias y delegan.
- **Componentes.** Jerarquía de acciones: primaria Paper/Ink, secundaria en placa de grafito con filete, terciaria
  solo texto; Signal solo para errores y acciones destructivas. `CarbonTextField` (el campo trazado con todas las
  capacidades de `OutlinedTextField`, error accesible), `CarbonDialog`, `CarbonSheet`, menú, divisor y barra de
  progreso Carbon, `CarbonStatus` y `CarbonEmptyState`. Unos 40 archivos migrados de Material directo a estos.
- **Carbon Alive con integridad.** Estados nuevos «Entregado» y «Respuesta detectada»: enviado no es ejecutado ni
  verificado, y una respuesta de Dot no es una tarea hecha. Adaptadores únicos para Dot, Centro de salud y dictado; un
  dictado parcial nunca se muestra como final y lo incierto no es ni éxito ni error.
- **Pantallas.** Centro de salud como panel de instrumentos (resumen, lecturas, estado por área, historial plegable);
  seguimiento de Dot con glifo, hora y acciones jerarquizadas; dictado con glifo de estado y «Terminar» como acción
  principal; placas en lugar de tarjetas Material en Inicio, notas, rutinas y acciones recientes.
- **Movimiento y hápticos.** Entradas de diálogos y pliegues según el perfil (Pure, Fluid, Kinetic), instantáneas
  con movimiento reducido; ninguna operación espera una animación. El orbe usa `PhaseHaptic`.
- **Reglas.** [`docs/CARBON.md`](../CARBON.md) reescrito como referencia canónica. `CarbonSourceRulesTest` (informativa)
  detecta componentes Material directos, colores fijos y radios sueltos fuera de sus excepciones documentadas.

Pruebas: `CarbonFoundationTest` y `CarbonSourceRulesTest` (nuevas, JVM) y casos nuevos en `CarbonActivityTest`.
Pendiente en el teléfono: contraste en OLED, etiquetas de campo con teclado abierto, entrada de diálogos en Kinetic,
glifos nuevos a 14 dp y el resumen del Centro de salud con TalkBack.

# Insto 1.80.0

Versión Android 112. Cuatro mejoras independientes: identidad inequívoca al responder WhatsApp, recuperación de las
conversaciones disponibles, dictado continuo con Gemini Live y seguimiento verificable de los pedidos al agente.

- **«Respondele a X»: destinatario inequívoco.** Cada conversación se identifica por app (WhatsApp o WhatsApp
  Business), perfil de Android, conversación, notificación y si es grupo. La confirmación queda atada a ese mensaje,
  a ese destinatario y a esa sesión, una sola vez y por 5 minutos; al confirmar se valida la referencia sin volver a
  elegir por nombre. Si la conversación cambió, desapareció o la confirmación venció, no se envía nada, no se elige
  otro chat y se ofrece «Mandar por WhatsApp» con una confirmación nueva. Un envío que pudo haber salido se informa
  como incierto, nunca como no enviado. Ver [`docs/RESPONDER-Y-DICTADO.md`](../RESPONDER-Y-DICTADO.md).
- **Recuperación de WhatsApp.** Al conectarse el acceso a notificaciones, al reconectarse y al activar la función,
  Insto reconstruye las conversaciones disponibles desde las notificaciones activas (solo título, sin leer mensajes)
  sin renovar su antigüedad. Una notificación quitada fuera de orden no borra una referencia más nueva. El Centro de
  salud muestra el estado de «Responder WhatsApp» sin nombres. Los signos de pregunta dentro del mensaje se conservan
  («Respondele a Juan que ¿a qué hora llegás?»).
- **Dictado continuo con Gemini Live.** Con Gemini Transcribe Live elegido, el dictado usa una sola sesión en vivo y
  muestra el texto provisional en cursiva; si una frase no se confirma, se transcribe solo esa frase con el motor
  siguiente (Gemini Transcribe 1 → Groq → Vosk) y se inserta en su lugar. Estados: Escuchando, Transcribiendo en vivo,
  Recuperando fragmento, Cambiando de motor, Finalizando, Dictado listo, Dictado incompleto. Métricas en el Centro de
  salud (p50/p90 por motor). Ver [`docs/TRANSCRIPCION-GEMINI-LIVE.md`](../TRANSCRIPCION-GEMINI-LIVE.md).
- **Seguimiento de pedidos al agente.** Cada pedido guardado en la cola de Slack se sigue por su id de operación:
  Guardado en cola, Enviando, Entregado a Slack, Pendiente de respuesta, Respuesta detectada, Error de entrega,
  Entrega incierta. «Respuesta detectada» exige un mensaje del agente (por su id) en el hilo de ese pedido. Tarjeta
  en la pestaña del agente, aviso discreto en «Ahora» tras 5, 10 o 30 minutos sin respuesta verificada, nunca un
  reenvío automático. Ver [`docs/DOT-SLACK.md`](../DOT-SLACK.md#seguimiento-de-pedidos-1800).

Pruebas: `WhatsAppReplyIdentityTest`, `WhatsAppReplyReconcileTest`, `LiveDictationStreamTest` y
`DotRequestTrackingTest` (nuevas, JVM), más `WhatsAppRepliesTest` y `DictationControllerTest`. Pendiente en el
teléfono: ver cada documento.

# Insto 1.78.0

Versión Android 110. «Insto Carbon 2.0»: materiales con jerarquía, estados reales visibles en toda la app, un Inicio
más editorial y una interacción más táctil, con tres perfiles de movimiento. Nada cambia en el ViewModel, el
enrutamiento, los motores de transcripción, la integración con el Dot ni la captura hacia ChatGPT; las claves de
Ajustes existentes son las mismas (se suma `appearance`). Referencia: [`docs/CARBON.md`](../CARBON.md).

- **Materiales Carbon:** cinco profundidades (negro mate, carbono, grafito, elevada, hundida) con luz siempre desde
  arriba. Lo interactivo (filas de AHORA, categorías de Ajustes) se apoya con un borde de contacto; lo informativo
  (respuestas, resultados, secciones) no. Los divisores pasan a filetes que se desvanecen (`carbonRule`), los campos
  y pistas a pozos hundidos (`carbonWell`). Espaciados y radios en `InstoCarbon.Space` y `InstoCarbon.choice`. Sin
  sombreadores nuevos.
- **Carbon Alive:** `CarbonActivity` lee los estados que ya existen y distingue Disponible, Escuchando,
  Transcribiendo, Interpretando, Ejecutando en el teléfono, Enviando a <agente>, Esperando tu respuesta, Comprobando,
  Confirmado, Sin confirmar y Error. El micrófono tiene un borde propio para cada uno y el mismo lenguaje aparece como
  glifo en resultados, AHORA, decisiones de Inicio y la línea de estado. Un envío al agente nunca se muestra como
  ejecución ni como verificación; «Confirmado» exige veredicto verificado. Las vibraciones siguen al estado, no a la
  fase.
- **Inicio editorial:** el reloj del encabezado crece y se aclara con el desplazamiento; el espacio entre secciones se
  ajusta a la cantidad de filas; las filas se reordenan animadas conservando la posición de lectura; descartar con
  gesto resiste, vibra al cruzar el umbral e invierte el fondo; la línea del compositor se ilumina con el teclado o
  una confirmación pendiente.
- **Interacción:** todo lo tocable se hunde según el perfil; selectores con indicador que se desliza (`CarbonSegmented`
  y `SettingsChoices`); la hoja del reloj resiste hacia arriba, vibra al cruzar el umbral de cierre y vuelve con un
  resorte si se suelta antes; las insignias de la navegación cambian con dígitos que ruedan; vibraciones de selección
  y de arrastre.
- **Apariencia (Ajustes › Puesta en marcha):** Carbon Pure (mínimo e inmediato), Carbon Fluid (predeterminado) y
  Carbon Kinetic (más expresivo). Misma estética; cambian duraciones, hundimiento, resortes, bucles y vibraciones. La
  opción de Android de quitar animaciones gana siempre.

Pruebas: `CarbonActivityTest`, `MotionProfileTest` e `InicioEditorialTest` (nuevas, JVM), más `PillStatesTest`,
`ScrollMotionTest`, `AssistPhaseTest`, `SettingsIndexTest` y `PanelMotionPlansTest`, con la compilación del módulo. No
se corrieron `lintDebug` ni las pruebas con Robolectric en local (quedan para CI) ni se probó en un teléfono.
# Insto 1.77.0

Versión Android 109. «Insto Carbon» sale de la pill: Inicio, Ajustes, diálogos y hojas toman sus materiales, su
tipografía y su reloj, y Ajustes se reordena en siete categorías. La pill no cambia. Nada cambia en el ViewModel, la
voz, el enrutamiento ni el envío al agente; las claves de Ajustes (las que abren Inicio, la voz y el Centro de salud)
son las mismas.

- **Ajustes, de una lista a un índice:** las 31 secciones ya no van en un acordeón de cinco grupos con un orden
  heredado («Voz e IA» tenía catorce filas, entre ellas Spotify y Notas). Ahora hay un índice con siete categorías,
  cada una una página propia: Puesta en marcha (asistente, WhatsApp, accesibilidad, panel, captura, notificaciones en
  curso), Voz e IA (reconocimiento, respuestas, frases, sonido, horario nocturno, alarmas por voz), Agente (Slack y el
  Dot, envío directo, propuestas), Personal (contactos, lugares, notas, recordatorios), Automatización (escenas,
  rutinas, sugerencias proactivas, accesos directos), Servicios (clima, cómo llegar, Spotify, Omniremote, volver a la
  navegación) y Mantenimiento (Centro de salud, copia, actividad). Dentro de cada una, lo más usado primero. La
  categoría que tiene un aviso del Centro de salud dice «Revisar» en el índice.
- **Búsqueda igual que antes, desde el índice:** el campo (hundido, como el de la pill) muestra los resultados y las
  secciones que coinciden en el lugar; tocar un resultado abre su categoría con la sección desplegada y resaltada. Una
  sección abierta desde afuera (Inicio, la voz, un arreglo del Centro de salud) abre su categoría. El gesto de volver,
  desde una categoría, vuelve al índice.
- **Páginas Carbon:** cada página abre con una etiqueta mono («AJUSTES · 03») sobre su título en el corte editorial de
  la pill; el título pasa a la barra cuando se desplaza. Las filas son placas de grafito con esquinas de 20 dp, sin
  borde ni divisor, y su contenido se despliega dentro de la misma placa; lo de adentro se va antes de que cierre. Las
  páginas entran desde la derecha en 280 ms y la que sale se va primero. Con movimiento reducido, sin animaciones.
- **Componentes compartidos:** `SettingsCategory`, `SettingsSection`, `SettingsGroupHeader` (mono en mayúsculas),
  `SettingsChoices` (la opción elegida sube un gris, sin contorno) y `SettingsTopBar` toman la estética, así que la
  pantalla de Voz e IA, Frases aprendidas y el Centro de salud cambian con ellos.
- **Inicio:** el compositor es la pill acoplada al borde inferior: una placa de grafito con las esquinas superiores de
  la pill, el campo hundido y el micrófono cinético (64 dp como mucho, 56 escribiendo o con un resultado) en lugar del
  botón blanco plano. La línea de estado en mono queda como estaba. La hoja de opciones toma la manija y las esquinas
  de la pill y su título en mono.
- **Diálogos y hojas:** la forma `extraLarge` del tema pasa de 4 a 28 dp, la de la pill.
- Tokens nuevos en `theme/Carbon.kt` (`InstoCarbon`, `carbonPlate`): una placa sin sombreador ni grano, para que una
  lista de veinte filas no dibuje un shader cada una.

Pruebas: `SettingsIndexTest` y `PillStatesTest` (JVM), con la compilación del módulo. No se corrieron las pruebas con
Robolectric ni se probó en un teléfono.
# Insto 1.76.0

Versión Android 108. La integración con el Dot por Slack, más robusta: verificación real de ida y vuelta, pedidos
que no se pierden, un envío por pedido, lectura de hilos planificada y un id de operación compartido entre Slack y el
buzón (Protocolo Insto v12). Detalle en [DOT-SLACK.md](../DOT-SLACK.md).

- **Verificar a tu Dot de punta a punta:** «Verificar a <nombre> (ida y vuelta)» publica un código aleatorio y espera
  que el Dot lo conteste en el hilo; «Verificar que <nombre> lee adjuntos» pone el código solo dentro de un archivo.
  Cuenta como verificado si la respuesta es del Dot configurado, en ese canal y ese hilo, con ese código y dentro de
  10 minutos. Se guardan solo fecha, resultado y latencia. Ajustes muestra por separado autenticación, publicación,
  disponibilidad del Dot y canal de vuelta, y distingue verificado, sin verificar y fallo confirmado. Centro de salud:
  `agent.slack.echo`. Sin pruebas periódicas: solo al tocar el botón. Reemplaza al «mensaje de prueba», que solo
  confirmaba que Slack aceptó el mensaje.
- **Pedidos que no salieron, recuperables:** al vencer, el envío completo (archivo de cualquier tipo, MIME, nombre,
  instrucciones, id y destino) se guarda en «Pedidos en espera» y se relee **antes** de borrar la copia de la cola. Antes
  solo quedaba el texto. Estados: llegó, llegó en parte, no se sabe si llegó, no llegó. «Reintentar» lo devuelve a la
  cola con el mismo id y, si era incierto, busca primero en Slack desde su creación original: no se duplica. «Abrir en
  Slack» solo con un `ts` válido. La bitácora anota «pedido no entregado» sin contenido.
- **Un envío, un pedido:** ya no se parte un texto largo en varios mensajes (el Dot podía tomar cada parte como un
  pedido). Hasta 3900 caracteres, directo; más largo, un solo mensaje (hasta 35 000) o, si el Dot verificó que lee
  adjuntos, un solo archivo `pedido-<id>.txt` con una instrucción corta. Lo que estaba en cola en partes termina en
  partes. La voz sigue saliendo como transcripción definitiva.
- **Lectura de hilos planificada:** un planificador equitativo (páginas pendientes, después nunca leídos, después el
  más atrasado) con intervalos adaptativos (30 s a 30 min) reemplaza a «los 20 hilos más recientes». Hasta 30 hilos
  seguidos, 10 lecturas de hilo por ronda (antes 20), 24 horas sin actividad o 72 de antigüedad. Hilos, cursores y
  `Retry-After` sobreviven a un reinicio; una revisión tardía a los 30 minutos va por JobScheduler, sin servicios
  permanentes. Métricas locales semanales en el diagnóstico.
- **Protocolo Insto v12, id de operación:** una línea opcional `#insto-op <id>` (en Slack o entre las líneas firmadas
  del buzón). El diario (migración 8 → 9) guarda id, resumen de las órdenes, identidad, vía y mensaje en la misma
  transacción que el reclamo: lo que llegó por una vía no se repite si llega por la otra; el mismo id con otras órdenes
  se rechaza; «estado de operación <id>» informa antes de reintentar y nunca se repite una acción incierta. El id no
  reemplaza autor, firma, autorización, confirmación ni freno. Catálogo regenerado.
- **Pruebas:** 15 pruebas informativas que seguían fallando desde #261 verifican lo que llega al Dot
  (`RecordingAgentTransport`) en lugar de intents de WhatsApp, con las mismas assertions de «exactamente una vez», y
  salen de `advisory-baseline.txt` junto con las cuatro de capturas, que ya pasan desde 1.75.0.
# Insto 1.75.0

Versión Android 107. La captura de pantalla vuelve a servir: va directo a la app de ChatGPT.

- **Captura → ChatGPT.** Doto no puede leer imágenes adjuntas en Slack. Un pedido con la captura seleccionada ahora
  abre la app oficial de ChatGPT (`com.openai.chatgpt`) con un `ACTION_SEND` nativo: la imagen original
  (`image/jpeg`, `EXTRA_STREAM` y `ClipData` del `FileProvider`, con permiso de lectura) y la consulta en
  `EXTRA_TEXT`. Sin Gemini Vision, OCR, APIs ni servidores. El botón dice «Enviar a ChatGPT»; la pill muestra
  «Preparando consulta…» y «Abriendo ChatGPT…» y nunca dice que se envió si solo abrió la app. Los pedidos sin
  captura (ejecución local, Decisiones, Doto por Slack) y los demás adjuntos no cambian. Componente nuevo:
  `ChatGptImageDispatcher` (fuera de `MainViewModel`).
- **Texto y envío automático por Accesibilidad.** Si ChatGPT no toma `EXTRA_TEXT`, Insto escribe la consulta una vez
  en su caja (acción del campo, no teclado ni coordenadas). Con «Enviar automáticamente en ChatGPT» (Ajustes →
  Activación → Captura de pantalla, activo de fábrica) toca Enviar una sola vez y solo si comprobó que ChatGPT está
  en primer plano, que hay una única caja con exactamente la consulta, que se ve la imagen adjunta y que hay un
  único Enviar habilitado. Sin todo eso, deja la consulta preparada. Otro texto en la caja no se pisa. Sin
  Accesibilidad, la consulta va al portapapeles (marcada sensible) y se avisa. Sin reintentos ante un envío dudoso.
  `ChatGptComposer` (lógica pura) y `ChatGptHandoffDriver` (Accesibilidad).
- **Errores:** sin ChatGPT instalado, o si no abre, la consulta y la captura quedan para reintentar; nunca se deriva
  a Slack. El Centro de salud muestra «Captura de pantalla para ChatGPT» (antes dependía de Slack).
- **Archivo temporal:** `captura-chatgpt-*.jpg` ya no se borra al cerrarse la pill; el permiso se da al paquete de
  ChatGPT y archivo y permiso se van a los 15 minutos (también tras un reinicio). Un fallo o una cancelación lo
  borran enseguida. Siguen las apps excluidas, los campos sensibles, la pantalla bloqueada, el aislamiento entre
  invocaciones y el bloqueo contra doble toque.
- **Gemini Transcribe Live con captura.** Ya no se apaga: el texto definitivo queda en la caja para editar antes de
  enviar y no se ejecuta como orden (una orden reconocida tampoco acorta la grabación). La transcripción
  anticipada por archivo sigue apagada con captura.
- **Verificado:** `ChatGptComposerTest` (JVM, bloqueante) y `FloatingScreenshotFlowTest` (Robolectric, informativa,
  adaptada a ChatGPT). **Pendiente en un teléfono:** si la versión actual de ChatGPT toma `EXTRA_TEXT` junto con la
  imagen, y si los selectores del envío automático (caja, «Send»/«Enviar», indicio de imagen) reconocen su pantalla.

# Insto 1.74.0

Versión Android 106. La pill nueva (#263) y su evolución, «Insto Carbon»: grafito mate, micrófono cinético, tipografía
de instrumento y movimiento de una sola pieza. Solo la pill (`PanelLayout.PILL`); Insto Main queda como estaba. Nada
cambia en el ViewModel, la voz, Gemini Live, el enrutamiento ni el envío al agente.

- **Pill (#263):** superficie negra con esquinas de 28 dp que se enderezan al estirarse hacia Inicio, cabecera
  discreta, «¿Qué necesitás?» con el panel vacío y el micrófono como círculo blanco de 80 dp.
- **Micrófono cinético:** el círculo dice lo que hace Insto, leído de la fase que ya existe (`AssistPhase`). En
  reposo, blanco y quieto. Escuchando, un anillo alrededor que se abre y se aclara con la voz (el mismo nivel suavizado
  de la luz de voz: sin otro observador). Grabando, una onda negra bajo el ícono. Transcribiendo, pensando o
  ejecutando, un arco que recorre el borde (sin spinner). Solo ante un éxito confirmado por Android, un destello breve
  y una contracción leve, una vez por resultado. Ante un error, se invierte desde el centro (negro, ícono blanco) y
  vuelve. El ícono sigue diciendo la acción disponible; si todavía no se puede («Listo» antes de que haya audio), se
  atenúa el ícono, no el círculo.
- **Grafito mate:** degradado negro casi imperceptible, el grano de siempre (el mismo hash de la luz de voz, más fino y
  más suave, ahora en la losa y no en la luz), un filo de luz en el borde superior y una sombra ambiental de hardware
  (sin desenfoque). El campo de texto se ve hundido: más oscuro que la losa, sombreado bajo su borde superior y con un
  labio de luz abajo. Todo se cachea por tamaño y forma; en reposo se dibuja una vez. Al estirarse hacia Inicio los
  materiales se funden en Carbon y la sombra se va, sin costura.
- **Tipografía de instrumento:** «¿Qué necesitás?» en SemiBold apretado, con escala de fuente. La fase («ESCUCHANDO»,
  «EJECUTANDO»…) en JetBrains Mono, mayúsculas y espaciado amplio; TalkBack sigue oyendo las palabras normales. Lo que
  Live ya fijó va en blanco y lo provisorio en gris, derecho (la itálica de Plus Jakarta Sans era sintetizada), más
  grande, en el lugar del título. Los resultados y respuestas pierden su borde y su fondo dentro de la pill: la
  jerarquía la llevan el veredicto, el dato y la línea.
- **Movimiento de una sola pieza:** apertura de 280 ms (sube 24 dp y crece desde 0,96, desacelerando). Los cambios de
  alto se anclan abajo, así el micrófono y la fila de entrada no se mueven mientras el borde superior sube o baja. El
  título y la transcripción se reemplazan en los mismos 240 ms. Resultados, respuestas y listas aparecen con un
  revelado vertical. Al cerrar, el contenido se va antes que la losa, que lo lleva. Duraciones entre 120 y 280 ms, sin
  rebotes; nada de esto demora el teclado, la escucha, la transcripción ni las acciones. Con movimiento reducido:
  sin animaciones decorativas (el anillo y el arco quedan quietos; la inversión de error se muestra sin iris).
- **Composición según el estado:** con la voz, el micrófono de 80 dp manda. Escribiendo (campo con foco, texto o
  captura), el campo manda y el círculo baja a 56 dp: es el único botón de enviar (se fue la flecha dentro del campo,
  que lo repetía). Con un resultado en pantalla, el círculo también baja y las herramientas se atenúan. El título no
  aparece con avisos, un error, un audio para reintentar o un pedido en espera. Mientras se graba, el círculo es el
  micrófono: ya no hay uno chico deshabilitado al lado.
- **Sugerencias editoriales:** sin chips ni bordes, cada una con una etiqueta mono (HÁBITO, ESCENA, APRENDIDA,
  HISTORIAL, EJEMPLO, CATÁLOGO) sobre su frase en dos líneas como mucho. Se ven dos (hábitos primero, después las
  frases aprendidas) y el borde de la tercera; el resto, a un deslizamiento. En una pantalla angosta o con fuente
  grande, una y el borde de la siguiente. Se conservan los toques, las pulsaciones largas y los menús de los hábitos.
- Componentes nuevos en `PillCarbon.kt` (losa, micrófono, sugerencia) y `PillStates.kt` (qué muestra el micrófono,
  quién manda, cuándo destella), fuera de `AssistOverlayScreen.kt`. Sin dependencias nuevas.

Pruebas: `PillStatesTest` (JVM) y `FloatingOverlayTest`. Dos casos de `FloatingOverlayTest` (avisos que se despliegan
en una pantalla de 320 × 470 dp) ya fallaban desde #263 y siguen fallando: no los arregla este cambio. Capturas con
Robolectric en varios estados, en pantalla chica y con fuente al 130 %; no se probó en un teléfono.

# Insto 1.73.0

Versión Android 105. Sin modo Bluetooth, trabajo en segundo plano ordenado, «Ahora» por fuente y preferencias que se
recuperan solas.

- **Integridad:** 1.71.0 (#259) y 1.72.0 (#260) se habían fusionado en ramas apiladas después de que #258 entrara a
  `main`, así que nunca llegaron. Se incorporaron: `ActionTrace` ya no tiene `hint()`/`claim()`; cada fila del
  historial recibe explícito el pedido (`req-…`) y la sesión.
- **Se fue el modo de conducción** (modo auto o audio Bluetooth): ya no cambia la activación, no hay «contacto de
  conducción» por WhatsApp, ni panel simple con micrófono grande, ni botón flotante «solo en el auto o con
  Bluetooth». El orbe, el widget y «Abrir el chat» van siempre al agente por Slack. Al actualizar, las tres claves del
  modo se borran una vez y el botón flotante en ese modo queda apagado (lo que hacía sin auto ni Bluetooth); el resto
  de la configuración no cambia. Un respaldo viejo se restaura igual, sin esas claves. Siguen el horario nocturno,
  «Volver a Maps o Waze», los auriculares, el micrófono y las órdenes de Bluetooth del teléfono.

- **Preferencias que se recuperan solas:** una falla al leerlas ya no termina la observación. Se conserva la última
  configuración válida, se vuelve a leer con espera creciente acotada (hasta 30 s) y el Centro de salud muestra
  «Preferencias del asistente» con el primer fallo y la recuperación. Antes de cargar nada, un archivo ilegible da las
  predeterminadas (dicho así) y un arranque espera como mucho 3 s.

- **«Ahora» por fuente** (temporizadores y cronómetro, modos, escenas, pendientes, recordatorios, envíos al agente):
  una que falla ya no oculta las demás. Sus últimas filas válidas siguen, marcadas «sin actualizar», e Inicio y la
  pill dicen en una línea discreta de qué no hay datos. «¿Qué tengo puesto?» dice qué no pudo leer en lugar de «No
  dejé nada corriendo». Un «hasta que…» cuya comprobación falla dice «No pude comprobar si veo…» en lugar de darse por
  vigilado. Sin datos del reloj, la notificación del cronómetro queda como estaba en vez de borrarse. Antes, un fallo
  al leer la hora del reloj de Insto hacía fallar la lectura entera (`clockNow!!`).
- Las actualizaciones simultáneas de «Ahora» se agrupan: mientras lee, los pedidos nuevos se vuelven una sola lectura
  más, y la lectura en curso ya no se cancela. Los ejemplos reutilizan lo que «Ahora» ya leyó.

- **Segundo plano con prioridades y cola acotada:** el ejecutor de fondo ya no tiene una cola sin límite. Cada tarea va
  como inmediata (lo que alguien espera), crítica (alarmas, temporizadores, pedidos y envíos pendientes),
  sincronización o mantenimiento; dentro de cada una, en orden de llegada. Las de sincronización y mantenimiento usan
  a lo sumo dos de los cuatro hilos, así siempre quedan dos para lo urgente, y una que esperó 30 s pasa primero. Hasta
  64 tareas en espera por prioridad: si se llena, una urgente corre en un hilo propio (no se pierde) y una no urgente
  se rechaza con su plan B (un trabajo del sistema termina pidiendo reintento; el buzón y el latido esperan a su
  próxima vez). Las lecturas repetidas del DM del agente y del chequeo de selectores se agrupan mientras esperan. Al
  arrancar, la limpieza de capturas, la publicación del catálogo y los restos de 1.68.0 van 5 s después, en un solo
  hilo; alarmas, temporizadores, el modo temporal y el buzón de salida siguen al instante. Los hilos terminan tras
  30 s sin trabajo; no hay sondeos nuevos ni servicios permanentes. El Centro de salud cuenta, por día, tareas,
  espera y ejecución totales (ms), esperas de más de 1 s, agrupadas, desbordes y rechazos («Fondo: …»). No se midió
  todavía en un teléfono: estos contadores son la medición.

Pruebas: `ExampleUnitTest` (ruta solo por horario y migración de claves), `ConfigurationBackupManagerTest` (respaldo
anterior a 1.73.0), `AssistantPreferencesCacheRecoveryTest`, `NowSourcesTest`, `WorkQueueTest`, JVM.

# Insto 1.72.0

Versión Android 104. Gemini Live: fin del habla con el texto, sin cortar colas, y medido.

- **Fin de la grabación con el texto de Live.** Si Live ya escribió una orden entera y cerrada («Prendé la linterna.»)
  que el teléfono reconoce, una orden corta termina tras 800 ms de silencio en lugar de 1100 ms. Si la frase quedó
  colgada («poné una alarma para…»), espera hasta 2 s. Sin Live, nada cambia.
- **El cierre de Live no corta la cola de un corte manual**: si no llegó texto después del fin, espera 900 ms sin texto
  además de los 350 ms. Se arregló también una carrera en ese cierre.
- **Preinterpretación local**: el texto definitivo de Live se lee en el teléfono mientras termina el silencio. Solo se
  usa si la transcripción final es idéntica, y siempre pasa por todas las validaciones. Lo provisorio nunca se ejecuta.
- **Vocabulario de Live** con los nombres propios primero y hasta 500 términos (antes, la misma lista de 1000 de
  Transcribe 1).
- Contadores nuevos en el Centro de salud: cortes adelantados, esperas alargadas, preinterpretaciones usadas y
  descartadas.

Medido (simulado, `LiveVoiceBenchmarkTest`): órdenes cortas de 940 a 640 ms de mediana si Live da el texto a 300 ms,
a 800 ms si lo da a 500 ms, y sin ganancia a 700 ms. Ningún corte nuevo, salvo en el peor caso guionado, que se
documenta. Ninguna cola perdida en cortes manuales con texto hasta 800 ms después (antes, 5 de 8). Pendiente en un
teléfono real: los tiempos reales de Live y su puntuación (`docs/TRANSCRIPCION-GEMINI-LIVE.md`).

# Insto 1.71.0

Versión Android 103. Diagnóstico con identificadores y pruebas críticas que bloquean.

- **«¿Por qué?» correlacionado por ids.** Cada pedido del panel tiene su id (`req-…`) y su sesión; el historial lo
  recibe explícito con cada ejecución (`PanelHistory.Ticket`, cuyo id es el de la fila). Antes había una referencia
  global al «último pedido» que cualquier fila del minuto siguiente tomaba: una fila de otra sesión, o sin pedido,
  podía mostrar la frase de otro. Los pasos de una cadena comparten el id de su pedido. Las filas viejas se siguen
  leyendo (sin id).
- La espera del panel al mandar al agente (`AgentDeliveryRace`) queda como pieza pura, probada con tiempo virtual:
  guardado lento, respuesta tardía, rechazo justo en el plazo y panel cancelado.
- Pasan a la puerta bloqueante de CI las pruebas críticas de voz, derivación al agente, teclado, temporizadores y
  cronómetros (ver `docs/TESTING.md`). `DoubtfulTranscriptionFlowTest` esperaba el WhatsApp de antes de 1.67.0 y
  fallaba: se actualizó.

Pruebas: `ActionTraceCorrelationTest`, `AgentDeliveryRaceTest` (JVM). Cada una se verificó reintroduciendo el bug.

# Auditoría 2026-12, etapa 1: prevención de regresiones

- **Planes de varios pasos:** `InstinctPlanEngine.execute` recibe la reserva del paso (`ActionResources`). Las 17
  pruebas de `InstinctPlanFlowTest` fallaban en `main` porque su ejecutor de prueba pedía el recurso otra vez y el
  paso se rechazaba a sí mismo («Ese ajuste tiene otra acción en curso»). Producción ya pasaba la reserva; ahora el
  contrato del gancho la exige.
- **Sin `runBlocking` en producción:** la verificación de reproducción (Spotify y sesiones de medios) y el pronóstico
  del aviso de lluvia esperan con `WorkerThreadAwait`, que se niega en el hilo principal en lugar de bloquearlo.
- **Baseline del nivel informativo:** el job `advisory` se pone en rojo solo con fallas nuevas; las 39 conocidas
  quedan listadas con su causa en `app/src/test/advisory-baseline.txt`. Se corrigieron 25 de las 64 que había.
- Pruebas nuevas de la pill (`PillCriticalFlowsTest`) y un benchmark reproducible (`PillPipelineBenchmarkTest`).
  Cinco clases críticas pasan a la puerta bloqueante. Detalle en `docs/TESTING.md`.

# Interno: `MainViewModel` más chico (sin cambios para la persona)

- El procesamiento de un pedido de voz después de la captura (Live, transcripción anticipada, cadena de respaldo,
  transcripciones dudosas, salud, métricas y cancelación) pasa de `MainViewModel.sendFloatingAudio` a
  `VoiceRequestProcessor`. El ruteo del texto queda en el ViewModel. Mismo comportamiento, sin llamadas nuevas.

Pruebas: `VoiceRequestProcessorTest` (JVM, bloqueante).

# Insto 1.70.0

Versión Android 102. Que no se pierda ninguna orden del Dot y que ningún envío salga dos veces.

- **Lectura de Slack paginada**, con un cursor por conversación y otro por hilo: antes, con muchos mensajes, con el
  tope de Slack para apps no internas o con un hilo leído tarde, una orden podía quedar sin leer.
- **Cada envío va a donde se encoló** (workspace, canal y agente); si cambiaste el destino, no se manda a otro lado.
- **Un envío dudoso nunca se repite**: se marca antes de mandarlo, así que aunque el proceso muera se busca primero en
  Slack; una búsqueda incompleta espera en lugar de mandar de nuevo.
- «En cola» solo cuando el envío quedó guardado; una cola llena lo dice en lugar de borrar otro.
- Un 429 frena toda la cola hasta lo que Slack pide.

Pruebas: `DotInboxRoundTest`, `DotOutboxSenderTest` (JVM, bloqueantes) y `DotSlackPersistenceFlowTest` (Robolectric,
informativa). Ver «Lectura y envío robustos» en `docs/DOT-SLACK.md`.

# Insto 1.69.0

Versión Android 101.

- Se va lo de 1.68.0: las respuestas del Dot ya no se muestran en Insto (siguen llegando por Slack). Lo que 1.68.0
  guardó en el teléfono (las conversaciones y sus ajustes) se borra solo al abrir Insto.
- Lo que le decís al Dot le llega como texto, desgrabado en vivo, en lugar del audio: no se desgraba dos veces. El
  audio sale solo si la desgrabación falla, o si tocás «Mandar el audio».
- En la tarjeta «¿Se lo mando a…?», el botón principal es «Enviar a <nombre>» (el texto, que se ve arriba); después
  «Editar» y, discreto, «Mandar el audio».

Pruebas: `VoiceToAgentFlowTest` (Robolectric, informativa): palabra clave → texto y nunca el archivo; tarjeta → texto o
audio; fallan todos los motores → audio; desgrabación dudosa → nada, audio guardado.

# Insto 1.67.2

Versión Android 99. Arreglo de 1.67.1: «Guardar canal» podía fallar sin que se viera por qué, y la prueba salía
al chat directo.

- **El resultado de «Guardar canal» se ve al lado del botón** y en un aviso emergente: «Canal guardado…» o «No se
  guardó el canal» con la causa (Insto no ve el canal, falta un permiso —con el nombre que da Slack—, el texto no es un
  canal). Antes el aviso quedaba al final de la sección, muchas veces fuera de la pantalla.
- **El último rechazo queda guardado:** al volver a Ajustes, «El canal no se guardó (hace X min): …» y que Insto sigue
  escribiendo por el chat directo hasta que se guarde.
- **«Listo» solo si de verdad quedó:** después de guardar, Insto relee la configuración.
- **Se ve a dónde va todo:** «Ahora Insto le escribe en el canal #…» o «por el chat directo», y el botón dice «Mandar un
  mensaje de prueba al canal #…» o «al chat directo». Su resultado, debajo del botón.
- Docs: los permisos `groups:history` y `groups:read` van en **User Token Scopes**, no en Bot Token Scopes.

Pruebas: JVM en `DotSlackTest` (explicación de los rechazos y estado del último intento en JSON, con y sin los campos
nuevos).

# Insto 1.67.1

Versión Android 98. El Dot ignora en su chat directo los mensajes que publica una app, y los de Insto salen marcados
así (`bot_id`, `app_id`, `bot_profile` «Insto»). En un canal donde está y que le pediste vigilar, sí los lee.

Qué cambia para vos:

- **Ajustes → Agente → Slack y tu Dot → «Dónde le escribe Insto»:** «Chat directo» (como en 1.67.0) o «Canal de
  Slack». Pegás el enlace del canal (`…/archives/C…`) o su ID; Insto lo prueba con Slack antes de guardarlo y explica
  qué falta si no lo ve («¿lo creaste con esta cuenta y estás adentro?») o si falta el permiso `groups:history`.
  «Copiar pedido para el Dot» copia el texto para pegarle en ChatGPT; «Mandar un mensaje de prueba» va al canal.
- **Con canal, todo va al canal:** pedidos, archivos, instrucciones enviadas por Slack, «Abrir el chat» y la lectura
  de órdenes (historial del canal y los hilos que abrió Insto). Al cambiar de conversación la lectura arranca
  «ahora»: el historial viejo del canal nunca se toma como orden.
- **Menos despertares del Dot:** con canal los acuses van solo a la bitácora (Slack y Ambos se ven deshabilitados, con
  la explicación; tu elección vuelve con «Chat directo»). Las respuestas a «Instinct pregunta» sí van al hilo de la
  pregunta (`#insto-respuesta …`), además de la bitácora.
- **Filtro de autor igual que antes:** solo cuentan los mensajes del Dot. Lo que publica Insto en el canal nunca es
  una orden ni una respuesta.
- **Manifiesto de Slack:** suma `groups:history` y `groups:read`. Hay que reinstalar la app de Slack y, si cambió,
  volver a pegar el token. Pasos en docs/DOT-SLACK.md, «Usar un canal (recomendado)».

Pruebas: JVM en `DotSlackTest` (configuración con y sin `agent_channel_id`, `channelId`, ID desde enlace, cursor al
cambiar de canal, acuses a bitácora, filtro de autor en el canal, respuestas a preguntas y `chatUris`).

Pendiente de verificar en un teléfono: guardar el canal, el pedido copiado, la prueba al canal y que el Dot conteste
en el hilo.

# Insto 1.67.0

Versión Android 97. **Protocolo Insto v11.** El agente remoto se muda de Instinct (WhatsApp) a tu Dot de OpenAI, por
Slack. WhatsApp sigue siendo el canal para escribirles a personas.

Qué cambia para vos:

- **Ajustes → Agente → Slack y tu Dot.** Pegás el token de usuario de Slack (`xoxp-…`, se ve como `••••abcd`),
  «Probar conexión», elegís tu Dot de la lista y «Mandar un mensaje de prueba». Los errores de Slack se explican en
  castellano. Cómo crear la app de Slack y qué pegarle al Dot: docs/DOT-SLACK.md.
- **«Mudar Insto a <nombre>».** Una sola vez: las órdenes programadas, las recurrentes, los planes y las propuestas que
  esperan se firman con la identidad del Dot, en un paso que se deshace solo si se corta. Desde ahí el agente se llama
  como tu Dot en todos los textos (panel, pill, Inicio, Ajustes, notificaciones, Centro de salud, «Ahora», búsqueda de
  Ajustes) y desaparecen el contacto de Instinct y «Abrir WhatsApp» para el agente.
- **Todo lo que mandás al agente sale por Slack:** pedidos escritos o dictados (la transcripción, y si elegiste también
  el audio original, como «Audio de Insto» en .m4a), capturas, adjuntos con su texto, «Compartir → Enviar al agente
  (Insto)», el orbe de Insto Main, los acuses de las órdenes (en el hilo del mensaje), las respuestas a preguntas y las
  instrucciones generadas. El panel dice «Enviado a <nombre>» solo cuando Slack lo confirmó; si no, «En cola para
  <nombre>: sale apenas Slack responda» y el envío queda en «Ahora» con «Reintentar».
- **Cola durable sin duplicados.** Reintenta sola, respeta el «esperá» de Slack (429) y, ante un envío dudoso, primero
  busca si ya llegó. Un pedido que no sale en 30 minutos no se manda más tarde: queda en «Pedidos en espera» con el
  aviso «No se pudo mandar a <nombre>».
- **«Abrir el chat»** abre el DM con el Dot en Slack (o en el navegador) y, si hay texto, lo copia al portapapeles.
- **Órdenes del Dot por Slack:** Insto lee el DM y los hilos de sus mensajes con la API, solo del usuario o bot del Dot
  (nunca por nombre), sin editar y de hace menos de 15 minutos. La notificación de Slack solo avisa que conviene leer.
  Esas órdenes no llevan firma: «Las órdenes por Slack (sin firma) como máximo en» decide si esperan tu confirmación.
  «Aceptar órdenes de» pasa a «Slack y buzón» o «Solo buzón»; Inicio las marca «SLACK».
- **Centro de salud:** sale «Contacto de Instinct»; entran el token, el DM, el último envío, la última lectura, la cola
  y la mudanza. La captura de pantalla para el agente ahora depende de Slack.
- **Copia de seguridad:** el token de Slack va solo en la copia completa; los ids y el nombre del Dot, como
  configuración. Las copias viejas (con WhatsApp) se restauran igual. Restaurar nunca muda ni deshace la mudanza.

Qué no cambia:

- Mandar WhatsApp a personas, el envío automático por Accesibilidad y su salud; el contacto del auto (si lo
  configuraste) sigue por WhatsApp.
- La gramática `#insto`, el validador, la autonomía, el freno, los planes, las órdenes programadas y recurrentes,
  «Instinct pregunta», el buzón firmado (`insto-v4`), el timbre, la bitácora, el catálogo vivo y «Deshacer».
- Nunca se guardan en logs el token, el texto de los mensajes ni los bytes de los archivos.

# Insto 1.66.0

Versión Android 96. Insto Main (la pantalla completa) pasa a ser accionable y gana una identidad propia: más
tipográfica, plana y monocromática. La pill y el panel flotante no cambian.

Qué cambia para vos:

- **Gemini Transcribe 1 transcribe tu voz.** Es el nuevo motor predeterminado y usa tu clave de Gemini. Si no está
  configurado, falla, se queda sin cuota o tarda, el mismo audio pasa a Groq Whisper (sin cambios) y, sin Internet, al
  reconocimiento local. Elegilo en **Voz e IA → Transcripción → Motor de transcripción** (Gemini, Groq o Local); ahí
  también ves la disponibilidad de cada uno, y en «Calidad y latencia» y el Centro de salud qué motor se usó, cuánto
  tardó, por qué hubo respaldo y cuántas veces acertó cada uno. Ver docs/TRANSCRIPCION-GEMINI.md.

- **Gemini Live: ves lo que decís mientras hablás.** El nuevo motor predeterminado, **Gemini Live + Transcribe**,
  manda el audio del micrófono a Gemini Transcribe Live 1 mientras hablás: la pill y Insto Main muestran el texto
  provisional (en gris) y el definitivo. Nada se ejecuta hasta que terminás de hablar y llega la transcripción
  definitiva, una sola por pedido. Si Live no se conecta, se corta o tarda, la misma grabación pasa a Gemini Transcribe
  1, después a Groq y, sin Internet, al reconocimiento local; si la clave de Gemini se rechaza o se queda sin cuota, va
  directo a Groq. Los audios guardados, compartidos, los reintentos y la segunda escucha de música siguen con Gemini
  Transcribe 1. Si ya habías elegido un motor, se respeta. Ver docs/TRANSCRIPCION-GEMINI-LIVE.md.
- **Lo que ves, se toca.** En HOY: la temperatura y las líneas del pronóstico abren la app del SMN; el titular del día
  abre el evento en curso o el próximo en tu calendario (o el calendario, si no hay); un toque en la regla de 24 horas
  abre el evento o la alarma que está debajo del dedo. Nueva lista **«Lo próximo»**: los eventos que quedan hoy y la
  próxima alarma, una fila cada uno; tocá un evento y se abre en el calendario, tocá la alarma y vas a las alarmas del
  Reloj. «+2 en el calendario» abre el calendario.
- **AHORA como tablero.** Cada cosa en curso es un instrumento: temporizador y cronómetro con dígitos grandes en mono y,
  el temporizador, una línea de progreso; los modos con «hasta 18:30 · quedan 42 min». El botón de la derecha hace lo
  de siempre (cancelar, pausar, terminar) y tocar el resto abre la hoja del reloj o tus recordatorios.
- **HOY monumental.** El número del día pasa a 88–110 sp según el ancho (crece poco con el texto grande, para que entre
  al 200 %), con la temperatura más grande colgada a la derecha. Si hay algo en curso, la tapa se achica un poco y deja
  lugar a AHORA.
- **Navegación abajo.** Hoy, Notas, Rutinas, Instinct y Aprender pasan a una barra inferior de palabras con número
  discreto («01 Hoy») y una línea debajo de la elegida; se corre mientras el teclado está abierto.
- **El compositor dice en qué está:** «LISTO PARA ESCUCHAR», «ESCRIBIENDO», «ESCUCHANDO» (con forma de onda),
  «TRANSCRIBIENDO», «PROCESANDO», «CONFIRMÁ», «EJECUTANDO», «HECHO» (con una inversión breve a blanco) o «NO SE PUDO»
  (en rojo). Campo de esquinas rectas.
- **Respuestas largas** pueden ocupar hasta el 70 % de la pantalla (antes, 360 dp como máximo).
- **Notas como cuaderno:** tocá una nota para editarla ahí mismo, tocá un ítem de lista para tacharlo; Editar y Borrar
  pasan al «···» de cada línea (y a las acciones de TalkBack).
- **Rutinas y escenas en grilla de módulos:** nombre grande, cantidad de acciones y ▶ (o «⏵ mantener» si es sensible).
  Dos columnas en el teléfono, tres en pantallas anchas, una con pantalla estrecha o texto grande.
- **Bitácora con marcas propias:** ● hecho, ↗ enviado, ✕ falló (en rojo), ◌ sin verificar.
- Márgenes adaptativos: 16 dp en pantallas estrechas, 24 en el teléfono, 32 en pantallas anchas.

Qué no cambia:

- Lo que hace cada pedido y cada confirmación (las sensibles siguen pidiendo mantener apretado). Abrir un evento, las
  alarmas o el SMN pasa por los mismos caminos locales que las tarjetas: con el teléfono bloqueado, pide desbloquear.
- La pill, el panel flotante, el audio, la transcripción, la sesión y el traspaso entre superficies.

[Detalle en la arquitectura de Inicio](../architecture/inicio.md#1660-insto-main).

# Insto 1.65.0

Versión Android 95. Inicio pasa a verse como una página impresa: más aire, menos cajas y la tipografía al frente.
Sigue siendo negro y gris, con el rojo solo para grabar y para errores. Los colores y las letras son los mismos.

Qué cambia para vos:

- **HOY como tapa.** Arriba, chico, «JUEVES · DICIEMBRE»; debajo, el número del día bien grande y, a la derecha, la
  temperatura. TalkBack lee la fecha completa: «Jueves 10 de diciembre».
- **Una regla de 24 horas** debajo del titular del día: marca la hora actual, tus eventos de hoy, la próxima alarma si
  suena hoy y los temporizadores en curso. TalkBack la resume en una frase («3 eventos hoy, el próximo a las 18:00;
  alarma 07:30»).
- **Lluvia por hora.** Si hoy se espera lluvia, debajo de la regla aparecen barritas tramadas en las horas
  correspondientes. Si no llueve, no aparece nada.
- **Secciones numeradas.** Cada sección empieza con una raya fina y un rótulo como «01 — AHORA» o «02 — PARA DECIDIR ·
  3». La numeración depende de lo que se ve en cada pestaña. Al entrar en una pestaña, las rayas se dibujan de
  izquierda a derecha.
- **Sin cajas.** Los accesos rápidos son una línea de palabras subrayadas. Las filas de la Bitácora, de Para decidir y
  de las órdenes van planas, separadas por rayas finas.
- **La hora a la izquierda.** En la Bitácora y en las órdenes de Instinct, la hora queda en una columna fija a la
  izquierda y el texto a la derecha.
- **Estados con palabras:** «OK», «↗ ENVIADO», «FALLÓ» (en rojo) y «SIN VERIFICAR», en lugar de íconos. Las opciones se
  abren con «···» y las ejecuciones repetidas con «+ 3 ejecuciones».
- **Íconos propios** para buscar, ajustes y cerrar, dibujados con trazo fino.
- **«↓ PANEL»** reemplaza la barrita para volver a la pill. La flecha baja un poco mientras arrastrás.
- **Secciones vacías:** una raya grande y una frase corta, por ejemplo «Todavía no hay órdenes de Instinct».
- Más margen a los costados (24 dp) y más espacio entre secciones.

Qué no cambia:

- Lo que hace cada pedido, cada botón y cada gesto.
- La pill, el panel flotante y el cuadro para escribir o hablar se ven y funcionan igual.
- Los datos: la lluvia por hora sale de la misma descarga del pronóstico que ya usaba la línea de lluvia, con la misma
  caché de 30 minutos.

[Detalle en la arquitectura de Inicio](../architecture/inicio.md#1650-inicio-editorial).

# Insto 1.64.0

Versión Android 94. Inicio usa toda la pantalla y deja de parecer una lista de ajustes. La estética es la misma:
negra, en escala de grises y con el rojo solo para grabar y errores.

Qué cambia para vos:

- **HOY es la portada.** Arriba, grande, el día y la fecha («Jueves 10») y la temperatura actual. Debajo, el titular
  del día y el clima de hoy y de mañana. Tocalo para ver el día completo, como antes.
- **La hora en la barra de arriba**, donde decía «Insto». La primera pestaña se llama **Hoy**.
- **Menos cosas vacías.** AHORA aparece solo si hay algo en curso. En Rutinas, si no tenés nada, una sola línea lo
  dice. Cómo crear rutinas y escenas ahora está en **Aprender › Para empezar**.
- **Números en los títulos y en las pestañas:** «PARA DECIDIR · 3», «BITÁCORA · 24 HOY». Las pestañas muestran cuántos
  pendientes tienen.
- **Para actualizar, tirá la lista hacia abajo.** Ya no hay botones de actualizar en cada sección. Una raya fina debajo
  de las pestañas muestra que se está actualizando. Los botones del detalle de HOY siguen.
- **Bitácora:** los filtros entran en una sola línea que se desliza.
- **Rutinas y escenas:** tocá la fila para ejecutarla. Las que piden confirmación se mantienen apretadas hasta que se
  llenan; en esas, un toque corto abre las opciones. Para renombrar, fijar o eliminar, mantené apretada la fila.
- **Para decidir:** la acción principal se destaca. Las filas que se pueden deshacer (acciones sin comprobar, «mañana
  no hay alarma») se descartan deslizándolas a la izquierda y te queda «Deshacer» durante 5 segundos.
- **Instinct:** una línea arriba resume el timbre, las órdenes y la última orden, y abre los niveles de autonomía. Las
  preguntas se responden en Hoy; en Instinct, una línea te lleva ahí. Las horas dicen «hace 4 min» o «ayer 18:30».
- **Mientras carga** ves el lugar del texto en gris en vez de «Cargando…». No se mueve nada cuando llega.
- **Las opciones** de rutinas y de la Bitácora se abren en una hoja desde abajo, con «Eliminar» en rojo.
- **Al bajar en Hoy**, queda una línea fija con el día, la temperatura y lo que está en curso. Tocala para volver
  arriba.

Qué no cambia:

- Lo que hace cada pedido y cada botón: todo pasa por el mismo lugar que antes.
- La pill, el panel flotante y el cuadro para escribir o hablar se ven y funcionan igual.
- La búsqueda, la posición de cada pestaña, el traspaso desde la pill y el gesto para volver.
- Las preguntas y propuestas de Instinct no se descartan deslizando, porque no se pueden deshacer: siguen con su botón.

[Detalle en la arquitectura de Inicio](../architecture/inicio.md#estética-y-ux).

# Inicio 2.0

- HOY muestra primero los datos disponibles. Agenda, clima de hoy y clima de mañana se actualizan por separado, con
  procedencia y antigüedad en el detalle.
- AHORA y PARA DECIDIR tienen controles directos y menos contenedores. Se pueden fijar acciones, rutinas y escenas
  desde sus menús y volver a abrir la última respuesta informativa desde Inicio.
- Bitácora permite filtrar por acciones, consultas, errores, Instinct y favoritos. El buscador local ordena por
  relevancia, admite erratas y abre la fila correspondiente.
- Inicio y la pill mantienen el pedido compartido durante el traspaso. Los permisos y las aperturas de Ajustes y
  del catálogo se consumen una vez. Las operaciones locales admiten deshacer cuando su inversa sigue siendo válida.

[Implementación, medición y validación](../architecture/inicio.md).

# Insto 1.63.0

Versión Android 93.

## Inicio

- **1.** Inicio y la pill conservan su sesión al rotar o cambiar la configuración y liberan al dueño que no vuelve.
- **2.** Deshacer en Notas revierte el último borrado o tachado sobre la libreta actual y conserva los cambios hechos por voz.
- **3.** Para decidir recuerda los descartes locales hasta que vence el aviso.
- **4.** HOY se actualiza al volver a Inicio, a medianoche y cada 30 minutos mientras está abierto, con el espacio reservado.
- **5.** Cada pestaña guarda su posición de scroll y la Bitácora compone sus filas por día a medida que entran en pantalla.
- **6.** Las relecturas se limitan a la pestaña visible y los cambios de Notas y Bitácora llegan por sus flujos.
- **7.** Los pronósticos de hoy y mañana se consultan en paralelo y los controles de la Bitácora siguen solo el estado que los habilita.
- **8.** Las pestañas se desplazan en horizontal y se pueden cambiar con un deslizamiento.
- **9.** La manija para volver al panel responde en todo el ancho de la barra.
- **10.** La búsqueda lleva a la fila exacta y la resalta brevemente.
- **11.** «Poner una» y los ejemplos dejan el cursor al final y abren el teclado.
- **15.** La línea de la pestaña acompaña el deslizamiento y las primeras filas aparecen en cascada al entrar.
- **16.** La pill e Inicio continúan el estiramiento al cambiar de ventana, con aparición directa si el movimiento está reducido.

# Insto 1.62.0

Versión Android 92. Arreglos y robustez: no hay funciones nuevas y el aspecto es el mismo.

Qué cambia para vos:

- **Los avisos de feriado y de día laborable siguen a tu alarma.** Si te llegó «Mañana es día laborable y no tenés
  ninguna alarma» y ponés una alarma para mañana, el aviso se va solo. Si te llegó «Mañana es feriado… y tenés una
  alarma a las 7:00» y borrás esa alarma o la pasás a otro día, también se va; si la cambiás de hora, el aviso dice la
  nueva. No aparece ningún aviso nuevo por esto ni se vuelve a avisar ese día.
- **«Abrir Reloj» cierra el aviso.** El botón (y tocar el aviso) abre las alarmas del Reloj y saca el aviso de la
  lista. Antes el aviso quedaba ahí.
- **Ícono de Insto** en los avisos de feriado, de día laborable y de lluvia, el mismo de los temporizadores, en vez del
  ícono genérico de información. El aviso de escena sugerida sigue con el de antes.
- **Chips de hábito sin repetidos.** Si dos sugerencias se leían igual (por ejemplo, dos «Lluvia»), queda solo la mejor
  ubicada.
- **Cronómetro.** Al iniciarlo, la respuesta ya no espera unos segundos para revisar la notificación: sale enseguida.
  Si la notificación no puede mostrarse (avisos bloqueados, interruptor apagado), lo sigue diciendo. En el Centro de
  salud, «Notificación del cronómetro» muestra la última publicación y ya no tiene «Probar variantes».

Qué no cambia:

- La notificación en curso del cronómetro y la de los temporizadores se publican igual que antes.
- Los textos de los pasos encadenados («Alarma 7:00 ✓ · No molestar 1 h ✓») son los mismos.
- Todo lo demás del panel y de los avisos funciona igual; parte del código del panel se reordenó por dentro.

# Insto 1.61.0

Versión Android 91. El aviso de feriados hace también lo contrario: avisa la noche anterior a un día laborable si no
tenés ninguna alarma.

- **Ajustes → Sugerencias proactivas → Día laborable sin alarma**, apagado de fábrica, a la hora del aviso de feriados
  (21:00 de fábrica): «Mañana (martes 10 de noviembre) es día laborable y no tenés ninguna alarma puesta», con
  «Abrir Reloj» y «Ahora no». Un aviso por día como mucho; nunca pone la alarma.
- Día laborable: de lunes a viernes, sin feriado, puente ni día no laborable en la lista de ArgentinaDatos. Sin la lista
  del año de mañana no avisa. Si la próxima alarma es más tarde hoy, tampoco: no se sabe si hay otra para mañana.
- «¿Cuándo es el próximo feriado?» entiende más formas: «¿cuándo hay feriado?», «¿cuál es el siguiente feriado?»,
  «¿qué feriado viene?», «¿cuánto falta para el próximo feriado?». Ver [LOCAL-INTENTS.md](../LOCAL-INTENTS.md).

# Insto 1.60.6

Versión Android 90. Tocar la notificación de un temporizador o del cronómetro abre una hoja encima de la app en la que
estabas, en vez de los ajustes.

- La hoja muestra lo que tocaste: el tiempo grande en vivo, el hilo de lo que queda y sus controles (Pausar / Seguir,
  +1 min y Cancelar; en el cronómetro, Pausar / Seguir y Poner en cero), que hacen exactamente lo mismo que los botones
  de la notificación. Lo demás que corre aparece abajo; tocarlo lo pasa al foco.
- Se cierra con atrás, deslizando hacia abajo o tocando afuera, y volvés a donde estabas. Si lo que tocaste ya terminó,
  lo dice; si el temporizador suena con la hoja abierta, la hoja se cierra y manda la pantalla de alarma.
- Escenas y modos abren lo mismo que antes. Ver [NOTIFICACIONES-EN-CURSO.md](../NOTIFICACIONES-EN-CURSO.md).

# Insto 1.60.5

Versión Android 89. El cronómetro no tiene consultas: toda orden de cronómetro lo inicia.

- «Cronómetro», «abrí / ver / mostrame el cronómetro», «¿cuánto lleva el cronómetro?» lo inician, igual que
  «iniciá el cronómetro». Si ya corre, la respuesta dice cuánto lleva. Vale venga la orden por la gramática, por la IA
  o por una frase aprendida (`StopwatchCommands`, aplicado en `LocalClockController.stopwatch`).
- «Ponelo en cero» con el cronómetro ya en cero lo inicia. Pausar, seguir y poner en cero (con tiempo) no cambian.
- Por qué: en un moto g «iniciá el cronómetro» llegaba como consulta («El cronómetro está en cero») y el cronómetro no
  arrancaba, así que su notificación no tenía qué mostrar. El diagnóstico de la 1.60.4 lo mostró: la 53 nunca se
  publicó y todas las variantes de prueba, incluida la copia idéntica, quedaron activas.

# Insto 1.60.4

Versión Android 88 (sobre la 1.60.3, que volvió al estado de la 1.60.0). La notificación del cronómetro: mismo camino que la del temporizador y diagnóstico en el teléfono.

- El cronómetro se publica solo por `LiveUpdates.refresh` y con el mismo armado que el temporizador; ya no se publica
  dos veces seguidas. No está demostrado que esto lo arregle.
- Cada publicación de la notificación del cronómetro queda registrada (plan, resultado de `notify()`, cancelación) y
  a los 2,5 s se mira si Android la tiene activa. Si no, la respuesta de «iniciá el cronómetro» lo dice.
- Centro de salud › Métricas y registros: fila «Notificación del cronómetro» y botón «Probar variantes», que prueba
  una por una las diferencias con la notificación del temporizador. Ver
  [NOTIFICACIONES-EN-CURSO.md](../NOTIFICACIONES-EN-CURSO.md).

# Insto 1.60.0

Versión Android 84. Se retira el chip de la barra de estado (exigía Android 16.1). Temporizadores, cronómetro y
escenas siguen en las notificaciones con sus botones y la barra de progreso; el modo temporal usa solo su propia
notificación. Ajustes › «En la barra de estado» pasa a llamarse «Notificaciones en curso».

- Al iniciar o reanudar un temporizador, si no se va a ver en las notificaciones (bloqueadas, categoría bloqueada o
  interruptor apagado), la respuesta dice por qué y dónde habilitarlo, como ya hacía el cronómetro.
- La notificación del modo temporal dice la condición «hasta que…». Una escena con fin se ve aunque haya un modo.
- Al volver a abrir Insto tras cerrarse y al desbloquear el teléfono, la notificación y su barra quedan al día.
- Centro de salud: «Avisos en curso: activos» o, si están bloqueados, el arreglo en una línea.
  Ver [NOTIFICACIONES-EN-CURSO.md](../NOTIFICACIONES-EN-CURSO.md).

# Insto 1.59.0

Versión Android 81. Insto Assurance: el resultado de cada acción dice la verdad y la recuperación nunca duplica efectos.
Insto Lab: los errores reales se convierten en casos reproducibles y en pruebas de regresión.

- **Un solo criterio de éxito.** La orden suelta, el pedido encadenado, el workflow del panel y las rutinas de Instinct
  leen el resultado con la misma regla (`ActionAssurance`): una falla cuyo efecto no se pudo verificar es incierta,
  nunca fallida. En la cadena se marca «?» en vez de «✗», en el workflow «Reintentar» ya no la reenvía y en las rutinas
  Instinct recibe `#insto-incierto` en vez de `#insto-error`. «Reintentar» del workflow también respeta el registro de
  despachos: lo que quedó incierto no se repite. Ver [ASSURANCE.md](../ASSURANCE.md).
- **Políticas por capacidad.** Cada capacidad declara qué la confirma, si es observable, cuánto se espera, si se puede
  reintentar o deshacer y si el último paso es tuyo (`OutcomeSettling.policy`).
- **Recuperación acotada.** El volumen absoluto, la linterna, los modos de sonido y No molestar se reintentan solos una
  vez si la lectura muestra que nada cambió y no hiciste otro pedido. Mensajes, llamadas, alarmas, temporizadores,
  eventos y Omniremote nunca se reintentan solos.
- **Tarjetas más claras.** «Volumen multimedia al 40 %», «No pude verificar si se creó el evento. Revisalo antes de
  volver a intentarlo», «La app se abrió; eso no confirma nada más». La estética no cambia.
- **Centro de salud.** Contadores nuevos: acciones verificadas, delegadas, inciertas y fallidas, recuperaciones,
  reintentos agotados o evitados por riesgo de duplicar, resultados tardíos, fallos al guardar y verificaciones lentas.
- **Laboratorio.** En el Centro de salud: probar una frase sin efectos (determinista por defecto, IA real solo si la
  autorizás), guardar casos desde «Lo que no entendí», el historial o la prueba, definir lo esperado, reproducir uno o
  todos, ver diferencias y exportar en JSON compatible con el corpus de pruebas, con anonimización y vista previa. Los
  casos quedan en el teléfono (máximo 200, retención de 30, 90 o 365 días). Ver [LAB.md](../LAB.md).
- **Inventario de backup.** Se clasificaron `holidays-status.json` y `voice_capture_focus` (1.58.0), además de
  `lab-cases.json`.

# Insto 1.58.0

Versión Android 80. Feriados de Argentina en el panel y un aviso la noche anterior si tenés una alarma, el audio que se
pausa mientras Insto escucha, y una tanda de arreglos de confiabilidad: el aviso de lluvia ya no pierde el día por un
pronóstico sin datos, el arranque deja el hilo principal libre y la app pasa a Android 13 como mínimo.

- **Feriados.** «¿Cuándo es el próximo feriado?», «¿mañana es feriado?», «¿el lunes es feriado?», «¿cuántos feriados
  quedan este año?» y «¿cuál es el próximo fin de semana largo?» se responden en el teléfono, sin IA, con una tarjeta
  que se lee en voz alta si está activado. Distingue feriados inamovibles y trasladables de los días no laborables
  (puentes). La lista es la de ArgentinaDatos: se guarda en el teléfono, se actualiza una vez por semana y, sin
  conexión, Insto responde con lo guardado y avisa que puede estar incompleta.
- **Aviso de feriado.** La noche anterior a un feriado o día no laborable, si tu próxima alarma es para ese día:
  «Mañana es feriado (…) y tenés una alarma a las 7:00», con «Abrir Reloj» y «Ahora no». Nunca cambia la alarma y avisa
  una vez por feriado. En **Ajustes › Sugerencias proactivas › Feriados**, encendido, a las 21:00 o a la hora que elijas.
  El Centro de salud muestra la última actualización, la fuente y el último fallo.
- **Pausar el audio mientras escucho.** La música o un video se pausan mientras Insto escucha, y siguen pausados durante
  la respuesta leída y la escucha de seguimiento, sin cortes entre una y otra; al terminar vuelven. Si Android no da el
  foco, graba igual. Se apaga en **Ajustes › Respuestas y sugerencias**; apagado, la respuesta leída solo baja el
  volumen, como antes. Las alarmas y los temporizadores siguen con su propio audio. El Centro de salud cuenta las veces
  que la red de seguridad tuvo que devolver el foco.
- **Aviso de lluvia más confiable.** Un pronóstico sin datos ya no consume el aviso del día: Insto reintenta una vez,
  cuando vuelve la red o 15 minutos después, dentro de la franja. Sigue habiendo un aviso por día como mucho. El Centro
  de salud cuenta los reintentos aparte.
- **Arranque más liviano.** Al abrir la app, solo el registro de fallos queda en el hilo principal; el resto se prepara
  en segundo plano, restaurando primero los volúmenes de alarma y temporizador y después las alarmas propias.
- **Compartir con Insto.** Insto solo acepta archivos compartidos por otra app con permiso de lectura; nunca archivos
  propios ni direcciones que no sean de contenido. El mensaje de error no cambia.
- **Android 13 o posterior.** Se quitó el código para versiones anteriores. Esperas internas que miraban cada pocos
  milisegundos ahora esperan una señal, y se corrigieron avisos del análisis estático sin cambiar la apariencia.

# Insto 1.57.0

Versión Android 79. Reconocimiento musical especializado para Spotify: Insto entiende mejor los nombres de artistas,
bandas, temas, álbumes y playlists que Whisper transcribe mal («Radio jed», «Eisi disi», «Masiv atak»), aprende de lo
que elegís y corregís, y reproduce menos cosas equivocadas. La transcripción general y el camino rápido no cambian.

- **Catálogo personal más completo.** Además de artistas y playlists, tus temas y álbumes (más escuchados, recientes,
  guardados) y lo que pediste y confirmaste desde Insto, con límites por tipo. Cada fuente se actualiza y falla por
  separado; no se piden permisos nuevos.
- **Fonética más amplia.** Formas en inglés, inglés dicho en castellano, nombres alemanes y nórdicos, siglas
  deletreadas y palabras pegadas o separadas, con una distancia fonética ponderada. Los nombres cortos necesitan más
  parecido para sonar solos.
- **Más seguro.** Nada suena por descarte: una pregunta sin respuesta, «Ninguna» o un parecido bajo no reproducen. Con
  una sola opción dudosa pregunta «¿Es esto?». Un título exacto de otro artista se pregunta. Tu historial nunca reemplaza
  un artista que existe con el nombre que pediste.
- **Aprende sin inventar.** Lo que elegís o corregís queda como nombre confirmado y entra al vocabulario de Whisper (solo
  la forma correcta). «No era esto» rechaza solo eso, sin borrar lo demás. Lo deducido solo queda como pista.
- **Recuperación y segunda escucha.** Si un pedido hablado queda en duda, Insto prueba otras formas de escribir el
  nombre, hasta 3 búsquedas más y una segunda transcripción del mismo audio con nombres musicales posibles, en hasta
  9 s. El audio se borra al terminar.
- **Ajustes › Spotify › Reconocimiento musical**: activar o no cada parte, ver y actualizar el catálogo, borrar nombres
  aprendidos. El Centro de salud muestra cómo se resolvió cada nombre. Detalle y validación pendiente en
  `docs/SPOTIFY.md`.

# Insto 1.56.0

Versión Android 78. Spotify Playback Reliability: con Spotify cerrado, «Reproducí Billordo en Spotify» suena con una
sola orden. Insto abre Spotify, espera a que anuncie el reproductor (hasta 15 s, con pausas crecientes y sin consultar
de más), se recupera sola si Spotify todavía no aceptaba la orden y comprueba que suene lo pedido.

- **Arranque adaptativo.** Distingue reproductor activo, teléfono inactivo y arranque en frío. En caliente no espera
  nada de más; en frío mide con reloj monotónico, incluye la latencia de cada consulta y termina en cuanto aparece el
  reproductor. Un solo presupuesto de 30 s desde que se identificó el contenido.
- **Recuperación acotada.** Un 404 «sin reproductor» o un dispositivo que se fue antes de escribir se recuperan una vez,
  con la misma URI, sin volver a buscar. Una escritura incierta (timeout, corte, 5xx) se comprueba leyendo, nunca se
  reenvía. Si algo empezó a sonar mientras tanto, no se interrumpe. Una orden nueva cancela todo.
- **Destino seguro.** El dispositivo activo sigue mandando; sin uno activo, solo el que es este teléfono (pista de un
  éxito anterior, su nombre en Spotify Connect, o el único teléfono que nada contradice). Nunca una computadora, un
  televisor u otro teléfono en silencio.
- **Más rápido en caliente.** La lista de dispositivos se lee mientras se resuelve la música; los permisos se comprueban
  antes de buscar.
- **Motivos claros.** «Spotify no está instalado», «Desbloqueá el teléfono…», «Android no dejó que Insto abriera
  Spotify desde acá…», «Spotify solo ofrece otros dispositivos…». «Reintentar» reproduce exactamente lo mismo.
- **Estados en la tarjeta.** «Buscando en Spotify…», «Preparando el reproductor…», «Esperando que Spotify esté
  disponible…», «Recuperando la reproducción…», solo cuando aportan.
- **Diagnóstico.** Arranque, etapa alcanzada y etapa del fallo, tiempos (apertura, reproductor, aceptación,
  confirmación), consultas y recuperaciones, sin IDs ni nombres. Detalle y protocolo de prueba en el teléfono en
  `docs/SPOTIFY.md`.

# Insto 1.55.0

Versión Android 77. Los temporizadores y el cronómetro de Insto se entienden de un vistazo: la pantalla que suena
muestra cuánto hace que terminó, la franja «Ahora» dibuja lo que queda de cada temporizador, la regla del tiempo se
acerca sola en los temporizadores cortos y, en Android 16, la notificación suma una barra de progreso. Solo cambia la
capa visual: alarmas, sonido, wakelock y almacenamiento siguen igual.

- **La pantalla que suena.** Arriba, chico, qué terminó; en el centro, «+0:07», el tiempo desde que terminó el primero
  que suena, rodando en JetBrains Mono; el fondo respira con la vibración (1 Hz, como mucho 8 % de blanco sobre negro).
  Con la voz para callar activa, la onda de voz en vivo. «Detener», grande y abajo; «+1 min», secundario. TalkBack oye
  «Terminó a las 18:40», nunca los segundos.
- **Barra en la notificación (Android 16).** Un temporizador muestra cuánto pasó de su duración total. Se mueve con
  cada evento y una vez por minuto; si impidiera el chip, se quita.
- **Regla con zoom.** Escalas de 5, 15 y 30 minutos con marcas en minutos desde ahora («5′», «10′»). La escala baja sola
  al acercarse el fin, con margen para no ir y volver; en 15 minutos o menos la marca se mueve de forma continua.
- **El hilo.** Debajo de cada temporizador en curso, en la franja y en su tarjeta de resultado, una línea de 1 dp que
  se acorta con lo que queda; quieta y gris en pausa. En los últimos 10 segundos los dígitos pasan a blanco y, al
  llegar a cero, la fila destella una vez antes de irse.
- **Pausa a la vista.** Los dígitos de un temporizador o un cronómetro en pausa respiran entre 100 % y 40 % de
  opacidad (60 % fijo con movimiento reducido).

# Insto 1.54.0

Versión Android 76. Insto reconoce mejor los nombres de música en los pedidos de Spotify: artistas, temas, álbumes y
playlists apenas mal transcriptos ya no terminan en «Spotify no encontró el contenido pedido». Además, los
temporizadores de Insto suenan siempre, pausan la música y se corrigen por voz sin dejar el anterior corriendo.

- **Catálogo musical personal.** Con los permisos nuevos (`user-top-read`, `user-follow-read`,
  `user-read-recently-played`, `user-library-read`), Insto guarda en el teléfono tus artistas más escuchados (corto y
  mediano plazo), los que seguís, los de lo escuchado hace poco y de tus álbumes guardados, y los nombres de tus
  playlists, con un peso. Se actualiza en segundo plano, como mucho una vez por día, respetando los 429 de Spotify. Con
  una autorización anterior todo sigue igual y Ajustes › Spotify pide «Reconectá para que Insto aprenda tus artistas».
- **Corrección de lo oído.** Antes de buscar, el nombre oído se compara con los alias aprendidos y con el catálogo
  usando una clave fonética rioplatense (b/v, c/s/z, ll/y, h muda, y el inglés a la criolla: «radio jed» → Radiohead).
  ≥ 0,90 se corrige solo; entre 0,75 y 0,90 es una duda; menos, no se toca. Un nombre exacto nunca se corrige.
- **Búsqueda tolerante.** Artistas, temas y álbumes se puntúan por similitud (más popularidad y peso en el catálogo)
  en lugar de exigir el nombre exacto. Un tema con artista reintenta una vez con filtros de campo. «Muchacha ojos de
  papel de Spinetta» prueba hasta tres cortes título | artista.
- **«¿Cuál?».** Si la mejor opción quedó en duda, o las dos primeras casi empatan, el panel muestra 2 o 3 chips. Tocar
  uno lo reproduce y lo guarda como alias; sin respuesta en 8 s suena la mejor.
- **Aprendizaje.** Los alias salen de esa elección, de «no, mejor Radiohead» después de un pedido de música, de tocar
  la frase oída para corregirla y de «Era…» en «Lo que no entendí» (donde ahora también quedan los pedidos de música que
  Spotify no encontró). Se ven y se borran en Ajustes › Spotify › Nombres aprendidos.
- **«No era esto».** La tarjeta de Spotify ofrece «No era esto»: el pedido vuelve al campo. Si corregís el nombre, se
  aprende como alias; si lo mandás igual, Insto no repite lo que sonó, ignora el alias que lo eligió y muestra las otras
  opciones. Las decisiones miran cuánto se parece el nombre, no la popularidad: un nombre apenas parecido ya no suena
  solo, y si varias opciones se parecen un poco, se pregunta en lugar de adivinar. «Otro…» de la tarjeta de llegada
  también vuelve a llevar el texto al campo.
- **Prompt de Whisper.** Suma los 12 artistas de más peso después de tus palabras y antes de las apps, sin pasar los
  600 caracteres ni los 224 tokens.
- **Centro de salud.** «Nombres de música»: qué oyó, qué corrigió, la puntuación y lo elegido en los últimos pedidos.
  Solo en el teléfono; no entra en el informe exportado.

### Temporizadores de Insto más firmes

Un temporizador de Insto suena siempre, aunque Android no dé alarmas exactas. Detalle en
[`docs/NOTIFICACIONES-EN-CURSO.md`](../NOTIFICACIONES-EN-CURSO.md#el-temporizador-que-suena-1540).

- **Alarmas exactas sin pedir permiso.** Insto declara `USE_EXACT_ALARM`: desde Android 13 las alarmas exactas
  quedan concedidas al instalar, y el aviso «Android no me deja usar alarmas exactas…» ya no aparece.
- **Respaldo si el servicio no arranca.** Si Android no deja arrancar el sonido desde segundo plano, aparece una
  notificación de alarma propia («Insto · temporizador (respaldo)») que suena, vibra, abre la pantalla del
  temporizador y tiene «Detener» y «+1 min». Al abrir esa pantalla vuelven el sonido en loop y la escucha por voz.
- **El teléfono no se vuelve a dormir** entre la alarma y el sonido: un wakelock de 10 s como mucho cubre ese hueco.
- **Revisión al abrir la app.** Si el proceso murió mientras sonaba, o forzaste la detención de Insto con un
  temporizador corriendo, al volver a abrirla el temporizador queda armado otra vez (o suena, si ya venció hace
  menos de 15 minutos). El Centro de salud ya no da por armado un temporizador cuyo fin pasó.
- **La música se pausa mientras suena.** Spotify y otras apps se pausan al sonar el temporizador y vuelven solas al
  detenerlo; tampoco ensucian la escucha por voz.
- **«No, de 15» reemplaza el temporizador.** Después de «poné un timer de 10 minutos», «no, de 15» cancela el de 10
  (aunque esté sonando) y pone uno de 15 con la misma etiqueta: queda uno solo. Si el de 10 ya no estaba, la tarjeta
  lo dice. Las alarmas del Reloj siguen como antes.

## Pruebas

- `MusicNameResolverTest` (nueva): clave fonética, similitud, cortes « de », umbrales, alias, corrección por voz y
  armado del catálogo. `SpotifyCatalogTest` actualizada con los permisos nuevos.
- `LocalTimersTest`: reemplazo de un temporizador (corriendo, sonando, ausente, rechazado), qué temporizadores pide
  revisar el arranque y el fin ya pasado. `ActionCorrectionTest`: «no, de 15», corrección en el lugar del
  temporizador (sin nota) y alarmas que siguen en `NEW_CLOCK`.

## Pendiente de verificar en un teléfono

- Reconectar Spotify y ver el número de artistas en Ajustes › Spotify › Nombres aprendidos.
- «Poné radio jed en Spotify», una duda con chips y el alias guardado al tocar uno.
- Temporizador de 1 minuto con la pantalla apagada y el teléfono quieto: suena a tiempo.
- Temporizador mientras suena música en Spotify: la música se pausa al sonar y vuelve al detenerlo.
- «Poné un timer de 10 minutos» y después «no, de 15»: queda un solo temporizador, de 15.
- Forzar la detención de Insto con un temporizador corriendo y volver a abrirla: el temporizador vuelve a quedar
  armado y el Centro de salud lo refleja bien.

# Insto 1.53.0

Versión Android 75. El Centro de salud pasa a ser una pantalla propia que, además de diagnosticar, arregla. Detalle en
[`docs/CENTRO-DE-SALUD.md`](../CENTRO-DE-SALUD.md).

- Se abre desde Ajustes › Mantenimiento, desde la insignia de Inicio y con «abrí los ajustes de salud». Arriba, un
  resumen («Todo en orden» o «N cosas para revisar») y **«Arreglar lo que se pueda»**: comprueba todo, corre las
  reparaciones seguras (reprogramar los temporizadores de Insto, reconectar el lector de notificaciones, rearmar el
  sondeo del buzón, republicar el catálogo, devolver el volumen de la alarma) y vuelve a comprobar.
- Cada aviso, agrupado por área, tiene **su botón**: pide el permiso ahí mismo (micrófono, contactos, calendario,
  cámara, ubicación, notificaciones), abre la pantalla exacta de Android (No molestar, alarmas exactas,
  accesibilidad, batería…), la clave del proveedor que corresponde (Gemini o Groq) o la sección de Ajustes. Al
  volver, la fila se comprueba de nuevo.
- **«Desactivadas por vos»**: lo que apagaste a propósito (callar alarma, Instinct, Gemini, captura, frases
  aprendidas…) ya no cuenta como aviso ni en la insignia.
- Comprobaciones nuevas: acceso a No molestar, cámara, ubicación y ubicación en segundo plano, clave de Google
  Routes, cuenta de Spotify, y temporizadores y alarmas de Insto (con reparación si Android perdió la alarma).
- Las capacidades de Instinct se muestran con su nombre («Temporizadores de Insto», «Activar No molestar») y no con
  el id interno. Las cuatro filas de la clave de Groq son un solo aviso. Se quitó «Modelo Vosk instalado», que
  repetía «Modelo de voz local».
- Métricas y registros (estabilidad, puntualidad, latencias, reglas en prueba, incidentes, exportar informe) quedan
  plegados al final.
- Ajustes: las filas cuya función tiene un aviso dicen «Requiere atención». La búsqueda toma sus palabras de un solo
  lugar; «Volver a Maps o Waze» se encuentra en «Modo auto y Bluetooth», donde está el interruptor.

## Pruebas

- Nuevas: `HealthCatalogTest`, `HealthFixesTest`. Ampliada: `SettingsIndexTest`. Actualizada:
  `WhatsAppHealthChecksTest` (la captura apagada es «Desactivada por vos»).

## Pendiente de verificar en un teléfono

- Negar el micrófono o la cámara y darlo desde el botón del aviso; volver y ver la fila actualizada.
- Con un temporizador de Insto en marcha, «Arreglar lo que se pueda» no lo duplica ni lo hace sonar.
- La insignia de Inicio y el resumen del Centro de salud muestran el mismo número.

# Insto 1.52.2

Versión Android 74. Los temporizadores muestran la cuenta regresiva y sus controles en el panel de
notificaciones, incluso en Android 15 y 16.0. El chip se solicita desde Android 16.1 si el sistema lo permite.

- En marcha: «Pausar», «+1 min» y «Cancelar». En pausa: tiempo restante, «Seguir» y «Cancelar».
- El temporizador tiene prioridad sobre el cronómetro, los modos y las escenas. Con varios activos, aparece el
  que vence primero.
- Ajustes y Centro de salud indican si Android bloquea las notificaciones de Insto o la categoría «Insto · en curso».

# Insto 1.52.1

Versión Android 73. Arreglo de 1.52.0: en teléfonos donde Android no promueve las actualizaciones en vivo de Insto
(`canPostPromotedNotifications()` en false), no se publicaba nada y el temporizador solo se veía con Insto abierto.

- Sin promoción, Insto publica igual la notificación en curso (cuenta regresiva, «Pausar», «+1 min», «Cancelar»):
  sin chip, pero visible en el panel y la pantalla de bloqueo.
- «Abrir ajustes de Android» no hacía nada si el teléfono no tiene la pantalla de actualizaciones en vivo: ahora cae
  a los ajustes de notificaciones de Insto y, si tampoco están, a la info de la app.
- Centro de salud: «Live Updates: sin chip; se ven como notificación común» en lugar de «bloqueadas por Android».

## Pruebas

- `LiveUpdatePlanTest` actualizada (estado sin promoción).

## Pendiente de verificar en un teléfono

- Con un temporizador puesto y Insto cerrado, que aparezca la notificación con la cuenta regresiva.
- Que el botón de Ajustes abra alguna pantalla de Android.

# Insto 1.52.0

Versión Android 72. Live Updates de Android 16: lo temporal que Insto deja corriendo se ve sin abrir la app, como
chip en la barra de estado, en la pantalla de bloqueo y en la pantalla siempre encendida. Misma estética: un glifo
monocromo nuevo, ningún color nuevo. Detalle en [`docs/NOTIFICACIONES-EN-CURSO.md`](../NOTIFICACIONES-EN-CURSO.md).

## En la barra de estado

- Entran solo los temporizadores (corriendo o pausados), el cronómetro, y los modos y escenas con fin. Los pedidos
  pendientes, los recordatorios y las escenas abiertas no entran ni se cuentan.
- Una sola notificación a la vez: lo que termina primero. Sin nada con fin, el cronómetro corriendo; después un
  temporizador pausado y el cronómetro pausado. El resto, en una línea: «+2 en curso».
- Temporizador corriendo: cuenta regresiva del sistema, «Pausar», «+1 min» y «Cancelar». Pausado: el tiempo quieto,
  «Seguir» y «Cancelar». Cuando suena, manda la notificación de siempre; con «+1 min» vuelve el chip.
- Cronómetro: cuenta hacia arriba con «Pausar»; pausado, «Seguir» y «Poner en cero» (sin pregunta: es un botón).
- Modo y escena con fin: cuenta regresiva o «hasta casa», y «Terminar». El modo usa su propia notificación (la del
  servicio, ID 43), promovida mientras es el protagonista: nunca dos para el mismo modo.
- Se actualiza cuando cambia una fuente (relojes, modo, escena, arranque, actualización, ajustes); sin sondeo. Lo que
  tiene fin se borra solo al vencer.
- Tocarla abre el Inicio, con la franja «Ahora». No usa el extra `EXTRA_NOW_ACTION` del panel, porque ese extra
  ejecuta la acción del ítem (cancelar, terminar) en lugar de mostrarlo.
- En Android 15 o anterior no cambia nada.

## Ajustes y salud

- Ajustes › Activación › En la barra de estado: interruptor general y uno para el cronómetro (los dos encendidos).
  Si Android bloquea las actualizaciones en vivo, una línea con el botón a sus ajustes; si faltan las notificaciones,
  el pedido de permiso. Viajan en la copia de Android (`live_updates`).
- Centro de salud: «Live Updates: activas / bloqueadas por Android / apagadas / no disponibles en esta versión de
  Android».
- El glifo nuevo reemplaza también el ícono de la notificación del temporizador que suena; nada más de esa
  notificación cambia.

## Pruebas

- `LiveUpdatePlanTest` (bloqueante, JVM): qué se promueve, qué no entra, «+N en curso», textos del chip, `blind`,
  acciones por estado e interruptores apagados.

## Pendiente de verificar en un teléfono

- Que el chip aparezca en la barra de estado con un temporizador, el cronómetro, un modo y una escena.
- Que la pantalla de bloqueo y la siempre encendida (AOD) lo muestren.
- Que no se duplique con el modo temporal (una sola notificación, la del servicio) ni con el temporizador que suena.
- Que los botones respondan con el teléfono bloqueado y que «+1 min» desde la notificación que suena devuelva el chip.
- Que la notificación cumpla lo que pide Android (`hasPromotableCharacteristics`, aviso en el log de debug si no).

# Insto 1.51.0

Versión Android 71. Temporizadores y cronómetro propios de Insto: ya no se delegan en el Reloj. Las alarmas siguen
en el Reloj.

## Temporizadores

- Varios a la vez y con nombre: «pausá el timer de la pasta», «sumale 2 minutos al timer», «cancelá el timer de los
  huevos», «¿cuánto le falta a la pasta?». `timer_pause`, `timer_resume` y `timer_update` dejan de ser no disponibles;
  nuevo `timer_status`.
- Se programan con una alarma exacta de Android; si el permiso de alarmas exactas no está, usan una inexacta y lo
  avisan. Se rearman tras reiniciar, actualizar, cambiar la hora o el permiso.
- Al vencer suenan con el sonido de alarma en bucle y vibración, en una pantalla sobre el bloqueo con «Detener» y
  «+1 min». Se cortan solos a los 10 minutos.

## Cronómetro

- Propio de Insto: iniciar, pausar, seguir, poner en cero (con confirmación) y «¿cuánto lleva el cronómetro?».
- Se quita la automatización por Accesibilidad del Reloj de Google.

## «Ahora»

- Muestra los temporizadores reales (los pausados sin descontar) y el cronómetro contando hacia arriba.

## Pendiente de verificar en un teléfono

- Que suene con la pantalla bloqueada; la pantalla completa en Android 14+ (`USE_FULL_SCREEN_INTENT`); el rearmado
  tras reiniciar.

# Insto 1.50.1

Versión Android 70. Arreglo del cierre de Insto que empezó en 1.49.0. Sin cambios visibles.

## Cierre al terminar un pedido

- **Qué pasaba:** desde 1.49.0, Insto se cerraba con `ExceptionInInitializerError` (causa
  `PatternSyntaxException`) cuando la animación de las palabras que «vuelan» a la tarjeta buscaba horas escritas
  («7:30»). La expresión `[:.](\d{2})(?![\d:])` es válida en la JVM, pero Android compila las regex con ICU, que
  lee `[:` seguido más adelante de `:]` como una clase POSIX (`[:alpha:]`) y la rechaza. Las pruebas de JVM no lo
  podían ver.
- **Arreglo:** `[.:]` en `WordFlightMatch`; mismo comportamiento.

## Pruebas

- `AndroidRegexSyntaxTest` (informativa): ninguna regex del código abre una clase con `[:` que ICU lea como POSIX.
  Sin el arreglo, señala exactamente `WordFlightMatch.kt:32`.
- Se compilaron con el motor ICU real (libicu 74) todas las cadenas constantes de las clases compiladas: esta era la
  única regex que la JVM acepta y ICU rechaza.

# Insto 1.50.0

Versión Android 69. Clima: lluvia hora por hora, avisos del SMN, viajes y ráfagas. Sin proveedores, servicios,
cachés ni pedidos de ubicación nuevos: se amplió la consulta de Open-Meteo que ya existía. Todo se resuelve en el
teléfono, sin IA. Misma estética: ninguna pantalla nueva, las tarjetas de siempre.

## Lluvia hora por hora

- **Preguntas nuevas, locales:** «¿a qué hora empieza a llover?», «¿cuándo para de llover?», «¿va a llover en las
  próximas dos horas?», «¿llueve esta tarde / esta noche / mañana a la mañana?», «¿cuánto va a llover?», «¿puedo
  tender la ropa?» y «mostrame el pronóstico por hora». Todas aceptan «en Rosario».
- **De dónde sale:** la misma request de respaldo a Open-Meteo, ahora con 48 horas de probabilidad, milímetros,
  código del tiempo, viento y ráfagas; caché de 30 minutos con la misma clave por punto.
- **Cómo lo dice:** probabilidad (%), cantidad (mm) e intensidad por separado; inicio y fin aproximados
  («alrededor de las 16», «entre las 15 y las 17»); «según Open-Meteo», y la fuente aclara que es un modelo. Un
  valor ausente nunca es cero.
- **¿Puedo tender la ropa?** Regla fija sobre las próximas 6 horas (probabilidad, milímetros y ráfagas), con el
  porqué: «Mejor no: en las próximas 6 horas la probabilidad de lluvia llega a 60 % y se esperan 1,2 mm.»
- **En las tarjetas de siempre:** la respuesta de lluvia (que sigue siendo del SMN si su pronóstico está fresco)
  y la de pronóstico suman «Por hora · Lluvia probable desde ~16 h · 4 mm · según Open-Meteo»; «¿Cómo viene el
  día?» también. La tarjeta de lluvia ofrece «Por hora».

## Avisos del SMN

- «¿Hay alerta?» y «¿hay tormentas?» consultan los avisos a muy corto plazo del SMN
  (`ssl.smn.gob.ar/feeds/avisocorto_GeoRSS.xml`, sin token) y ven si el lugar cae dentro del polígono.
- El feed no trae vencimiento: un aviso se muestra solo durante las 2 horas siguientes a su emisión (el SMN les da
  de 2 a 3). Uno vencido no se muestra nunca. Caché de 10 minutos.
- Si el SMN no responde: «No pude consultar las alertas del SMN.», nunca «no hay alertas». Open-Meteo puede sumar
  sus horas de tormenta como modelo, pero nunca contradice un aviso.
- Un aviso vigente aparece primero en la respuesta de lluvia y de pronóstico y en «¿Cómo viene el día?».
- Las alertas amarillas, naranjas y rojas por zona todavía no: ningún endpoint se pudo verificar (ver
  `docs/WEATHER-SMN.md`), y la respuesta lo aclara.

## Viajes y zona horaria

- Open-Meteo con `timezone=auto`: las horas se leen y se muestran en la zona del lugar.
- Con el teléfono fuera de Argentina, Open-Meteo es la fuente principal: no se intenta ni se menciona el SMN. En
  Argentina todo sigue igual.
- «¿Cómo va a estar mañana en Basavilbaso?» ahora se entiende; como cualquier localidad nombrada, no cambia la
  ubicación habitual.

## Viento

- Ráfagas desde 50 km/h (`HourlyRain.gustKmh`) en el período del pronóstico: una línea «Ráfagas de hasta 62 km/h
  alrededor de las 17».

## Centro de salud

- «Fuentes del clima» muestra el estado: Operativo, Degradado (respondió un respaldo después de una falla del SMN)
  o No operativo (no respondió nadie). Las preguntas horarias y las alertas se registran aparte.

## Pruebas

- `HourlyRainTest` (JVM): parser horario (mm, probabilidad, nulos, zona horaria), inicio y fin, la regla de la ropa,
  avisos vencidos con el feed real del 08/12/2026, y el SMN caído con Open-Meteo respondiendo.
- `WeatherIntentTest`: las frases nuevas y que las de siempre no cambian.

# Insto 1.49.1

Versión Android 68. Arreglo de la «Luz de voz» de 1.49.0, que no se llegaba a ver. Misma estética.

## «Luz de voz»

- **Ahora se ve al hablar.** La luz seguía el nivel del micrófono tal cual, y una voz normal da entre 0,15 y 0,45 de
  ese nivel: la luz quedaba en unas centésimas de alfa, invisible sobre el fondo del panel. Ahora el ruido del ambiente
  (hasta 0,1) no la enciende y una voz normal la lleva cerca de su máximo, que sigue siendo 0,12: un susurro.
- **Un poco más arriba.** El centro de la luz sube 64 dp desde el borde inferior, así el campo de texto y los botones
  no la tapan.
- Sigue siendo solo de Android 13 en adelante y no aparece con las animaciones del sistema desactivadas.

## Pruebas

- `VoiceLevelTest`: el ruido no la enciende, una voz normal sí, y llega al tope con una voz firme.

# Insto 1.49.0

Versión Android 67. Cinco mejoras visuales, sin tocar el reconocimiento, la ejecución, la verificación ni el historial.
Lo único nuevo fuera de la UI es un campo de estado y una política pura para «Mantener para confirmar». Todo usa la
curva y las duraciones de siempre (`InstoMotion`), se lee al dibujar (ningún efecto recompone el panel en cada cuadro)
y desaparece con las animaciones del sistema apagadas. Los efectos con shaders (AGSL) son de Android 13 en adelante;
antes se ve exactamente lo de 1.48.0. Misma estética: blanco, negro y grises; `Signal` sigue siendo solo para grabar y
para errores.

## «La frase se convierte en la acción»

- **Las palabras vuelan a la tarjeta.** Cuando aparece la tarjeta de resultado, hasta 3 palabras de la frase citada que
  también están en la tarjeta se desprenden y vuelan a su lugar en el título o la línea: «poné un timer de **diez
  minutos**» → «10 min», «mandale a **Juli**» → «Juli», «a las **siete y media**» → «7:30».
- **Qué empareja** (`WordFlightMatch`): palabras iguales de 3 letras o más que no sean de relleno (sin acentos ni
  mayúsculas), duraciones dichas y escritas con los mismos segundos, y horas. Como mucho 3, la primera de cada una.
- **Cómo se ve:** cada palabra viaja en un arco apenas curvo, cambia de tamaño entre el estilo de la frase y el de la
  tarjeta, y escalona 45 ms con la siguiente. En la tarjeta el lugar de destino queda vacío hasta que llega; en la
  frase, la palabra queda atenuada: ya se usó. Tocar la frase para corregirla funciona igual.
- **Sin tocar el layout:** la frase y la tarjeta solo dicen dónde está su texto; el panel dibuja el vuelo encima de
  todo y sigue a la tarjeta aunque todavía esté entrando.
- **Cuándo no vuela:** sin frase dicha (pedido escrito), si la tarjeta es de falla, de «Deshacer» o de medios, si la
  palabra no está a la vista, si algo no está medido. Una sola vez por tarjeta: ni «Comprobando…» → «Hecho» ni una
  rotación lo repiten.

## «Luz de voz»

- Mientras el panel escucha o graba, desde el borde inferior, bajo el micrófono, sube una luz blanca tenue que sigue la
  voz (sube rápido, baja lento, se apaga en silencio). Siempre blanca, también al grabar; alfa máxima 0,12.
- Encima, un grano fino y quieto de película en todo el panel (alfa máxima 0,03), que no se anima: en reposo no cuesta
  cuadros.

## «Mantener para confirmar»

- **En las confirmaciones riesgosas** (llamar, marcar, mandar un mensaje, «avisale a X que llego», borrar o mover un
  archivo, borrar un evento, descartar una notificación; un pedido encadenado, una rutina o una propuesta de Instinct si
  algún paso lo es) «Confirmar» se mantiene apretado: un relleno blanco lo cruza en 650 ms, el texto cubierto se invierte
  y, lleno, confirma. Toques a un tercio y a dos tercios, y el de éxito al llenarse.
- **Si se suelta antes** el relleno vuelve y no pasa nada; la primera vez, «Mantené apretado» tiembla un poco.
- **Nunca** para guardar un recordatorio, mandar una consulta ni lo que ya tiene «Deshacer». «Cancelar» no cambia.
- **TalkBack:** el botón se confirma con un toque doble, sin mantener; se describe como «Mantené apretado para
  confirmar».
- **Ajustes › Panel:** «Mantener para confirmar llamadas, mensajes y borrados», activado por defecto. Apagado, todo es
  como en 1.48.0. Está en el buscador y viaja en la copia de seguridad.
- **Estado:** `FloatingAssistantState.confirmHold`, puesto junto con `needsConfirmation` a partir del comando
  (`ConfirmHoldPolicy`) y limpiado en cada lugar donde `needsConfirmation` vuelve a `false`. Confirmar llama al mismo
  `onConfirm(true)`.

## «Regla del tiempo»

- Debajo de la línea de la franja «Ahora», una regla de 28 dp: «ahora» a la izquierda, marcas cada 15 minutos y cada
  hora, y la hora redonda cada 1, 2 o 3 horas según la escala.
- **Encima, lo que corre:** un timer es una muesca con su cabezal; un modo o una escena con fin, un tramo hasta su fin;
  «hasta que…», el tramo punteado hasta el tope; una escena sin fin, hasta el borde con una flecha. Los recordatorios
  y los pendientes no van: su hora es un vencimiento, no algo que pasa.
- **Escala:** el fin más lejano, redondeado a 30 minutos, entre 1 y 12 horas; lo que queda más allá, en el borde con una
  flecha. Un cambio de escala se anima.
- **Toque:** cerca de una marca abre la franja y hace destellar esa fila una vez. La regla no cancela nada por sí sola.
- En el panel y en el Inicio; no en el auto ni con Bluetooth, ni con las animaciones apagadas. Para TalkBack es
  decorativa: lo accesible siguen siendo la línea y las filas.

## «Disolución en tramado»

- Cuando la tarjeta de resultado sale con el panel abierto (la reemplaza «Deshacer», el panel vuelve a escuchar, viene
  otra cosa) se desintegra en un tramado de 1 bit, de arriba a la izquierda hacia abajo a la derecha, en 320 ms. Al
  deshacer, la tarjeta nueva se recompone con el mismo tramado al revés, desde la mitad de la salida de la vieja.
- Solo la tarjeta de resultado. Errores, respuestas, notas e información quedan como estaban; al cerrar el panel, la
  tarjeta se va con él.

## Pruebas

- JVM livianas: `WordFlightMatchTest` (palabras, duraciones, horas, relleno, tope de 3), `VoiceLevelTest` (subida,
  bajada y apagado), `ConfirmHoldPolicyTest` y `ConfirmHoldSettingTest` (qué es riesgoso, el ajuste y su búsqueda),
  `NowRulerTest` (1 h y 12 h, escena sin fin, «hasta que…», sin recordatorios ni pendientes, medianoche) y
  `StatusDissolveTest` (cuándo se disuelve y cuándo se recompone).

# Insto 1.48.0

Versión Android 66. Dos funciones que reutilizan lo que ya estaba, sin módulos ni almacenes nuevos: el historial del
panel (`PanelHistory`, `PanelHistoryPolicy.Replay`), las rutinas configuradas (`ConfiguredRoutineStore`), los pedidos
encadenados (`ChainCoordinator`), las escenas y los modos temporales con su foto y su restauración (`SceneLease`,
`ModeLease`), los disparadores de lugares, calendario y auriculares de los recordatorios y de Instinct, la tarjeta de
resultado, la franja «Ahora», el Centro de salud y el catálogo «¿Qué podés hacer?». Misma estética.

## «Guardá eso como…»

- **Rutinas armadas haciendo las cosas.** Hacés algunas acciones con Insto y decís «guardá eso como modo cine»,
  «guardá lo que hice como llegué» o «acordate de esto como modo lectura». «Eso» son las acciones del panel
  terminadas bien en los últimos 10 minutos, como mucho 8, en orden; la misma acción repetida seguida cuenta una vez.
  Si no hay ninguna: «No hice nada en los últimos minutos para guardar.»
- **Nunca se guarda a ciegas.** Una tarjeta muestra el nombre (editable) y cada paso con su casilla. Lo que no puede
  repetirse igual cualquier día aparece tachado con el motivo («tiene hora fija», «es una alarma: podría duplicarse»,
  «ya pasó») y no entra. Sin pasos marcados, «Guardar» queda apagado. Si el nombre ya existe: «Ya tenés “modo
  cine”. ¿Reemplazarla?».
- **Nombres:** la misma regla que las frases enseñadas. Nada que ya signifique otra acción, ni una frase aprendida, ni
  el nombre de una escena.
- **Por voz:** «modo cine», «activá modo cine», también encadenado («modo cine y pausá la música»). Corre por el mismo
  camino que los pedidos encadenados: una confirmación si algún paso la pide, la tarjeta con cada paso y «Deshacer»
  donde ya existía. «Borrá la rutina modo cine» pregunta antes de borrar.
- **Ajustes › Rutinas:** ver los pasos, renombrar, quitar pasos y borrar. Viajan en la copia de seguridad, en la
  sección de rutinas (el origen va aparte, así una versión anterior las sigue leyendo).
- **Instinct:** una rutina guardada así no queda habilitada; se enciende en el mismo lugar que las demás
  (Propuestas de Instinct › Rutinas para Instinct) y solo entonces aparece en su catálogo vivo.
- **Almacén:** `ConfiguredRoutine` suma `origin` (`USER_DEMONSTRATED`); un archivo sin ese campo se lee como antes.

## «Hasta que…»

- **Modos que terminan por contexto.** «No molestar hasta que termine la clase», «silencio hasta que salga del
  trabajo», «modo rodaje hasta que llegue a casa», «modo clase hasta que me saque los auriculares». Para los modos
  temporales (silencio, No molestar, volumen multimedia) y las escenas; nada más. «Vibración hasta las 13» sigue
  como estaba, por hora.
- **Solo disparadores que ya existían:** el fin del evento en curso, o del próximo que empieza en 10 minutos o menos
  (solo calendarios propios: nunca suscripciones, eventos de todo el día ni rechazados; si hay dos, chips para elegir;
  si no hay ninguno, «No veo ningún evento ahora.» y no hace nada); llegar a casa o al trabajo, o salir (con el margen
  de 3 minutos de siempre); desconectar los auriculares. Cualquier otra condición («hasta que llueva») se rechaza con
  ejemplos. Solo se abrió la forma exacta «[modo o escena] hasta que [condición conocida]»; el resto de los «hasta
  que» sigue rechazado y las negaciones e hipótesis pasan por `RequestSafetyPolicy` como siempre.
- **Tope innegociable:** un evento, su fin más 15 minutos; un lugar o los auriculares, 4 horas. Lo que llegue primero
  termina el modo. La tarjeta lo dice: «No molestar hasta que llegues a casa (o 4 h como máximo, 18:40).» Si la
  condición ya se cumple al pedirlo («ya estás en casa»), no cambia nada.
- **Al terminar** se devuelve solo lo que sigue como lo dejó el modo (un cambio a mano en el medio se respeta), igual
  que con duración. «Deshacer» y «Terminar ahora» como siempre.
- **Franja «Ahora»:** muestra la condición; si ya no se puede vigilar (se revocó el permiso, se borró el evento o el
  lugar), sigue hasta el tope y avisa: «No puedo ver cuándo llegás; termina 18:40.»
- **Sin servicio ni receiver nuevos:** la condición se guarda junto al lease (escritura atómica en
  `noBackupFilesDir`) y la leen las mismas señales que disparan los recordatorios por estado y los disparadores de
  Instinct, más la alarma del propio modo, que se vuelve a armar tras reiniciar, actualizar o cambiar la hora.
- **Cruce:** si arranca otro modo o escena del mismo tipo rige la regla de siempre (otro modo temporal se rechaza;
  otra escena reemplaza a la anterior), y la condición del anterior se va con él.
- **Instinct** no puede crear terminaciones por condición en esta versión; tampoco entran en rutinas.

## Centro de salud

- Contadores sin nombres ni textos: modos terminados por condición, por tope y a mano, y rutinas guardadas.
- **Puntualidad:** nuevo tipo «Fin por condición», la demora entre la condición y el fin del modo.

## Catálogo

- «¿Qué podés hacer?»: «Guardar lo que hiciste como rutina» y «Modos hasta que pase algo».

## Pruebas

- JVM livianas, con reloj fijo: `RoutineDemonstrationTest` (selección de «eso», nombres que chocan, codec con el
  origen y compatibilidad hacia atrás) y `UntilConditionsTest` (gramática, condiciones rechazadas, negaciones, tope,
  «lo que llegue primero», restauración parcial y cruce de leases).

# Insto 1.47.0

Versión Android 65. Insto Ambient e Insto Context: Insto entiende mejor las circunstancias y a qué te referís, sin
nuevas etapas en los comandos explícitos ni IA para Ambient. Detalle técnico y presupuestos en
[`docs/AMBIENT-CONTEXT.md`](../AMBIENT-CONTEXT.md).

## Insto Ambient

- **Las sugerencias aprenden en qué circunstancias** usás cada acción: hora, días hábiles o fin de semana,
  auriculares, música, casa o trabajo (si Lugares los conoce) y eventos por empezar. Estadística local y explicable:
  mantené apretado un chip para ver por qué aparece.
- **Desde el primer uso:** antes de una clase, «Silenciar hasta las …»; antes de una reunión, «No molestar hasta las
  …»; al conectar auriculares, «Seguir escuchando» o la app que solés usar con ellos.
- **«Ahora no»** (12 horas) junto a «No sugerir esto»; lo que descartás seguido deja de aparecer y vuelve si cambia
  tu rutina. Lo que hacés desde una sugerencia no cuenta como hábito. **Reiniciar aprendizaje** en Ajustes.
- Nunca dos sugerencias que hacen lo mismo, nada ya activo ni sin permiso; se revalidan al tocarlas. Nunca ejecuta
  nada sola.

## Insto Context

- **«Entender con Insto»** en el menú Compartir (texto e imágenes), separado de «Insto», que sigue mandando a
  Instinct. Reconoce direcciones, teléfonos, enlaces y eventos, primero en el teléfono.
- **Chips discretos** bajo lo compartido: «Cómo llegar», «Agendar», «Guardar contacto», «Abrir»; mantenelos
  apretados para conservar, descartar o corregir.
- **Referencias:** «llevame ahí», «agendá lo que dice acá», «guardá ese contacto», «llamá a ese número», «recordame
  llevar los documentos» (una hora antes del evento a la vista), «llevame al lugar que te mostré ayer». Si hay dos
  posibles, pregunta cuál. Todo pasa por la confirmación de siempre.
- **Gemini** solo para imágenes o textos que el teléfono no entiende, con «Leer con Gemini» (en Ajustes o tocado para
  ese contenido); nunca con datos sensibles y nunca dos veces lo mismo.
- **Memoria:** con «Recordar por 7 días», direcciones, eventos, fechas y enlaces; «Conservar» guarda hasta que lo
  borres. Nunca el texto ni la imagen, ni en copias ni en registros. Ajustes › Insto Context para verla, corregirla o
  borrarla.

## Centro de salud

- Contadores de Ambient y Context y una línea por día con aceptación y descarte de sugerencias, referencias
  resueltas y lecturas con IA reutilizadas. Sin nombres, claves ni textos.

## Pruebas

- JVM livianas: `AmbientModelTest`, `ContextEntitiesTest`, `ContextExtractionClientTest`.

# Insto 1.46.0

Versión Android 64. Tres funciones nuevas que reutilizan lo que ya estaba: escenas con su `SceneLease`, los lugares y su detección (`PlaceTriggers`), `RouteService` con su caché, `WhatsAppDispatcher` con la verificación de envío, la memoria de contactos y apodos, los pedidos encadenados, el pronóstico de hoy con su fuente de respaldo, la tarjeta de resultado, los chips de hábitos, el Centro de salud y el catálogo «¿Qué podés hacer?». Misma estética; unidades métricas.

## Sugerencias proactivas

- **Ajustes › Sugerencias proactivas:** dos interruptores, apagados por defecto. Al prender uno, pide solo los permisos que faltan, de a uno, con el arreglo de un toque de 1.44 (notificaciones; para escenas, también calendario y ubicación «todo el tiempo» si sus disparadores los usan).
- **Solo proponen o avisan,** con notificaciones locales de Insto: nunca WhatsApp, la bitácora ni Instinct, y nunca ejecutan nada solos. El estado (lo avisado, lo descartado, los contadores del día) se escribe de forma atómica en `noBackupFilesDir` y sobrevive reinicios. Una alarma exacta, que se vuelve a armar tras reiniciar, actualizar o cambiar la hora (`ProactiveReceiver`, como `SceneReceiver`).
- **Centro de salud:** avisos mostrados, aceptados y descartados de cada función, sin nombres ni textos; «Aviso de lluvia: sin datos» cuando ninguna fuente respondió.

### Escena sugerida por contexto

- **«Sugerirla cuando…»** en el editor de cada escena (Ajustes › Escenas): al llegar a casa o al trabajo (wifi; si no, proximidad de 150 m) y/o cuando empieza un evento cuyo título tiene ciertas palabras («clase»). Solo calendarios propios: nunca suscripciones (feriados, cumpleaños), eventos de todo el día ni rechazados. Duración por defecto opcional.
- **Cuándo:** 5 minutos seguidos en el lugar (si te fuiste antes, nada); de 5 minutos antes a 10 después del inicio del evento. Si coinciden los dos, una sola sugerencia.
- **Cuándo no:** con la escena activa; si la terminaste a mano o con «Deshacer» en las últimas 3 horas; si ya se sugirió para ese evento, o para ese lugar ese día; si la descartaste ese día; entre las 23:00 y las 7:00; o si ya hubo 3 sugerencias en el día.
- **Aviso:** «¿Activo modo clase?» con «Activar» y «Ahora no». Con hora de fin del evento, «Activar» dura hasta esa hora («hasta las 13:00»); si no, la duración por defecto de la escena. «Activar» la corre igual que por voz: `SceneLease`, tarjeta, «Deshacer» y franja «Ahora»; WhatsApp e Instinct siguen pidiendo confirmación.
- **En el panel:** mientras la sugerencia vale, aparece como chip (con contorno) antes de los de hábitos; mantenerlo apretado ofrece «Ahora no».

### Aviso de lluvia

- **Ajustes:** hora del aviso (7:30), días (todos), franja «afuera» fija (8:00 a 20:00), umbral 40, 60 (por defecto) u 80 % y la misma localidad del pronóstico.
- **Regla:** a la hora del aviso, el pronóstico de hoy por el camino de siempre (SMN y, si falla, el respaldo). Cuentan solo los períodos del SMN (madrugada, mañana, tarde, noche) que se cruzan con la franja «afuera»; avisa si alguno llega al umbral. Como mucho un aviso por día. Sin datos, no avisa ni muestra error. Si el teléfono estaba apagado o en Doze, avisa al despertar solo si todavía no empezó la franja «afuera».
- **Notificación:** canal de baja importancia, sin sonido. «Llevá paraguas: 70 % de lluvia a la tarde.», mínima y máxima si están («14° / 22°») y la fuente al final. «Ver pronóstico» abre el panel con la tarjeta del pronóstico de hoy.

## «Avisale a X que llego»

- **En local, sin IA** (`ArrivalMessageParser`, antes que el resto de la gramática): «avisale a Laura que llego», «… cuándo llego», «decile a mamá que estoy llegando», «mandale a Juan a qué hora llego», «… que llego a casa», «avisale a Juan que voy para lo de él», con modo («en colectivo / caminando / en auto / en bici»). Negaciones y condiciones nunca coinciden. Encadenado: «avisale a Laura que llego y llevame a lo de Laura» (el «llevame» corre después de enviar).
- **Contacto:** apodos y elecciones recordadas; chips si hay varios. **Destino:** el que dice la frase (lugar guardado, «a lo de X» o texto libre con el geocodificador); si no, el último usado con ese contacto (recordado solo en el teléfono) o su dirección; si no hay, chips «Casa», «Trabajo», «A lo de X» y «Otro…».
- **Tiempo:** ubicación fusionada y una consulta a Google Routes con caché; la latencia va al Centro de salud («Avisar llegada»). Duración redondeada hacia arriba a múltiplos de 5 minutos y hora de llegada en 24 h. A menos de 300 m: «Ya estoy llegando.».
- **Siempre se confirma:** la tarjeta muestra contacto, destino, modo y el borrador editable («Llego en 20 min, a las 13:45 aprox.»; «(en colectivo)» en transporte público), con «Enviar», «Cambiar destino» y los otros modos. Se envía por `WhatsAppDispatcher` con la verificación de siempre; sin «Deshacer», porque un mensaje enviado no se borra.
- **Errores:** sin permiso de ubicación, el arreglo de un toque que retoma el pedido. Sin clave de Routes o si la API falla, la tarjeta lo dice y ofrece «Mandar sin hora» («Ya salgo para allá.», editable) o «Reintentar»; nunca inventa una hora. Instinct no puede pedirlo ni está en su catálogo vivo.

## Catálogo, frases y pruebas

- **«¿Qué podés hacer?»:** «Avisar cuándo llegás» (mensajes), «Sugerir escenas» (modos) y «Aviso de lluvia» (clima).
- **Enseñar frases:** «Avisarle a alguien cuándo llego», también desde «Lo que no entendí».
- **Pruebas JVM livianas** con reloj inyectado: `ArrivalMessageParserTest`, `ArrivalTextTest`, `SceneSuggestionRulesTest`, `RainAlertRulesTest`.

# Insto 1.45.2

Versión Android 63.

- **El pronóstico ya no cierra Insto:** al aparecer una tarjeta alta (el pronóstico de hoy o de mañana), el campo de texto del panel quedaba más chico que su propio borde; el contorno trazado (`TracedTextField`, 1.42.0) calculaba un radio con un rango vacío (`coerceIn(0, negativo)`) y la app se cerraba con `IllegalArgumentException`. Ahora el tamaño interno y el radio nunca bajan de 0. Encontrado con la caja negra de 1.45.1 y el `mapping.txt` de la publicación.

# Insto 1.45.1

Versión Android 62.

- **Caja negra con ubicación del error:** además de los marcos de Insto, guarda los primeros 12 marcos de cada excepción de cualquier paquete (Android, Compose o clases renombradas por R8), que se reconstruyen con el `mapping.txt` de la publicación. Los mensajes de las excepciones se siguen descartando. Antes, en la versión firmada, un cierre quedaba solo como «java.lang.IllegalArgumentException», sin ninguna línea.

# Insto 1.45.0

Versión Android 61. Tres funciones nuevas que reutilizan lo que ya estaba: el parseo local, los pedidos encadenados, la tarjeta de resultado con «Deshacer», la autonomía de Instinct, el catálogo «¿Qué podés hacer?», «Lo que no entendí», los lugares guardados y el parseo de duraciones. Misma estética; unidades métricas.

## Control de medios

- **En local, sin IA:** «pausá / pará la música», «seguí», «poné play», «siguiente», «anterior», «adelantá 30 segundos», «atrasá diez segundos», «¿qué está sonando?» y «poné lo que estaba escuchando» (`MediaCommandParser`, antes que el resto de la gramática). Las duraciones usan `CommandDuration`; un salto va de 1 s a 1 h y no se pasa del tema.
- **Con acceso a notificaciones** usa las sesiones activas (`MediaSessionManager.getActiveSessions`); **sin él,** play, pausa, siguiente y anterior salen como teclas multimedia (`AudioManager.dispatchMediaKeyEvent`) y la tarjeta dice que no puede ver qué suena.
- **«Poné lo que estaba escuchando»** reanuda la última sesión conocida aunque esté en pausa; si ya no hay ninguna, abre la última app de música usada (`LastMediaStore`, solo en el teléfono).
- **Tarjeta viva:** app, tema y artista, con anterior / play-pausa / siguiente que siguen el estado de la sesión mientras está en pantalla. «Deshacer» en una pausa reanuda, y al revés.

## Escenas

- **Ajustes › Escenas:** crear, editar, reordenar y borrar. Cada escena tiene nombre, alias de voz y pasos en orden: No molestar (con o sin excepciones, o apagado), timbre (silencio, vibración, normal), brillo, pausar la música, temporizador, abrir una app, WhatsApp con texto fijo a un contacto y una orden para Instinct por el buzón firmado.
- **Por voz:** «modo clase», «activá modo rodaje», «modo clase por dos horas» (duración local); «terminá modo clase» o «salí del modo rodaje». Funciona encadenado: «poné modo clase y pausá la música».
- **Foto antes de tocar nada:** No molestar, timbre, brillo y lo que sonaba se guardan antes del primer paso (`SceneLease`, escritura atómica en `noBackupFilesDir`). «Terminá…», «Deshacer» y el fin de la duración devuelven solo lo que sigue como lo dejó la escena: un cambio a mano en el medio se respeta. El fin es una alarma que sobrevive reinicios y cambios de hora (`SceneReceiver`).
- **Paso que falla, los demás siguen:** sin acceso a No molestar o sin «Modificar ajustes del sistema», la tarjeta dice qué paso falló («No molestar ✗ · Vibrar ✓ · Brillo ✗») con el arreglo de un toque; al volver, el mismo pedido aplica solo lo que faltaba.
- **WhatsApp e Instinct** piden confirmación (una sola, con la lista); desde Instinct rige la autonomía de la categoría nueva «escenas» (Solo por defecto, como las demás), nunca manda WhatsApp por su cuenta y pide confirmación antes de los pasos con orden a Instinct.
- **Tarjeta:** nombre, pasos aplicados, cuenta regresiva si tiene duración y «Deshacer». La franja «Ahora» muestra la escena activa con «Terminar ahora». Las escenas entran en el catálogo vivo de Instinct.

## Cómo llegar

- **En local:** «¿cuánto tardo a casa?», «¿cuánto tardo en colectivo / caminando / en auto / en bici a X?», «¿en cuánto llego al trabajo?». «Llevame a X» abre la navegación ya iniciada en Maps (`google.navigation:q=…&mode=d|w|b`); en colectivo, las indicaciones de Maps; sin Maps, `geo:` para cualquier app de mapas.
- **Destinos:** los lugares guardados (casa, trabajo y cualquier palabra de su dirección, como «Expanish»), la dirección de un contacto («a lo de Juan») o texto libre con el geocodificador cerca de donde estás. Con varias coincidencias, chips; la elección se recuerda.
- **Origen:** la ubicación fusionada con precisión equilibrada. **Tiempo:** Google Routes API con tránsito real en auto y transporte público; clave y modo por defecto en Ajustes › Cómo llegar (la clave va cifrada y nunca a la copia de seguridad). Caché de 5 minutos por origen, destino y modo.
- **Tarjeta:** destino, modo, duración, distancia en km o m, hora estimada de llegada, «Llevame» y los otros modos. Sin clave o si la API falla: «Abrir en Maps». La latencia va al Centro de salud («Cómo llegar»).

## Catálogo, «Lo que no entendí» y pruebas

- **«¿Qué podés hacer?»:** controlar lo que suena (con saltos), qué suena y lo de antes, escenas (con tus escenas) y cuánto tardo (con tus lugares). Los ejemplos del panel suman tus escenas, «¿Cuánto tardo a casa?» y «Poné lo que estaba escuchando».
- **Enseñar frases:** activar o terminar una escena, cuánto tardo a un lugar, qué suena, lo que estaba escuchando y adelantar o atrasar.
- **Pruebas JVM livianas** del parseo nuevo: `MediaCommandParserTest`, `SceneParserTest`, `RouteParserTest`.

# Insto 1.44.0

Versión Android 60. Cinco mejoras de uso, en la misma estética (monocroma, oscura, contorno de 1 dp, Signal solo para grabar y errores, la curva de la casa y el toque propio). Con las animaciones del sistema apagadas, todo aparece en su estado final. Nada de esto va a Instinct, a la bitácora ni al buzón.

## «¿Qué podés hacer?»

- **Un catálogo, en un solo lugar** (`UserCapabilityCatalog`): 15 categorías (alarmas y timers, mensajes y llamadas, música, agenda, clima, notas y listas, recordatorios, lugares, contactos, modos del teléfono, navegación, apps y ajustes, pedidos encadenados, seguimientos y correcciones, Instinct). Cada capacidad tiene título, dos o tres ejemplos reales y lo que necesita, si necesita algo. Una prueba JVM pasa cada ejemplo por el camino local que lo lee; solo quedan afuera, explícitamente, los de la IA y los de Instinct. Se llama así para no confundirlo con `phone.CapabilityCatalog`, el catálogo semántico que lee el modelo.
- **Pantalla «Qué puede hacer Insto»:** se abre desde el Inicio (un botón discreto junto a «Acciones recientes»), desde el chip «¿Qué podés hacer?» del panel y por voz. Las categorías se despliegan como en Ajustes y el buscador ignora tildes y mayúsculas. Tocar un ejemplo abre el panel con la frase en el campo, sin ejecutarla. Si falta un requisito (permiso, Accesibilidad, acceso a notificaciones, clave de IA), la capacidad se ve en gris con «Necesita: …» y un botón que lleva al mismo lugar que el Inicio y Ajustes.
- **Por voz, en local:** «¿qué podés hacer?», «¿qué sabés hacer?», «ayuda» y «¿qué puedo pedirte?» abren el catálogo; «¿qué podés hacer con las alarmas?» o «… con las listas» lo abren en esa categoría. Con «Leer respuestas en voz alta», lee los nombres de las categorías o tres ejemplos de la pedida. «Ayudame a estudiar…» sigue yendo a donde iba.
- **Centro de salud:** «Catálogo abierto» y «Ejemplos probados desde el catálogo», sin textos.

## Tocar la frase escuchada para corregirla

- **Un toque en la frase** que Insto escuchó la pasa al campo de texto para corregirla (foco y cursor al final) con «Corregí el texto y envialo.». Si el pedido esperaba algo (una confirmación, opciones, un borrador), se descarta sin ejecutar nada; al enviar, la frase corregida se interpreta de cero, primero en local. Si la acción ya se había hecho, se puede editar igual, pero el pedido nuevo no la deshace. Mientras se graba o escucha, o mientras las palabras todavía están entrando, el toque no hace nada.
- **Se ve que se puede tocar:** un subrayado punteado gris de 1 dp bajo la frase y el toque de la casa. TalkBack la anuncia con la acción «Corregir la frase».
- **Mantener apretada una palabra** abre un menú chico: «Corregir esta palabra» (cambia solo esa y pasa al campo) y «Recordar cómo se escribe», que la guarda en el vocabulario propio.
- **Vocabulario propio** (`CustomVocabularyStore`, `custom-vocabulary.json`, escritura atómica): entra en las pistas del reconocimiento antes que los nombres de las apps, dentro del límite de siempre. Se ve, se agrega, se edita y se borra en Ajustes → Voz e IA → Reconocimiento e interpretación (y lo encuentra el buscador de Ajustes). En la copia de seguridad es la sección «Vocabulario propio», que al restaurar solo suma lo que falta.
- **Campo de texto:** cuando el texto llega desde afuera (esta corrección, un chip), el cursor queda al final; lo que escribís conserva su cursor y su selección.
- **Centro de salud:** «Frases corregidas tocando» y «Palabras agregadas al vocabulario».

## La franja «Ahora»

- **Lo que dejaste andando, en una línea:** timers y modo temporal con su fin, pedidos en espera y recordatorios por lugar o por estado, ordenados por lo que termina primero: «Ahora · Timer 4:12 · No molestar hasta 18:30 · 2 pendientes». Los segundos del timer ruedan (`RollingDigits`); con más de tres cosas, «+N». Se lee al abrir el panel o el Inicio y después de cada cambio, nunca con un sondeo. Sin nada andando, no se muestra.
- **En el panel,** arriba de los chips de sugerencias cuando está en reposo; en el **Inicio,** debajo de la tarjeta «Todo listo», con la cascada de entrada. En el auto o con audio Bluetooth, solo lo primero. Reemplaza la línea de pedidos en espera de 1.43.0 cuando la franja ya los muestra.
- **Un toque la despliega** en filas con su acción: «Cancelar» el timer, «Terminar ahora» el modo, «Enviar ahora» o «Descartar» un pedido en espera (descartar pide confirmación) y «Pausar» un recordatorio. Cancelar y terminar van por el mismo camino que la voz: verificador, historial, tarjeta de resultado y «Deshacer». Desde el Inicio, abren el panel para eso.
- **Por voz, en local:** «¿qué tengo puesto?», «¿qué está corriendo?», «¿qué dejé activo?» y «¿cuánto le falta al timer?» despliegan las filas y leen hasta tres cosas.
- **TalkBack** oye una sola línea estable, sin los segundos: ningún nodo aparece ni desaparece en cada tic.
- **Centro de salud:** «Franja Ahora usada» y «Acciones desde la franja».

## Ejemplos con tus datos

- **Los chips de ejemplo dejan de ser fijos** (`LiveExamples`): hasta seis, armados con lo que Insto ya tiene en el teléfono. Primero lo del momento: con música sonando, «Pausá la música» y «Siguiente canción»; con auriculares, «Leeme la lista del súper»; con una alarma para mañana, «¿A qué hora me despierto?»; de noche, «Poné una alarma a las 7 de la mañana»; con un timer andando, «¿Cuánto le falta al timer?». Después tus datos: un apodo o un contacto que elegiste, tus listas, tus lugares guardados, la localidad del clima y frases aprendidas que no están ya en los chips.
- **Estables durante el día:** el orden se mezcla una vez por día, así no saltan en cada apertura. Sin lo que ya está en los chips (hábitos, frases) ni lo que necesita algo que falta. Sin datos propios, unos pocos genéricos. Nunca el nombre de un contacto que no sea un apodo o una elección guardada.
- **Tocar uno solo completa el campo,** como antes.

## Errores con arreglo a un toque

- **Cada error conocido del panel tiene su arreglo** (`PanelErrors`, `PanelFix`): permiso (calendario, cámara, contactos, ubicación), Accesibilidad, acceso a notificaciones, clave de Groq o Gemini, ubicación todo el tiempo, conexión, reintentar o abrir una sección de Ajustes. La tarjeta de error muestra el texto y un solo botón, con el estilo de los botones del panel; Signal y el temblor de siempre.
- **El pedido espera el arreglo** (`FixThenResume`, con las reglas de «desbloquear y seguir»): solo el texto, en memoria y por 5 minutos; nunca el audio. Cuando el arreglo se cumple (el permiso concedido, el servicio activo al volver, la conexión de vuelta), «Listo, sigo con tu pedido» y el pedido vuelve a pasar por el camino de siempre, así que cualquier confirmación se pide de nuevo. Si empezó otro pedido o se cerró el panel, no se retoma nada; si al volver el arreglo no se cumplió, el error queda como estaba.
- **Sin conexión:** si el pedido puede quedar en espera, el botón dice «Mandarlo cuando haya conexión» y usa la cola de 1.43.0 (visible en la franja «Ahora»); si el panel sigue abierto cuando vuelve la red, sale solo.
- **Centro de salud:** «Errores con arreglo ofrecido», «Arreglos tocados» y «Pedidos retomados después de un arreglo».

# Insto 1.42.0

Versión Android 58. Mejoras de movimiento y de tacto; la estética no cambia (monocroma, contorno de 1 dp, Signal solo para grabar y errores, una sola curva). Con las animaciones del sistema apagadas, todo queda quieto en su estado final: el panel se cierra al instante, sin vista previa del gesto.

- **El panel se cierra con el gesto de atrás:** mientras el dedo avanza (Android 14+), el panel se achica hasta 0,94 desde su borde de abajo, baja hasta 24 dp y el velo se aclara en la misma proporción. Si soltás sin confirmar, vuelve a su lugar; si confirmás, termina de irse desde donde quedó. Durante el gesto no se corta nada (micrófono, grabación, lectura en voz alta, pedidos): eso pasa recién al confirmar, como siempre. Con una captura de pantalla elegida, atrás solo la quita; con el diálogo de descartar abierto, atrás lo cierra; atrás con un borrador hace lo mismo que antes.
- **Una sola salida del panel:** atrás, la X, el toque afuera sin borrador, el botón Cerrar de las tarjetas y el cierre solo después de una tarjeta de resultado usan la misma: el panel baja unos 40 dp, se achica a 0,97 y se desvanece junto con el velo (240 ms), y recién ahí se cierra, sin sumar la animación del sistema. Mientras se va no recibe toques y se cierra una sola vez; si la animación no termina en 400 ms, se cierra igual. Con la pantalla apagada u otra app adelante, se cierra directo. El micrófono se suelta en el acto y el panel sigue mostrando lo que mostraba hasta irse. El cierre solo después de una tarjeta conserva, como antes, el contexto para seguir («¿y mañana?»).
- **Los envíos no esperan:** mandar un texto, un audio o un adjunto, pasar a WhatsApp, al marcador o a otra app, abrir Ajustes y el aviso de una acción completada cierran el panel en el acto, con la transición de siempre.
- **Ajustes → Inicio con el gesto de atrás:** Ajustes se corre a la derecha (hasta un quinto del ancho) y se achica a 0,96 siguiendo el dedo; si se cancela, vuelve, y si se confirma la transición de siempre sigue desde ahí, sin salto. El Inicio no se ve detrás durante el gesto (haría falta rehacer la navegación).
- **Onda de voz que corre:** la onda muestra los últimos 48 niveles del micrófono, uno cada 45 ms: lo nuevo entra por la derecha y lo viejo se va por la izquierda, con un desplazamiento suave entre muestras. Mismo trazo, alto y color. Al empezar a escuchar arranca plana. Con las animaciones apagadas, barras quietas según el nivel actual, como antes.
- **El panel se arma al abrir:** la línea de la cabecera se traza desde el centro hacia los bordes y la cabecera, el contenido y la fila de entrada aparecen uno después del otro (45 ms entre bloques). Una vez por apertura: no se repite al cambiar de fase ni al rotar, y no atrasa el teclado, el micrófono ni la medición de apertura. Si el panel ya está trabajando, el barrido de la línea empieza cuando terminó de trazarse.
- **Tachado que se dibuja:** en la tarjeta de listas, tachar un ítem dibuja una raya de 1 dp de izquierda a derecha (180 ms, línea por línea si ocupa dos) y después el texto pasa a gris; destildar o tocar Deshacer la recoge de derecha a izquierda. Lo que ya venía tachado se ve quieto. En Ajustes → Notas y listas, la misma raya, quieta. Tachar o destildar ya no vuelve a deslizar toda la tarjeta: se actualiza en su lugar.
- **Vibración pegada a lo visual** (siempre la del sistema, que respeta su ajuste): al terminar bien, una confirmación (Android 11+) con el destello de «Hecho», en lugar del doble tic; un error, un rechazo (Android 11+) cuando tiembla la tarjeta; tachar y destildar en una lista, la de activar y desactivar (Android 14+; un tic antes); el gesto de atrás, una vez al pasar la mitad y otra si vuelve atrás (Android 14+). El tic al empezar a escuchar no cambia.
- **Toque propio en lugar del ripple:** al apretar cualquier cosa tocable, el bloque sube un escalón de gris (un escalón hacia el negro si es blanco) y se dibuja un contorno de 1 dp en blanco que sigue su forma; entra en 140 ms y se va en 140 ms, sin círculo ni nada que crezca desde el dedo. Un toque rápido muestra la entrada entera antes de irse; si la lista empieza a scrollear, se va en el acto. Vale para toda la app: los `clickable` lo toman del tema (`InstoIndication` como `LocalIndication`) y los botones, chips, menús, interruptores y casillas de Material, que dibujan su ripple por su cuenta, lo toman de envoltorios con el mismo nombre y los mismos parámetros (`InstoControls.kt`), sin cambiar colores, formas, tamaños ni áreas de toque. El ripple de Material queda apagado. El hundimiento de los botones que ya lo tenían sigue y se suma; el velo del panel sigue sin indicador. Con las animaciones apagadas, el cambio es instantáneo.
- **Bordes que se desvanecen al scrollear:** las filas de la respuesta, el contenido del panel, la lista de Ajustes y las listas de accesos directos y de apps excluidas de la captura se funden a transparente arriba y abajo (16 dp), cada borde solo mientras hay algo oculto de ese lado; aparece y se va en 140 ms (`Modifier.scrollFade`). En Ajustes, la línea de 1 dp bajo la cabecera aparece solo cuando la lista pasó por debajo; arriba de todo no hay línea. Con las animaciones apagadas, el fundido y la línea se muestran y se ocultan sin animar, pero se siguen dibujando.
- **La respuesta llega en cascada:** en la tarjeta de respuesta, la de resultado y la de listas, y en los chips de sugerencias (hábitos, recientes, ejemplos) y el de «¿La próxima vez lo hago sin IA?», las filas y los chips entran uno después del otro (45 ms entre cada uno), una sola vez por tarjeta: no se repite al recomponer, al rotar, al tachar un ítem ni al volver a la vista un chip de la fila. El dato grande que rueda sigue siendo el primero. Solo los primeros ocho esperan; del noveno en adelante aparecen sin demora. El panel cambia de tamaño con la curva de la casa (240 ms), también al cambiar el estado y la etiqueta del botón principal, sin resorte. Con las animaciones apagadas, nada se demora.
- **Campo de texto que traza su contorno:** el campo del panel es propio (`TracedTextField`, armado como el de Material: mismo alto, padding, tipografía, forma, etiqueta con captura, texto de ayuda, semántica y foco automático al abrir como asistente). En reposo se ve igual: contorno de 1 dp gris. Al tomar el foco, un contorno blanco de 1 dp se traza desde el centro de los bordes de arriba y de abajo hacia los costados hasta cerrarse (420 ms); al perderlo se recoge (140 ms). El cursor es blanco, de 2 dp, con el parpadeo seco del sistema que queda fijo mientras escribís; la selección, manijas blancas sobre gris. Con las animaciones apagadas, el contorno pasa a blanco sin trazarse.
- **Arranque sin corte:** al abrir Insto desde el lanzador, la pantalla de inicio negra con el ícono (`core-splashscreen`, solo en la pantalla principal; el panel no tiene) se va mientras el Inicio entra: el ícono sube 24 dp, se achica a 0,9 y se desvanece junto con el fondo (240 ms), y la cascada del Inicio arranca en ese mismo momento. No se retiene esperando datos. Si el sistema abre la app sin esa pantalla, la cascada arranca igual a los 300 ms. Con las animaciones apagadas, la pantalla de inicio se va sin animación propia.

# Insto 1.41.0

Versión Android 57. Cinco movimientos del panel, en la misma estética.

- **Velo propio detrás del panel:** Ink de 0 a 0,45 con la misma curva de entrada del panel, sin el oscurecido del sistema; desenfoque leve (24 px) en Android 12+ cuando el sistema lo permite.
- **La frase escuchada entra palabra por palabra** (comillas primero, 30 ms entre palabras, ~600 ms en total), sin mover el diseño.
- **El dato grande de la respuesta rueda desde 0** una sola vez, con cifras tabulares.
- **El glifo de la fase cruza el ícono que sale con el que entra;** de «Escuchando» a «Pensando» el anillo se contrae.
- **Acciones recientes:** lo que se va se cierra, lo que llega se abre y el resto se desliza; los botones de lo que sale quedan desactivados.

# Insto 1.40.1

Versión Android 56. Cuatro detalles visuales del panel y de Ajustes; la estética no cambia (monocroma, contorno de 1 dp, Signal solo para grabar y errores). Con las animaciones del sistema apagadas, todo queda quieto en su estado final.

- **Sin spinner en el botón principal:** mientras el panel trabaja, el botón muestra el riel del glifo «Ejecutando» (una línea con un tramo que la recorre) en negro sobre blanco, en lugar del indicador circular. `PhaseGlyph` acepta un color opcional.
- **Números que ruedan:** el contador «m:ss» y la cuenta «N s» de la grabación del panel, y los segundos de la cuenta regresiva del orb («CHAT · 0.8 s → MIC»), cambian dígito por dígito: el nuevo entra desde abajo y el viejo sale hacia arriba; lo que no cambia queda quieto (`RollingDigits`, en JetBrains Mono). TalkBack ve un solo elemento con el texto completo, sin región viva ni nodos que aparecen y desaparecen en cada tic.
- **Destello al terminar bien:** una tarjeta de resultado verificada («Hecho») enciende su contorno en blanco y vuelve a su gris en 600 ms, una sola vez por tarjeta. Los fallos no cambian. La línea que barre el panel, al terminar, completa su pasada hasta el borde derecho (como mucho 350 ms) antes de apagarse.
- **Ajustes que se despliegan:** las secciones se abren creciendo hacia abajo y se cierran más rápido; la flecha gira media vuelta. Al tocar una sección mientras se cierra otra de más arriba, la cabecera tocada queda donde estaba. Lo que abre la búsqueda o un pedido por voz se abre sin animación.

# Insto 1.40.0

## Notas y listas

- **Listas y notas en el teléfono, sin IA:** «anotá leche en la lista del súper», «agregá pan y huevos a la lista del súper», «sumá yerba a la lista», «sacá la leche de la lista», «tachá el pan», «ya compré la yerba», «¿qué hay en la lista del súper?», «leeme la lista», «¿qué listas tengo?» y «vaciá la lista del súper», que siempre pide confirmación. Las notas sueltas: «anotá: llamar al contador», «anotá que el lunes viene el plomero», «¿qué anoté?», «mis notas».
- **Qué lista:** «la lista» es la última que usaste o, si no hay, la del súper. «Lista del súper», «de compras» y «del supermercado» son la misma. Las otras listas se crean la primera vez que las nombrás («anotá tornillos en la lista de la ferretería»).
- **Cómo se guarda:** en un archivo del teléfono (`notes-lists.json`), sin red. Cada ítem tiene texto, fecha y si está tachado. Lo tachado queda 24 horas en gris y después se borra. No se repiten ítems: «Leche» y «la leche» son el mismo (`PhraseCanonicalizer`).
- **Tarjeta del panel** con casillas para tachar, **Compartir** (la lista va por WhatsApp a un contacto con el flujo de envío de siempre, siempre confirmado) y **Deshacer** durante unos segundos. Deshacer vuelve la lista a como estaba antes del cambio; no usa el diario de `PanelUndo`, porque las notas no son acciones de Android.
- **Respuestas habladas:** con «Leer respuestas en voz alta», se leen la lista o las notas, hasta 8 ítems y después «y N más».
- **En cadenas:** «anotá pan y poné un timer de diez minutos» funciona. Agregar y sacar ítems pueden ir en una cadena; vaciar y compartir, no. «Otra vez» no repite notas y las sugerencias según tus hábitos no sugieren notas.
- **Ajustes → Notas y listas:** ver, editar y borrar las listas, sus ítems y las notas.
- **«Lo que no entendí»:** «anotá» deja de contar como mensaje cuando la frase es de notas. Nada va a Instinct, a la bitácora ni al buzón.
- **Copia de seguridad:** sección «Notas y listas», que se restaura reemplazando o sumando lo que falta.
- **Centro de salud:** «Cambios en notas y listas» y «Listas y notas consultadas», sin textos.

## Conversación de ida y vuelta

- **Ajuste nuevo en Voz e IA → Respuestas y sugerencias: «Seguir escuchando después de responder»**, con *Nunca*, *Con auriculares o bloqueado* (por defecto) y *Siempre*.
- **Cuándo se reabre el micrófono:** cuando termina de leer una respuesta en voz alta, o cuando el panel hace una pregunta (una aclaración, un borrador al que le falta un dato, la elección de un contacto). Escucha 6 segundos con el mismo detector de voz; si nadie habla, se cierra sin ruido. Si empezaste a hablar, la espera del silencio final es la de siempre.
- **Cuándo no:** nunca después de un mensaje, una llamada, algo que fue a Instinct, un texto compartido o un error, ni mientras suena una alarma. Como máximo 3 veces seguidas; un toque en la pantalla o cerrar el panel lo corta.
- **La píldora lo muestra** con un estado propio («Te sigo escuchando…»); tocarla lo cancela.
- **Seguimientos con contexto** (2 minutos, en memoria): después del clima, «¿y mañana?», «¿y el finde?», «¿y en Rosario?»; después de la agenda, «¿y mañana?», «¿y el lunes?»; después de una alarma, un timer o un modo temporal, «mejor a las 8» o «que sean veinte» (la corrección por voz de siempre, con confirmación); después de una lista, «agregá también café». Sin un contexto válido, la frase sigue el camino de siempre.
- **Centro de salud:** «Seguimientos escuchados» y «Seguimientos usados», sin textos.

## Insto aprende de lo que resolvió la IA

- **Chip «¿La próxima vez lo hago sin IA?»** en la tarjeta de resultado cuando el pedido pasó por Decisions, la extracción de Gemini o Groq y terminó en *Hecho* o *Se lo pasé a la app*. Tocarlo guarda la frase en Frases aprendidas: generalizada si tiene una duración, una hora o un porcentaje que se pueda generalizar, o exacta si no.
- **Nunca se ofrece** para mensajes, llamadas, archivos, citas, borrados, rutinas, Instinct, textos compartidos, cadenas ni correcciones, ni si la frase ya significa otra acción.
- **No insiste:** si lo ignorás dos veces para la misma frase, o lo mantenés apretado («No preguntar por esto»), no vuelve a aparecer.
- **Reglas en prueba que se activan:** cuando una regla cumple el criterio de [LOCAL-INTENTS](../LOCAL-INTENTS.md#reglas-en-prueba) (5 coincidencias de 3 días distintos, ninguna diferencia), el Centro de salud muestra **Activar**. Activada, se resuelve en el teléfono; queda guardada y va en la copia de seguridad («Reglas activadas»). **Desactivar** la devuelve a prueba. Nada se activa solo, y una regla con alguna diferencia nunca ofrece Activar.
- **Centro de salud:** «Frases aprendidas desde la IA» y «Reglas activadas», sin textos.

## Contactos con apodo y memoria de la elección

- **Insto recuerda a quién elegiste:** si «Juan» tenía varias opciones y elegiste a Juan Pérez, la próxima vez lo usa directo, pero la confirmación (llamada o WhatsApp) siempre muestra el nombre completo y el número, y ofrece **«Otro Juan»**. Elegir otro reemplaza el recuerdo.
- **Apodos:** «guardá a Juan Pérez como el contador», «mamá es María López». Después, «llamá a mamá» o «mandale a la Colo que llego tarde». Un apodo gana sobre la búsqueda en la agenda. Se ven y se olvidan en **Ajustes → Contactos**.
- **Nunca un número viejo:** se guardan el identificador del contacto y el número, como lo tiene la agenda (las llamadas siguen marcando ese) y en formato internacional para WhatsApp (con el 9 de Argentina). Antes de usarlos se comparan con la agenda: si el contacto se borró o el número cambió, se descarta con un aviso y se busca como siempre.
- **Siempre con la confirmación de siempre.** Ni un mensaje ni una llamada se hacen sin confirmar. Un recuerdo usado para llamar ahora muestra «¿Llamo a Juan Pérez (número)?» antes de abrir el marcador.
- **Copia de seguridad:** «Apodos y contactos elegidos». Al restaurar se revisa cada uno contra la agenda de este teléfono; lo que no coincide no se restaura y se avisa.
- **Centro de salud:** «Contactos por apodo o elección recordada» y «Apodos o elecciones descartados por un cambio en la agenda», sin textos.

## Buscador en Ajustes

- **Buscador arriba de Ajustes** con un índice declarado en un solo lugar (`SettingsIndex`): cada sección y cada ajuste tienen su título y palabras clave. Ignora tildes y mayúsculas y encuentra partes de palabras.
- **Los resultados** muestran el ajuste y su sección. Tocar uno abre la sección, la lleva a la vista y la marca un momento (sin animación con «reducir movimiento»); la fila dice qué ajuste buscaste.
- **Por voz, en el teléfono:** «abrí los ajustes del clima», «ajustes de Instinct», «configurá los lugares» abren Insto en esa sección. Si no coincide con ninguna, se abre Ajustes con la búsqueda escrita. Lo que hoy abre los ajustes de Android sigue igual.
- Una prueba JVM verifica que todas las secciones de Ajustes tengan su entrada en el índice.
- **Centro de salud:** «Ajustes abiertos por voz», sin textos.

## Interno

- MainViewModel dividido en controladores, sin cambios de comportamiento. Las funciones nuevas viven en controladores propios (`NotesPanel`, `FollowUpListening`, `AiLearnOffers`, `ContactMemoryPanel`).

# Insto 1.39.0

## Pedidos encadenados

- **Dos o tres órdenes en un solo pedido, resueltas en el teléfono:** «Poné una alarma a las 7 de la mañana y activá No molestar por una hora», «Prendé la linterna y después poné un timer de diez minutos», «Subí el volumen, luego pasá a la siguiente canción». Conectores: «y», «y después», «y también», «y además», «después» y «luego», con o sin coma. Lo hace `CompoundRequestParser`, sin modelo.
- **Es una cadena solo si cada parte, sola, es una orden local** (`PhoneCommandParser`, `LocalIntentRegistry` o una frase aprendida exacta) y pasa `RequestSafetyPolicy` y `SemanticCommandGuard`. Si una parte no se entiende, es ambigua («a las 7» sin mañana o tarde), pide un dato o va a Instinct, el pedido entero sigue el camino de siempre. El texto completo pasa antes por las mismas reglas: con negaciones, condiciones, hipótesis o preguntas no se divide.
- **Solo se corta donde después del conector viene un verbo de orden:** «las 8 y media», «cuarenta y cinco minutos», «hora y cuarto», «lunes y miércoles», «Simon y Garfunkel» y lo que está entre comillas no se tocan.
- **Lo que nunca va en una cadena:** llamadas, mensajes, archivos, borrar eventos, rutinas, importaciones, Instinct, accesos directos, el cronómetro, «otra vez» y las correcciones por voz.
- **Se ejecuta en orden** con `WorkflowRunner`, con la reserva, la lectura previa, el registro anticipado, el verificador y la fila del historial de cada paso. Si ningún paso pediría confirmación, se hace directo; si alguno la pediría (un modo temporal, un evento, una alarma sin fecha para una hora ya pasada), se pide **una sola** confirmación con la lista: «¿Hago esto? Alarma 7:00 · No molestar 1 h». Si un paso falla, los siguientes no se hacen.
- **Una sola tarjeta:** «Alarma 7:00 ✓ · No molestar 1 h ✓». *Deshacer* revierte en orden inverso lo que se puede revertir y dice lo que no («No se pudo revertir: …»).
- **Historial:** cada paso es una ejecución del diario vinculada a la primera (columna `parent`); su identificador de mensaje guarda la cadena y la posición. «Otra vez» repite la cadena entera, siempre con confirmación, solo si todos sus pasos están en el historial, terminaron bien y se pueden repetir. Las frases aprendidas y «Lo que no entendí» nunca aprenden ni guardan una cadena.
- **Centro de salud:** «Pedidos encadenados resueltos en el teléfono», sin textos.

## Respuestas habladas

- **Ajuste nuevo en Voz e IA → Respuestas y sugerencias: «Leer respuestas en voz alta»**, con *Nunca*, *Con auriculares o bloqueado* (por defecto) y *Siempre*.
- **Qué lee:** el clima, la agenda, las listas de alarmas y recordatorios, la batería, el resumen del día y los resultados cortos de una acción. **Nunca** el contenido de un mensaje, las notificaciones de otras apps, un texto compartido ni lo que va a Instinct.
- **Texto pensado para el oído:** las horas en palabras («a las siete y media»), sin símbolos ni emojis, «grados» y «por ciento» dichos, y unas tres oraciones como máximo (el resumen del día, algo más).
- **Cuándo se calla:** al empezar a grabar, con un pedido nuevo, al cerrar el panel o al tocar la tarjeta. Nunca habla mientras el micrófono escucha ni mientras suena una alarma. En silencio o No molestar, solo por auriculares.
- **Cómo suena:** la voz local en español si está instalada; si no, la voz por defecto. Foco de audio transitorio que baja el volumen de lo que suena, y el motor de voz se libera al terminar. `AnswerSpeech` reemplaza a `HealthSpeech`: el Centro de salud lee su respuesta como antes.
- **Centro de salud:** «Respuestas leídas» y «Voz no disponible», sin textos.

## Recordatorios por lugar

- **«Recordame sacar la ropa cuando llegue a casa»**, «… cuando salga del trabajo», «… cuando esté en casa». Se combinan con las otras condiciones usando «y», hasta tres. Son solo de la persona: la condición `PLACE` no existe para las reglas de Instinct.
- **El wifi primero.** En **Ajustes → Lugares**, «Usar el wifi de casa» (o del trabajo) guarda el nombre de la red conectada. Llegar es conectarse; irse es pasar más de 3 minutos sin esa red (un corte corto no cuenta). Android pide el permiso de ubicación para leer el nombre del wifi: se explica antes de pedirlo, y se avisa si la ubicación del teléfono está apagada. Insto no guarda ni envía la ubicación.
- **Sin wifi:** una alerta de proximidad de Android (`LocationManager.addProximityAlert`, radio de 150 m, sin Play Services) sobre la dirección guardada, geocodificada una vez y cacheada hasta que la dirección cambie. Necesita la ubicación «todo el tiempo», que se activa desde Ajustes → Lugares. Sin ella el recordatorio no se guarda y se sugiere usar el wifi. Las alertas se quitan cuando no queda ningún recordatorio por lugar.
- **La confirmación dice cómo se va a saber:** «Te aviso «sacar la ropa» la próxima vez que llegues a casa (wifi de casa).» Ajustes → Recordatorios y «¿qué recordatorios tengo?» muestran la condición.
- **Copia de seguridad:** los lugares llevan el wifi de cada uno y la fuente elegida. Al restaurar, un recordatorio sin el permiso que necesita queda en pausa con el motivo.

## «¿Cómo viene el día?»

- **Frases:** «¿cómo viene el día?», «resumen del día», «¿qué me espera hoy?», «¿cómo viene mañana?», «resumen de mañana». «¿Qué tengo hoy?» sigue siendo la consulta de la agenda.
- **Una tarjeta, sin IA**, con lo que el teléfono ya sabe y sin las secciones vacías: el clima del SMN (si tarda más de 2 s, la tarjeta aparece sin él y se completa cuando llega), la agenda (hasta 5 eventos y después «y N más»), la próxima alarma de las próximas 24 horas, los temporizadores y el modo temporal que dejó Insto, y los recordatorios activos.
- **Después de las 18**, «hoy» muestra lo que queda del día y una línea con lo primero de mañana. Cada sección se toca: el pronóstico, el evento, el calendario, las alarmas, los temporizadores o los recordatorios.
- Sin permiso de calendario dice «Sin acceso al calendario». Con «Leer respuestas en voz alta» se lee como un resumen natural.

## Sugerencias según tus hábitos

- **Hasta 3 atajos al abrir el panel, calculados en el teléfono** con el historial de los últimos 28 días: acciones que terminaron en *Hecho* o *Se lo pasé a la app*, repetidas en al menos 3 días distintos a ±60 minutos de la hora actual, separando días hábiles y fines de semana. Los pedidos equivalentes cuentan juntos (la misma alarma o el mismo temporizador; volumen y brillo a ±10).
- **Nunca sugiere** llamadas, mensajes, archivos, borrados, rutinas, nada de Instinct, ni algo cuya última ejecución terminó en *No se pudo*. Tampoco una alarma que ya está puesta a esa hora ni un modo temporal que ya está activo.
- **Según el momento:** con un evento que empieza en menos de 30 minutos, «No molestar hasta las HH:MM» (el fin del evento); a la mañana, si es costumbre, «¿Cómo viene el día?».
- **Van primero, con un tono propio**, antes de los atajos de siempre. Tocar muestra la tarjeta de confirmación: nunca se ejecutan solas («¿Cómo viene el día?» es una consulta y se responde). Mantener apretado ofrece «No sugerir esto».
- **Ajuste «Sugerencias según tus hábitos»**, activado por defecto, con «Volver a sugerir todo». Nada sale a la red, a la bitácora ni a las copias, salvo la lista de «No sugerir». No demora la apertura del panel, respeta «reducir movimiento» y se recalcula cada 15 minutos como máximo.
- El historial del panel en el diario se conserva 28 días (antes 7), con el mismo tope de filas, para que las sugerencias tengan cuatro semanas. «Borrar historial» lo borra todo igual que antes.
- **Centro de salud:** «Sugerencias mostradas» y «Sugerencias usadas», sin textos.

# Insto 1.38.0


- Los acuses de ejecución del buzón quedan pendientes en el diario hasta que la bitácora confirma el evento. Se correlacionan por el UUID de la orden.
- El router registra el resultado de la interpretación y el Centro de salud distingue los rechazos semánticos, las fallas técnicas y la publicación en la bitácora.

## Menos pedidos a la IA, medidos con el uso real

- **La medición dice lo que pasa de verdad.** `IntentCoverageTest` separa lo resuelto en el teléfono, lo rechazado bien en el teléfono, el borrador incompleto y lo que **necesitó IA**, y lista estos últimos. En el corpus: 11 de 160 pedidos (6,88 %), no el 22 % que sugería el viejo «77 % local». Ver [métricas](../metrics/intents-baseline.md).
- **«Guardar lo que resolvió la IA»**, en Frases aprendidas junto a «Lo que no entendí» y apagado por defecto: guarda en el teléfono, 7 días y hasta 100 entradas, los pedidos que pasaron por Decisions, la extracción o Groq y se ejecutaron bien, con la acción, la etapa y la latencia. **Exportar** los da en el formato del corpus (`{"group":"field",…}`). Mismo archivo, retención y deduplicación que «Lo que no entendí»; nada a la red, a la bitácora ni a las copias. Nunca guarda mensajes, llamadas, archivos, citas, textos compartidos ni lo que fue a Instinct.
- **Centro de salud:** cuántos pedidos de la semana necesitaron IA y qué porcentaje del total son, sin textos.
- **Reglas en prueba.** Cuatro familias cerradas («seguí contando el tiempo», «dejá de contar el tiempo», «pará lo que estoy escuchando», «prepará una foto con la cámara») entran en prueba: el pedido sigue yendo a la IA como hoy, sin llamadas nuevas, y la regla solo se compara con lo que hizo la IA. El Centro de salud muestra sus coincidencias y diferencias en **Reglas en prueba**. Se activan en una versión posterior, con 5 coincidencias de 3 días distintos y ninguna diferencia ([criterio](../LOCAL-INTENTS.md#reglas-en-prueba)).
- Lo ambiguo («dame luz», «avisame en diez minutos») y lo que necesita contexto (lugares, nombres propios, búsquedas libres) se queda en la IA a propósito.

## Duraciones habladas en local

- **«Media hora», «hora y media», «un cuarto de hora» se entienden en el teléfono.** `CommandDuration` lee, solas o combinadas con las cantidades de siempre: «media hora» (30 min), «una hora y media» o «hora y media» (1 h 30), «dos horas y media», «un cuarto de hora» (15 min), «tres cuartos de hora» (45 min), «una hora y cuarto», «un minuto y medio», «medio minuto», «una hora y veinte minutos». Antes terminaban en Decisions o Gemini.
- **Sirve en todos los lugares que piden una duración:** temporizadores («poné un temporizador de media hora», «timer de un cuarto de hora para fideos»), modos temporales («No molestar por una hora y media»), la duración de un evento, el borrador que pide el dato que falta, las frases aprendidas con duración («El fideo en media hora») y la corrección por voz («mejor media hora»).
- **«A las ocho y media» sigue siendo una hora del reloj:** sin unidad no hay duración, así que alarmas y eventos no cambian. Si sobra cualquier texto que no es parte de la duración, no se interpreta como tal.
- El borrador de calendario (`ConversationSession`) y el control semántico (`SemanticCommandGuard`) usan el mismo patrón: el control ya no confunde «una hora y media» con «una hora».

## Desbloquear y seguir

- **Con el teléfono bloqueado, el panel pide el desbloqueo y sigue solo.** Cuando un pedido ya interpretado se frena únicamente por el bloqueo (una acción que abre una pantalla, la consulta del calendario, abrir un evento, un acceso directo), el panel dice «Desbloqueá para seguir…», deja visible *Cancelar* y pide a Android que muestre el desbloqueo.
- **Al desbloquear se reanuda el mismo pedido**, sin volver a transcribir ni a llamar a Gemini o Groq, con las confirmaciones, permisos y comprobaciones de siempre: si necesitaba confirmación, se muestra después del desbloqueo.
- **Si se cancela o falla**, el pedido queda como antes (texto o audio retenido y el mensaje de error) y no se ejecuta nada.
- **Nunca un pedido viejo:** vive solo en memoria y se descarta a los 60 s, al cerrar el panel, con otro pedido o si cambia el intento de desbloqueo. Todo pasa por un único lugar, `UnlockThenResume`.
- **Propuestas de Instinct desde la notificación:** con el teléfono bloqueado y una acción que necesita la pantalla, *Confirmar* abre el panel, pide el desbloqueo y sigue con el flujo de la propuesta, con su confirmación. Si se cancela, la propuesta vuelve a su notificación. Los niveles de autonomía y lo que Instinct puede hacer bloqueado no cambian.
- **Centro de salud:** cuenta «Pedidos reanudados tras desbloquear» y «Desbloqueos cancelados», sin textos. En Android 7 (sin esta función del sistema) todo sigue como antes.

## «Otra vez» y «lo mismo que ayer»

- **Repetir por voz.** «Otra vez», «de nuevo», «repetilo», «repetí lo último», «lo mismo», «hacé lo mismo» (con «che», «dale», «bueno» o «a ver» adelante y «por favor» al final) repiten la última acción del panel que terminó en *Hecho* o *Se lo pasé a la app*, si fue hace menos de 12 horas. «Lo de ayer» o «lo mismo que ayer» buscan la de ayer más cercana a esta hora (±90 min); «lo mismo que anoche», la de anoche (de 18 a 4).
- **Solo frases completas, sin modelo:** las lee un analizador local (`ActionRepeatParser`). Si la frase trae algo más («otra vez la alarma pero a las 8», «no lo hagas otra vez») no es una repetición y sigue el camino de siempre, con `RequestSafetyPolicy`.
- **Siempre se muestra antes:** «Repetir: Alarma 7:00» con *Confirmar* y *Cancelar*. Una fecha que ya pasó no se mueve sola: se pide editarla. Si hay varias acciones de ayer que encajan, se ofrecen hasta tres para tocar (o elegir por voz, «la segunda»); nunca elige sola. La ejecución nueva queda en el diario vinculada a la original (columna `parent`, como la corrección).
- **Lo que nunca se repite:** llamadas, mensajes, archivos, borrado de eventos, órdenes de Instinct o lo que se le mandó, y lo que terminó en *No se pudo* o *No pude confirmarlo*: «Eso no lo repito; pedímelo de nuevo.» Si no hay nada que sirva: «No encuentro nada para repetir.» No va a Gemini, y «Lo que no entendí» no guarda estas frases.
- No es la corrección por voz («mejor a las 7:30»), que no cambia.

## Corregir la última acción con la voz

- **«No, mejor a las 7:30» corrige lo último que hizo el panel.** Durante 120 s después de una alarma, un temporizador, un volumen o brillo con valor, un modo temporal sin vencimiento absoluto o un evento de calendario, una frase corta cambia ese mismo comando: «mejor 7 y media», «que sea a las 8», «sumale diez minutos», «que sean quince», «sacale dos minutos», «un poco más», «más bajo», «al 20», «mejor por una hora», «pasalo a mañana». Lo interpreta un analizador local y determinista (`ActionCorrectionParser`), sin modelo; si no está seguro, no es una corrección y el pedido sigue el camino de siempre.
- **Qué no es una corrección:** un «no» solo, una negación («no la pongas»), una condición («si llueve»), una hipótesis, una pregunta, otra orden, un valor del tipo equivocado («que sean quince» con un volumen), el mismo valor o uno fuera de rango. Pasan por `RequestSafetyPolicy` como cualquier pedido.
- **Cuándo se olvida:** a los 120 s, al cancelar, al cerrar el panel a mano o con cualquier pedido nuevo que no sea una corrección. Vive solo en memoria.
- **La tarjeta dice el cambio:** «Alarma cambiada: 7:00 → 7:30», «Temporizador cambiado: 10 min → 15 min», «Volumen cambiado: 5 % → 8 %». Volumen, brillo y modo temporal se cambian en el lugar y *Deshacer* vuelve al valor de antes de la corrección (el brillo, con una reaplicación verificada). Android no deja borrar una alarma o un temporizador de forma verificable: la corrección crea uno nuevo y la tarjeta avisa «La de las 7:00 sigue: borrala desde el Reloj.»; el evento corregido se abre para revisarlo y guardarlo.
- **Historial:** la corrección es una ejecución nueva, vinculada a la original (columna `parent` del diario, versión 8).

## «Recordame … cuando …» por voz

- **Recordatorios por estado del teléfono, dictados en el panel:** «recordame sacar la ropa cuando desbloquee el teléfono», «avisame de llamar a Ana cuando me ponga los auriculares», «cuando me conecte al wifi recordame bajar las fotos», «avisame cuando la batería baje del 20». Condiciones: desbloquear, auriculares, cargador, wifi, internet, batería, fin o comienzo de un evento y «cuando sean las …», hasta tres unidas con «y». Analizador local; una condición que no entiende se pregunta con ejemplos y nunca se manda a Gemini. Las negaciones («no me recuerdes…») se rechazan.
- **Una vez o cada vez:** por defecto avisa la próxima vez y queda cumplido; «cada vez que…» repite. Dura 7 días o lo que se diga («durante 3 días», «por una semana», «por un mes»), con un máximo de 30.
- **Se confirma antes de guardar:** el panel muestra «Te aviso «sacar la ropa» la próxima vez que desbloquees el teléfono. Vence el sáb 12/12.» con *Guardar* y *Cancelar* (también por voz). Si falta un permiso (notificaciones, el acceso a notificaciones de Insto para leer el estado, alarmas exactas para la hora, calendario), lo dice y no ofrece guardar.
- **El aviso** es una notificación con *Hecho* y *Recordarme en 10 min*. Los recordatorios usan el motor de las reglas contextuales, con origen `USER` (las reglas guardadas antes no tienen origen y siguen siendo de Instinct), su propio tope de 12 y su propio identificador: nunca ocupan el lugar de una regla de Instinct. Funcionan con «Recibir órdenes» apagado y no pasan por la bitácora ni por «ver ejecuciones».
- **Administrarlos:** **Ajustes → Recordatorios** lista solo los de la persona, con su estado («esperando · vence sáb 12/12», «en pausa», «cumplido»), *Pausar*/*Reanudar* y *Eliminar*. Por voz: «¿qué recordatorios tengo?» y «borrá el recordatorio de la ropa». La pantalla de reglas de Instinct no cambia; Instinct solo ve cuántos hay y no puede verlos, cambiarlos ni borrarlos.
- **Copia de seguridad:** categoría nueva «Recordatorios». Al restaurar, uno al que le falta un permiso queda en pausa con el motivo.
- Los recordatorios a una hora («recordame mañana a las 9…», «en 20 minutos…») siguen como antes.

## «Lo que no entendí»

- **Opción nueva en Frases aprendidas, apagada por defecto:** «Guardar lo que no entendí». Guarda en el teléfono, durante 7 días y hasta 100 pedidos, el texto de lo que el panel no pudo resolver: un rechazo por no entenderlo, un pedido no admitido, una aclaración que se canceló o una propuesta del modelo que se descartó (con esa propuesta). Guarda el texto, la fecha y el motivo; dos formas de lo mismo («che, prendeme el coso» y «prendé el coso») son una sola entrada con la cuenta. Archivo local en `noBackupFilesDir`: no viaja por la red, ni a la bitácora de Instinct, ni en las copias de Android.
- **Qué nunca guarda:** rechazos de seguridad (negaciones, condiciones, hipótesis), textos compartidos o adjuntos, mensajes dictados, citas, ni lo que se mandó a Instinct (si se elige enviarlo, se borra).
- **La lista**, en Frases aprendidas y agrupada por día como el historial: *Enseñar* abre el editor de frases con el texto puesto (la misma validación de siempre) y al guardar sale de la lista; *Ignorar* la borra y no vuelve a guardar esa forma; *Borrar todo*; *Exportar* comparte un JSON con forma de corpus (`group`, `text`, motivo) para sumar casos a `IntentCoverageTest`, solo a donde la persona elija. Apagar la opción borra todo.
- **Indicador discreto** en la pantalla principal con 3 o más entradas nuevas («3 pedidos para revisar»), sin notificaciones. El **Centro de salud** muestra los totales de la semana por motivo, sin textos.

## Clima: pronóstico de hoy y de mañana, localidad configurable y fuente a la vista

- **Pronóstico de hoy y de mañana** (`WEATHER_FORECAST`, `today|tomorrow`, lugar opcional): «pronóstico de mañana», «¿qué tiempo hace hoy en Rosario, Santa Fe?», «¿cómo va a estar el tiempo mañana?», «¿va a llover mañana?». La tarjeta muestra «13–30 °C», «hoy, sáb 5/12 · {localidad}», el cielo y una fila por parte del día (hoy sin las ya terminadas), con «Hoy»/«Mañana» y «Actualizar». Solo valores publicados: si falta la mínima se muestra «máx. 30 °C»; un dato ausente nunca es cero. Alias nuevos «Pronóstico de hoy» y «Pronóstico de mañana», con la validación de duplicados. No lo activan «mañana a las 8 poneme una alarma» ni «lluvia de ideas».
- **Tres fuentes, siempre nombradas:** `ws1` del SMN (ahora lee `temp_min`, `temp_max`, temperatura, cielo, lluvia, viento y humedad por franja; estructura no verificada, tolera ausencias), el modelo numérico del SMN `pron5d` («Modelo del SMN (puede diferir del pronóstico oficial)», formato verificado el 05/12/2026, parser puro con topes de 128 KB/768 KB, caché de 30 minutos en memoria, estación más cercana del catálogo) y Open-Meteo diario. `ws1` y `pron5d` se piden en paralelo; `ws1` tiene preferencia si llega en 2,5 s, si no se cancela. Límite total de 6 s; con el enfriamiento de `ws1` activo, ni se intenta.
- **La localidad habitual se configura:** **Ajustes → SMN y clima → Localidad habitual** (campo, Guardar, «Volver a Capital Federal» y selector de modo) o por voz: «guardá Córdoba, Córdoba como localidad habitual del clima». Capital Federal es solo el valor inicial: se quitó su camino especial y todos los lugares (habitual, teléfono, nombrado, Viaje) usan las mismas fuentes, respaldo y textos. Las condiciones de Instinct («si llueve», «si hace más de N grados») usan la localidad guardada.
- **Open-Meteo con las coordenadas del lugar** también para el respaldo de temperatura y lluvia (las del teléfono en Adaptativo y Viaje). La privacidad de las coordenadas dejó de ser un requisito de esta función; al SMN no se le envían.
- **Centro de salud → Fuentes del clima:** el último resultado (consulta, fuente y error de la preferida) y cuántas veces respondió cada fuente (SMN, Modelo del SMN, Open-Meteo, dato guardado, ninguna). Sin llamadas extra a la red.
- Los avisos de alcance de temperatura y lluvia con «mañana» ahora remiten al pronóstico en lugar de contradecirlo.

## Resiliencia de la interpretación remota

- Groq mantiene `openai/gpt-oss-20b` con razonamiento bajo. El verificador pide un único booleano con JSON Schema estricto y un máximo de 192 tokens de finalización. Se excluye el razonamiento de la respuesta con `include_reasoning: false`. Groq documenta que GPT-OSS no admite `reasoning_format: hidden`. La extracción conserva JSON Object Mode y su presupuesto de 2.560 tokens. El contrato incluye campos todavía ausentes en borradores y categorías del registro local. Migrarlos a un esquema estricto requeriría adaptar el contrato y medir los resultados con el corpus real. [Razonamiento en Groq](https://console.groq.com/docs/reasoning) · [Structured Outputs](https://console.groq.com/docs/structured-outputs)
- La verificación y la extracción de Groq comparten el circuito por modelo y credencial. Dos fallos transitorios suspenden los pedidos por 30 s. Una cuota usa `Retry-After` o 60 s. Un modelo no disponible pausa 60 s y un rechazo de credenciales pausa 5 min. Cambiar la clave abre una nueva entrada del circuito. Al vencer la pausa se admite una sola solicitud de prueba. Una cancelación libera la prueba y una falla en esa prueba vuelve a suspender los pedidos.
- Si Decisions aprueba la seguridad pero Groq falla al verificar, el router recurre a la extracción estructurada de Gemini. Usa la propuesta anticipada si ya existe y exige que coincida con la categoría y conserve pasos y parámetros. Los planes pasan por el guard semántico y la confirmación. Una negativa de Groq descarta la propuesta. Si Decisions o la extracción primaria fallan, Groq sigue disponible como respaldo.
- El Groq compartido empieza a extraer cuando se necesita. También se eliminó el reenvío de una extracción anticipada que ya falló durante el mismo turno. Se mantienen los topes de 1,5 s para verificar, 4 s para Decisions, 6 s para el fallback y 12 s para el recorrido remoto. El transporte reserva 50 ms dentro del plazo de etapa para clasificar su propio timeout y cancelar la llamada. La conexión HTTP se limita al presupuesto del transporte y a un máximo de 5 s.
- Salud distingue errores de DNS, conexión, TLS, HTTP, generación, credenciales, cuota, modelo y contrato. Las cancelaciones no cuentan como fallas de proveedor. El historial agrupa las observaciones técnicas con una referencia aleatoria por interpretación. El informe conserva los totales históricos, distingue los contadores clasificados del PR #135 y registra verificación y extracción de Groq en filas nuevas. Los totales con distintos períodos no se usan para calcular tasas.
- **Centro de salud → Probar servicios de IA** comprueba Decisions, extracción estructurada de Gemini, verificación de Groq y el recorrido de fallback. Envía una frase fija, comprueba que la interpretación sea un temporizador de diez minutos y muestra la latencia y el siguiente paso ante un error. La prueba del fallback simula la falla de Decisions y hace la extracción real de Groq. Las pruebas se hacen a demanda y solo interpretan la frase.

La verificación local completó `assembleDebug` y `lintDebug` y aprobó 1.126 pruebas JVM bloqueantes, 39 de Apps Script y 10 del relé. Se omitió la evaluación opcional con proveedores reales. La suite informativa ejecutó 545 pruebas y reprodujo exactamente las 19 fallas registradas por el PR #135. [Ejecución de referencia](https://github.com/ravacholin/Insto/actions/runs/46773268652/job/143096390877)

En un teléfono físico queda comprobar una corrida con las claves reales y medir latencia, calidad y truncamientos del verificador, así como los percentiles por tipo de conexión. También conviene verificar la vista previa, cancelar antes de confirmar y contrastar el historial y el JSON exportado al probar una red interrumpida.

## Robustez del asistente

- Deshacer espera la confirmación de Android y usa un reloj monotónico. Toma el valor aplicado de la lectura que verificó el comando y comprueba que siga vigente antes de restaurarlo.
- El editor conserva los parámetros sin cambios, incluida la precisión de eventos y duraciones. Los modos con vencimiento absoluto ofrecen fecha y hora de restauración.
- Rutinas y accesos rápidos se guardan juntos con identidad persistente. Se conservan los archivos legados para la migración. Las marcas ambiguas permiten desfijar sin borrar la rutina.
- La comprobación de efectos despachados continúa si se cierra el panel. Las alarmas, temporizadores y eventos del panel se anotan antes de enviarlos a Android. Si el proceso se interrumpe y no hay confirmación, el historial los muestra como inciertos.
- Las operaciones sobre un mismo ajuste se coordinan dentro del proceso. El Centro de salud suma latencia de apertura, micrófono, interpretación, despacho y verificación, y recuentos de llamadas IA por pedido medido.
- Groq Whisper sigue siendo el transcriptor principal y el reconocimiento local queda como respaldo configurable.
- CI verifica compilación, lint y una selección de recorridos críticos. El APK se publica después de completar el conjunto bloqueante.

## Panel: verificación asíncrona, Deshacer fiel y destino estable

- **La comprobación ya no bloquea el panel.** La acción se despacha primero; si Android informa el cambio después (linterna, música, timbre, No molestar), la tarjeta dice discretamente «Comprobando…» y se completa cuando llega el aviso del sistema (callback de la linterna y de la sesión multimedia, broadcasts de timbre y No molestar), con un tope por tipo de acción (1,5 s; 2,5 s la música). Nada se vuelve a ejecutar porque la comprobación tarde. Se mantienen «Hecho», «Se lo pasé a la app», «No se pudo» y «No pude confirmarlo». El mismo mecanismo sirve a las órdenes de Instinct y al deshacer: se eliminó la espera con `Thread.sleep` del verificador.
- **Una comprobación o un Deshacer tardíos no tocan un pedido nuevo:** solo reemplazan su propia tarjeta (identificador por acción) y solo si el pedido sigue siendo el mismo.
- **Deshacer restaura el estado observado, no uno supuesto.** La linterna se deshace al estado que informó la cámara antes de la orden; si no se conocía, no hay Deshacer; si ya estaba como se pidió (o el volumen, el timbre o No molestar no cambiaron), tampoco; si se cambió a mano después, no se toca.
- **La elección de Instinct no se mueve bajo el dedo.** Mostrada antes de que Gemini termine, reserva un espacio fijo debajo de los botones: «Revisando…», «No es una orden del teléfono.» o la acción del teléfono que Gemini encontró, ofrecida como una opción más («Hacerlo en el teléfono: …»). Nunca se ejecuta sola; tocarla equivale a «Confirmar» (con las confirmaciones, permisos y comprobaciones de cada comando). Elegir Instinct la descarta. Un solo resultado aceptado por pedido; se corrigió el orden de arranque de la interpretación (número de operación y arranque perezoso). Negaciones, hipótesis, cancelaciones, rechazos de seguridad y pedidos pendientes siguen su tratamiento propio.

## Tarjetas de respuesta con acciones

- **Clima:** «Actualizar» (la misma consulta; el servicio del SMN reutiliza lo vigente, no duplica descargas) y la otra lectura: «¿Llueve?» desde la temperatura y «Temperatura» desde la lluvia. El pronóstico ofrece el otro día («Hoy» o «Mañana») para el mismo lugar.
- **Agenda de un día:** «Día anterior», «Día siguiente» y «Agregar evento» con la fecha puesta (el calendario lo abre para revisar; nunca en un horario pasado). Tocar un evento lo abre por su identificador real. Otras consultas: «Abrir calendario».
- **Omniremote:** tras una orden, en la tarjeta de resultado, lo opuesto a lo pedido y «Silenciar» solo si el dispositivo declara esos controles (metadatos en caché; no se llama al equipo ni se inventa su estado), y «Controles» en la app.
- Todas son comandos tipados, sin IA, y pasan por las validaciones, permisos y confirmaciones de siempre. Abrir otra app nunca figura como verificado.

## Acciones recientes y accesos rápidos

- **«Acciones recientes»**, discreto en el panel y en la pantalla principal. **Desde la pantalla principal abre el panel en silencio:** sin micrófono, sin pedir permiso de audio, sin el diálogo de Gemini y sin preparar la red; el micrófono se activa con un toque (y entonces el historial se cierra). Vale también al volver a tocarlo con el panel abierto (una escucha vacía se detiene; una grabación o un borrador se conservan), al rotar y al volver de segundo plano. Antes, el panel empezaba a escuchar y eso deshabilitaba «Repetir».
- **Un solo criterio para habilitar:** los botones del historial usan la misma regla que la ejecución del ViewModel y muestran el motivo cuando no se puede («Hay un audio guardado…», «Hay un pedido esperando tu confirmación…»). Dos toques rápidos ejecutan una sola vez.
- **Superficie de uso diario:** accesos rápidos en una cuadrícula con el ícono de cada tipo de acción (pulsación larga: Desfijar); historial por día («Hoy», «Ayer», «lunes 30/11»); un botón principal por línea y un menú con Editar y ejecutar, Fijar, Desfijar, Ver ejecuciones y Eliminar. Los estados se distinguen con marca y texto: Hecho, Se lo pasé a la app, No se pudo, No pude confirmarlo.
- **Repetir, Reintentar, Revisar y Editar** son cosas distintas: *Repetir* vuelve a ejecutar; *Reintentar* aparece en una que falló; *Revisar*, en una cuyo resultado no se pudo comprobar, lee el estado actual del teléfono (si ya está así, lo dice y no hace nada; si no, la ofrece con «Confirmar») y nunca la ejecuta sola; *Editar* es lo único posible cuando la fecha ya pasó.
- **Editar y ejecutar** cambia los parámetros del comando guardado sin texto ni IA: duración del temporizador; hora, fecha y etiqueta de la alarma; volumen y brillo; duración (y volumen) de un modo temporal; título, fecha, hora y duración de un evento; y los parámetros que declara cada capacidad de Omniremote. Se valida como un comando guardado y corre como una ejecución nueva; la anterior queda como estaba.
- **Repeticiones agrupadas:** comandos idénticos en su estructura y parámetros (no solo en la descripción) se muestran una vez, con cuántas veces y la última hora; cada ejecución sigue en el diario y se puede listar o eliminar.
- **Sugerencias:** una acción fijable usada 3 o más veces en la semana se ofrece para fijar (frecuencia ponderada por recencia, calculada en el teléfono). Nunca se fija sola.
- **Repetir** usa el comando estructurado guardado, sin audio, transcripción, Decisions, extracción ni verificación semántica, y con las validaciones, permisos y confirmaciones de siempre. Un temporizador de 12 min es uno nuevo de 12 min. Alarmas, eventos y modos con hora fija se muestran para revisar con «Confirmar» (también las alarmas que se repiten o no tienen fecha: pueden estar ya puestas) y, al confirmar, **se vuelve a validar la fecha**. Se compara **fecha y hora** en la zona del dispositivo: una alarma de hoy a las 07:30 está vencida a las 08:00. Lo vencido no se mueve a otro día.
- **El historial no depende de la tarjeta:** cada ejecución tiene su identidad desde que corre y su fila se escribe enseguida, aunque el panel se cierre o empiece otro pedido durante la comprobación (queda «No pude confirmarlo» hasta que la comprobación independiente la actualiza). Nada se repite al cerrar. «Borrar historial» no deja que una escritura pendiente vuelva a traer lo borrado.
- **Accesos rápidos:** fijar una acción que ya existe como rutina conserva esa rutina. Desfijar puede quitar la rutina que creó el propio fijado si conserva su identidad y sus comandos. Los accesos viajan con las rutinas en el backup.
- **Privacidad:** se guarda en el diario de ejecuciones (filas «panel», sin segunda base), solo para comandos que vale la pena repetir: nada de mensajes, llamadas, contactos, archivos, notificaciones ni texto compartido; nunca audio, capturas ni conversaciones. Retención del diario (7 días) y «Borrar historial». «ver ejecuciones» de Instinct no las lista.
- No se guardan los pasos de un plan ni las propuestas de Instinct (ya están en el diario).

## Operaciones anticipadas adaptativas

- Insto mide la transcripción anticipada, la interpretación mientras ofrece Instinct, la extracción junto con la verificación de Groq y la extracción anticipada del respaldo: iniciadas, aprovechadas, ofrecidas, sin usar, descartadas, llamadas externas, cancelaciones antes y después de llamar, espera, tiempo ahorrado, errores y cuota. Cancelar no se cuenta como gratis.
- **Una acción del teléfono ofrecida no es una interpretación aprovechada:** cuenta solo si se elige; ofrecida y dejada cuenta como «sin usar». La llamada se cuenta solo si se llegó a un proveedor (Decisions, extracción o respaldo), y cada operación termina con exactamente un resultado, también si se cancela antes de empezar o falla.
- Con al menos 12 muestras de las últimas 30, reduce las que casi no se aprovechan y ahorran poco (las que ahorran ≥ 150 ms esperados por pedido se mantienen), o de inmediato tras dos rechazos por cuota. Reducida, prueba una de cada cinco veces (ninguna durante 30 min tras una cuota) y vuelve cuando su aprovechamiento supera el umbral superior. Umbrales distintos para apagar y encender, y 6 muestras de permanencia, para no oscilar. Sin evidencia suficiente, todo sigue como hoy.
- **La política nunca cambia lo que Insto reconoce.** Solo puede reducir operaciones cuya falta cambia *cuándo* se hace algo, no *qué* resultado da: sin ellas, la misma transcripción o extracción corre cuando hace falta (no cambian Groq Whisper como transcriptor principal, Vosk como respaldo local —nunca en paralelo—, Decisions ni la verificación de Groq). **La interpretación mientras se ofrece Instinct se mide pero no se reduce nunca:** saltearla hacía que la misma frase fuera una acción del teléfono una vez y solo «enviar a Instinct» otra. Un archivo anterior que la tenía reducida se ignora para ella.
- **Estadísticas sin disco en el camino crítico:** el archivo se lee en segundo plano al crear la política (mientras tanto, se decide como hoy y las muestras se guardan en memoria), y las escrituras se agrupan (2 s), son atómicas y llevan versión, así una instantánea vieja no pisa una nueva. Un archivo dañado se aparta como `.damaged` y se empieza de cero.
- Centro de salud → «Operaciones anticipadas»: estado y evidencia de cada una. Archivo `speculation-policy.json`, fuera de los backups (ahora clasificado en el inventario). **No se midió todavía en un teléfono cuánto se ahorra.**

## Verificación: lectura final y Deshacer

- Cuando vence el tope de una comprobación, una última lectura del estado real decide antes de quedar en «No pude confirmarlo». Si Android no deja registrar el aviso (callback o broadcast), se lee cada 250 ms hasta el tope en lugar de rendirse. Nunca se ejecuta la acción de nuevo para comprobarla.
- Una sola lectura previa sirve para el estado original, la comparación, la comprobación y Deshacer cuando son el mismo dato (volumen, timbre, No molestar, linterna).
- Deshacer usa la misma espera suspendible que el panel y corre fuera del panel: su fila del diario termina aunque se cierre; solo reemplaza su propia tarjeta en el mismo pedido.

## Menos espera antes de Instinct

- **La elección de Instinct aparece sin esperar a Gemini.** Para un pedido de voz general (una pregunta como «¿Cómo abro Spotify?», una consulta explícita o un saludo) que el teléfono no reconoce y que hoy consulta a Decisions, la tarjeta «Enviar texto / Enviar audio / Editar» sale apenas termina la transcripción. Son los pedidos que hoy terminan en Instinct cuando ningún proveedor encuentra una acción del teléfono. Las órdenes del teléfono que no son pedidos generales («Che, bajá el volumen») siguen esperando a Gemini, como hoy. Tampoco cambian las frases aprendidas, los rechazos de seguridad, el texto de referencia, ni las preguntas que ya van a Instinct sin consultar a Decisions. Gemini sigue interpretando en segundo plano y la tarjeta lo dice en una línea discreta («Revisando si es una orden del teléfono…»); los botones funcionan desde el primer momento.
  - Tocar cualquiera de los tres antes de que Gemini termine lo cancela y sigue como hasta ahora. Nada se manda a Instinct sin tocar un botón.
  - Si Gemini termina primero: una consulta, una aclaración, un rechazo o una falla dejan la tarjeta como está (se borra la línea de revisión); una acción del teléfono se ofrece en el espacio reservado debajo de los botones, sin reemplazar la tarjeta, y solo corre si la tocás (ver «Panel: verificación asíncrona, Deshacer fiel y destino estable»).
  - Cerrar el panel, Editar, volver a grabar o escribir un pedido nuevo cancelan la interpretación; una respuesta tardía de otro pedido se ignora.
  - Centro de salud: elecciones mostradas antes de Gemini, enviadas antes de que terminara (Gemini cancelado), con una acción del teléfono ofrecida y acciones del teléfono elegidas desde la tarjeta.
- **Verificación de Groq y extracción en paralelo.** Cuando Decisions pide verificar una elección que necesita extracción (las de parámetros, abrir una app o Spotify), la extracción de Gemini arranca junto con la confirmación de Groq, dentro del mismo plazo de 12 s, en vez de después. Si Groq no confirma, la extracción se cancela y no se usa nada de ella: mismo mensaje que antes. Si confirma, el resultado es el mismo y sale como plan a confirmar. Las acciones fijas, «instinct» y «unsupported» no cambian. Nuevo contador: extracciones descartadas porque Groq no confirmó (lo que se gasta de más).
- Las etapas de Decisions y extracción de los pedidos que muestran la tarjeta antes ya no entran en la latencia de voz del Centro de salud: ahí cuenta lo que tardó en aparecer la tarjeta. No se midió en un teléfono cuánto se gana en ninguno de los dos cambios.

## Latido del timbre

- **Insto se da cuenta cuando el timbre deja de llegar** (ntfy dormido por el ahorro de batería), sin cambiar el Apps Script: si un sondeo que no vino del timbre (respaldo, abrir Insto, notificación) encuentra una orden de más de 3 minutos y ningún timbre llegó después de publicarla, cuenta un «timbre perdido». Órdenes a menos de 5 s entre sí cuentan como un solo timbre.
- Con **2 perdidos seguidos**, o sin ningún timbre en **3 días** mientras llegaron órdenes sin timbre, el timbre queda **mudo**: tarjeta en la pantalla principal y fila en el Centro de salud con «Sin restricciones de batería» (la página de batería de ntfy, o la lista de optimización) y «Reconectar timbre» (registro de nuevo y aviso al script). Además, una notificación local silenciosa, como mucho una cada 24 h, que se retira sola cuando vuelve a sonar. Nunca por WhatsApp.
- Cualquier timbre que llegue (también «Probar timbre») pone el contador en cero. Con el timbre mudo, abrir el panel vuelve a sondear el buzón.
- El estado sigue en `instinct-doorbell-state.json`, fuera de los backups; los archivos anteriores se leen como «nada perdido». El detalle del timbre muestra los perdidos seguidos y en total. [Diseño](../architecture/instinct-push-reliability.md#13-latido-del-timbre).
- `scripts/test-phone-core.py` vuelve a compilar: suma `ProviderCircuit` y los archivos de la transcripción de respaldo, y deja para Gradle las dos pruebas que usan clases de Android.

## Estados legibles del panel

- **Una sola fase a la vista:** el panel flotante dice qué está haciendo con una de ocho fases (escuchando, grabando, transcribiendo, pensando, ejecutando, esperando tu confirmación, listo, error), con lo que informa cada paso debajo. Es solo cómo se muestra: el pipeline no cambia. El orbe de la pantalla principal usa las mismas fases para escuchar, grabar y enviar.
- **Cada fase tiene su marca** en blanco y negro (aro que respira, líneas que se completan, punto que gira, segmento que recorre, círculo que espera, tilde, cruz); el rojo Signal queda solo para grabar y para el error. Con las animaciones del sistema desactivadas, la marca queda quieta y la fase se lee en texto. Todo el movimiento es de dibujo: no cambia la accesibilidad ni la pantalla que se captura.
- **Háptica:** un toque corto al empezar a escuchar, doble al terminar bien y largo en un error, una sola vez por cambio y con el ajuste de vibración táctil del sistema. Reemplaza los toques al grabar, al enviar y en cada error.
- **TalkBack** anuncia cada cambio de fase una vez, de forma cortés (el error ya no interrumpe); el resultado o el error se leen junto con la fase.

## Una sola tarjeta de resultado, con Deshacer

- **Cada acción del panel termina en la misma tarjeta**, de altura fija: el estado, una línea de qué pasó, el motivo si falló y un botón («Cerrar», o «Reintentar» si se puede). El título sale de lo que se comprobó: «Hecho» (verificado), «Se lo pasé a la app» (entregado a otra app: nunca figura como hecho), «No pude confirmarlo» y «No se pudo». Para eso el panel lee el estado antes y después con el mismo verificador que las órdenes de Instinct.
- **Deshacer durante 6 s**, solo si el cambio se verificó y es reversible: volumen, timbre y silencio, No molestar, linterna, modos temporales y eventos de calendario creados por Insto. Nunca para mensajes, llamadas ni apps abiertas (no aparece el botón). Cada deshacer queda en el diario de ejecuciones antes de tocar nada, se vuelve a comprobar con el mismo verificador y no se informa a Instinct; si un cierre inesperado lo interrumpe, queda como «incierta» y no se repite.
- El panel se cierra solo después de mostrar la tarjeta (unos 6 s con Deshacer, 2,5 s sin). Si la acción abrió otra app, la misma frase va en un aviso breve y el panel se cierra enseguida, como antes. [Diario](../architecture/instinct-execution-journal.md#16-deshacer-desde-la-tarjeta-de-resultado-del-panel).

## Voz: transcripciones dudosas y transcripción anticipada

- **Transcripciones dudosas:** Groq ahora responde con `verbose_json` y Insto revisa la confianza de cada segmento con los umbrales estándar de Whisper (`no_speech_prob > 0.6` con `avg_logprob < -1.0`, o `compression_ratio > 2.4`). Si **todos** los segmentos son dudosos (típico de silencio, ruido o música), el texto no se usa: el audio no se manda a Instinct, no se prueba el reconocedor local y el panel conserva el audio con «No te entendí bien. Probá de nuevo o descartá el audio.». Sin segmentos o sin esos campos, se acepta como antes. No cuenta como falla de la transcripción en el Centro de salud; se cuenta en «Transcripciones rechazadas por baja confianza». [Criterio y límites](../VOICE-CAPTURE.md#transcripciones-dudosas).
- **Transcripción anticipada** (Ajustes › Groq, activada por defecto): tras 450 ms de pausa, Insto transcribe una copia de lo dicho mientras espera el final del silencio; si no seguiste hablando, usa ese texto en lugar de subir la grabación final. Si retomás la voz, la copia se descarta (un pedido más a Groq). El audio que va a Instinct es siempre la grabación completa. Un error de la copia no se muestra: se sube la grabación final como siempre. El Centro de salud cuenta las anticipadas usadas, descartadas y fallidas, y la latencia de «Transcripción» mide lo que se esperó después del corte. [Detalles](../VOICE-CAPTURE.md#transcripción-anticipada).
- **Menos trabajo al abrir el panel** (sin cambios visibles): si la clave de Gemini es usable y si Decisions está activado se calculan una vez al iniciar Insto, fuera del hilo principal, y se guardan en memoria (nunca la clave descifrada); cualquier cambio de la clave, del interruptor o de «seguir en local» los vuelve a calcular. La salud del envío automático por Accesibilidad se lee en segundo plano y el modo temporal se concilia en segundo plano. Antes, cada apertura descifraba la clave con el Keystore en el hilo principal y leía PackageManager y archivos ahí mismo.

## Voz: transcripción de respaldo con Vosk

- **Si Groq o Internet fallan, Insto transcribe el mismo audio en el teléfono** con el modelo de Vosk de «Callar
  alarma con la voz» y sigue con el pipeline normal. Con Groq disponible no cambia nada y Vosk ni se carga. Ajuste
  en Voz e IA → Transcripción → «Usar reconocimiento local si Groq falla» (activado por defecto; sin el modelo no
  hace nada), con estado del modelo, descarga manual (~38 MB), borrado y «Probar reconocimiento local».
- Sin Internet, Groq no se llama y se resuelve solo lo local: lo que necesita Internet lo dice, conserva el audio y
  no se manda por WhatsApp. Con Internet y Groq Whisper caído, Decisions, la extracción y el envío a Instinct siguen
  como hoy.
- Con Vosk listo, Groq tiene un presupuesto acotado (8 s + 0,5 s por segundo de audio) en vez de ~59 s. Un circuito
  propio del endpoint de transcripción saltea Groq tras fallas repetidas, una cuota (`Retry-After`) o una clave
  rechazada, y el próximo pedido real lo prueba.
- Con texto local, los comandos sensibles o con parámetros dudosos muestran lo reconocido y piden confirmación; los
  simples y claros se ejecutan.
- Un solo modelo en memoria para la alarma, el respaldo y el Centro de salud, con conteo de usos: nadie lo cierra
  mientras otro lo usa. «Borrar el modelo» se deshabilita mientras alguna función lo necesite.
- Centro de salud: `voice.vosk_diagnostics` pasa a `voice.local_transcription` (sin perder la evidencia vieja),
  nuevas etapas de latencia y contadores de proveedor, motivo y resultado. El reconocimiento local con gramática
  cerrada para diagnóstico se reemplazó por esta transcripción de vocabulario abierto.
- Presupuesto, ventana del modelo y umbrales de confianza no se midieron en un teléfono.
  [Diseño, tabla de fallas y protocolo de pruebas](../TRANSCRIPCION-RESPALDO.md).

## Rendimiento, costo y arquitectura

- **Latencia de voz** en el Centro de salud: por día, p50 y p95 de cada pedido de voz desde el fin del habla hasta el resultado, separados por etapa (transcripción, parser local, Decisions, extracción y respaldo de Groq). Se guardan solo duraciones, de los últimos 7 días, en un archivo local fuera de los backups.
- **Contadores locales** en el Centro de salud, por día: eventos de accesibilidad recibidos, sondeos del buzón según el motivo (panel, al abrir Insto, notificación de Instinct, timbre y respaldo) e intercambios HTTP del buzón, con el promedio por sondeo (la bitácora de Apps Script hace 2 por la redirección 302). Solo cuentas, en memoria y a disco una vez por minuto.
- **Menos sondeos del buzón:** abrir el panel ya no lee el buzón cuando el timbre está sano (registrado, confirmado por el script, sin fallas) y sonó en los últimos 15 minutos; las órdenes llegan por el timbre y el sondeo de respaldo sigue igual. Abrir Insto, las notificaciones de Instinct, el timbre y el respaldo sondean como antes, con el mismo espaciado de 20 s. Los sondeos evitados se cuentan en el Centro de salud.
- **Un solo pool HTTP:** la bitácora y el buzón de Instinct y la descarga del modelo de «Callar alarma con la voz» derivan del cliente compartido (`ProviderHttp.sharedBase()`) en vez de crear su propio `OkHttpClient`: comparten conexiones e hilos. Cada uno conserva sus redirecciones, reintentos y plazos.
- **CI más rápida y completa:** un job rápido de chequeos (biblioteca VAD, Apps Script de la bitácora y relé), las pruebas JVM de `scripts/test-phone-core.py` en paralelo, y una sola invocación de Gradle con `--continue` para pruebas, APK, lint y cobertura.
- **Volver a Insto cuesta menos:** lo que Insto hace al abrir su pantalla (buzón, preguntas pendientes, calendario, reglas de contexto, catálogo y prerrequisitos de planes) pasa por un solo coordinador y no se repite si se vuelve antes de 5 s (rotar, un diálogo de permisos, volver de un ajuste). Los accesos directos siguen registrando la pantalla en cada vuelta.
- **Pedido a Decisions más corto:** las instrucciones de clasificación y de seguridad dicen lo mismo con 331 bytes menos (de 1448 a 1117) y algunas descripciones del catálogo se acortaron, sin quitar ninguna categoría. Las preguntas de cultura general («¿Cuál es la capital de Uruguay?») van a Instinct sin consultar a Decisions: solo con signo de pregunta, encabezadas por qué, cómo, quién, cuál, por qué o para qué, y sin palabras del teléfono ni primera persona, para que «¿qué tengo mañana?» o «¿qué temperatura hace?» sigan su camino.
- **Plazos que no se pisan:** dentro de los 12 s de una interpretación, cada etapa recibe lo que queda (Decisions hasta 4 s, extracción hasta 4 u 8 s, Groq hasta 6 s, verificación hasta 1,5 s). Si Decisions y la extracción agotaron el tiempo, Groq ya no arranca un pedido que no podría terminar.
- **Arquitectura (sin cambios de comportamiento):** las propuestas de Instinct dentro del panel (espera, confirmación, reclamo y ejecución) pasan de `MainViewModel` a `ProposalCoordinator`; el ViewModel conserva sus funciones públicas como delegaciones de una línea.
- Los ajustes de la pantalla principal (contactos, modos, señales, horario nocturno) pasan a `SettingsActions`.
- La sesión de voz y texto del panel (identidad del pedido sobre `SessionLifecycle`, captura del micrófono y audio retenido para reintentar) pasa a `FloatingSessionController`. La captura de pantalla y el flujo heredado de grabación no se movieron.
- **Trabajo de fondo acotado:** los trabajos de la bitácora, el catálogo, el latido de estado y el buzón ya no crean un hilo por ejecución: usan el `BackgroundScope` de la app (corrutinas con `SupervisorJob` y hasta 4 hilos, más un pool de hasta 4 hilos para los trabajos del sistema). Lo mismo los disparos del programador de Instinct y el widget. Nueva guía [`architecture/persistence.md`](../architecture/persistence.md): cuándo usar DataStore, SQLite o un archivo atómico en `noBackupFilesDir`, y dónde está cada store hoy.
- **Ícono más liviano:** el primer plano del ícono pasa de un JPEG opaco de 332 KB a un WebP con transparencia de 78 KB (`drawable-nodpi/ic_ping_assist_foreground.webp`), con el mismo aspecto sobre el fondo del ícono. Se reformatearon, sin cambiar la lógica, las líneas más densas de `PhoneCommandCodec.kt` y `RoutineImportActivity.kt`.

## Diagnóstico y copias al día

- El **diagnóstico general** del Centro de salud suma WhatsApp y la captura para Instinct: WhatsApp instalado, contacto de Instinct, envío automático por Accesibilidad y captura de pantalla (ajuste, permiso de Accesibilidad y Android 11 o posterior). Se vuelven a comprobar al instalar o quitar apps y al cambiar la Accesibilidad.
- El inventario de backup clasifica «Transcripción anticipada» (`early_transcription`) como ajuste del asistente: viaja en la copia de configuración.
- El inventario de backup clasifica la posición de la pill flotante y las cachés de notas de voz y de capturas. La prueba del inventario ahora también detecta preferencias nombradas con constantes y carpetas en `filesDir` y `cacheDir`.
- El backup propio de Android deja de copiar lo que el inventario ata a este teléfono: el modelo Vosk (que superaba el límite de 25 MB de la copia en la nube y podía hacerla fallar entera), las capturas de fotos, videos y audios, los ajustes de captura de pantalla y la posición de la pill. Una prueba exige que las reglas sigan al inventario.

- [Insto 1.35.1 · Corrección de la captura desde la burbuja](Insto-1.35.1.md).
- [Insto 1.35.0 · Captura por WhatsApp](Insto-1.35.0.md).
- [Insto 1.34.0 · Instinct con ojos](Insto-1.34.0.md).
- [Insto 1.33.0 · Insto mira con manos](Insto-1.33.0.md).
- [Insto 1.32.0 · Insto mira con ojos](Insto-1.32.0.md).
- [Insto 1.31.0 · Preguntarle a la pantalla](Insto-1.31.0.md).
- [Insto 1.30.0 · Insto mira](Insto-1.30.0.md).
- [Insto 1.29.0 · Arreglos y rendimiento](Insto-1.29.0.md).
- [Insto 1.27.0 · Rendimiento del Centro de salud y Omniremote](Insto-1.27.0.md).
- [Insto 1.26.0 · Centro de salud](Insto-1.26.0.md).

- Nueva sección **Accesos directos** con descubrimiento de Android, buscador, pruebas, alias, favoritos, habilitación y diagnóstico de permisos.
- Los accesos directos se pueden pedir por voz, enseñar como frases y usar en workflows. Insto confirma el destino antes de lanzar y registra la entrega a Android sin atribuirle un resultado dentro de la app.
- Instinct puede solicitar accesos autorizados individualmente mediante el buzón firmado. Cada lanzamiento requiere confirmación en primer plano.
- Las copias de seguridad incluyen alias, favoritos y habilitación. Insto vuelve a consultar su disponibilidad en Android al restaurarlos.

[Guía de accesos directos](../APP-SHORTCUTS.md)

## Transcripción con Groq: vuelve a la de 1.46.0

La transcripción empeoró con #177 y #178. Esta versión vuelve a la petición y al prompt de 1.46.0 y conserva el selector, el diccionario y los diagnósticos.

- **Modelo:** Whisper Large V3 Turbo por defecto, como siempre. Large V3 queda como opción voluntaria en Voz e IA › Transcripción. La elección se guarda en una clave nueva (`groq_whisper_model_choice`), porque con #177 Large V3 venía preseleccionado y un valor guardado no prueba que alguien lo eligiera. La clave anterior no se borra. Español fijo por defecto; la detección automática sigue siendo opcional.
- **Petición:** los mismos campos, en el mismo orden, que en 1.46.0 (`model`, `language=es`, `response_format=verbose_json`, `temperature=0`, `prompt`, `file`). Se quitó `timestamp_granularities[]`. Una prueba compara parte por parte la petición actual con la de 1.46.0.
- **Diccionario personal:** las sugerencias (Insto, Shizuku, poné, sacá…) ya no se envían solas. Aparecen con «Ver sugerencias», pausadas, y se envían solo si las marcás. Un archivo de #177/#178 se recupera sin borrar nada: las sugeridas que ese código agregó al final quedan pausadas y a la vista, y tus palabras siguen como estaban. Lo mismo pasa con un respaldo sin estado, que ahora guarda las pausadas y las sugeridas. Al prompt van como mucho 60 términos del diccionario, el tope de 1.46.0, y cualquier cambio rearma el prompt en caché.
- **Límite de Groq:** el prompt mantiene su tope de 600 caracteres, que equivale a unos 170–215 tokens reales en español. Además se corta si una estimación liviana supera los 224 tokens, algo que solo pasa con textos atípicos.
- **Calidad y latencia:** distingue los pedidos, las respuestas recibidas, las rechazadas (vacías o dudosas), las anticipadas descartadas y los textos usados según su origen: Groq Turbo, Groq Large V3 o Vosk. Un error en los diagnósticos ya no puede rechazar una transcripción válida, y una cancelación no cuenta como error.
- **Comparación A/B/C/D:** `scripts/voice/compare-whisper.py` arma la misma petición y el mismo prompt que la app. La intención deja de darse por buena si se pierde una negación o cambia una cantidad, un horario, un destinatario o la acción. También cuenta los rechazos injustificados y los errores de API. Todavía no se corrió con audios reales.
- **Captura:** se auditó y no se cambió (ver docs/VOICE-CAPTURE.md).

- **Pedidos sin espera por lo aprendido:** buscar si enseñaste algo para unas palabras ya no espera una lectura de
  almacenamiento en cada pedido; una corrección enseñada, borrada o restaurada desde un respaldo se aplica en el pedido
  siguiente. Ver [`docs/APRENDIZAJE.md`](../APRENDIZAJE.md).
- **Alias de Omniremote:** un alias que quedó de un dispositivo que borraste y volviste a agregar en Omniremote (por
  ejemplo, la iMac) ya no aparece como «ocupado»; si otro dispositivo lo usa, el aviso dice cuál. Si el archivo de alias
  no se puede leer, guardar avisa el error en vez de borrar los alias de los demás dispositivos.
- **Menos trabajo en segundo plano:** las notificaciones en curso leen solo temporizadores, cronómetro, modos y escenas,
  y «Ahora» deja de calcular el seguimiento de Slack que no muestra.
- **Apertura de Inicio:** el perfil de compilación que Android usa para preparar la app antes de abrirla ahora también
  cubre Inicio y los componentes Carbon, no solo la pill. Podés comparar «Apertura de Inicio» en Centro de salud antes
  y unos días después de instalar esta versión.
- **Destino «Insto» en una repregunta:** si elegiste Insto en el selector, una repregunta como «¿y mañana?» también
  queda en el teléfono, igual que el pedido original.
- **Destino «Insto» al reformular:** con Insto elegido en el selector, «No, mejor buscá…» ya no abre ChatGPT. Queda en el
  teléfono y avisa que no es una acción del teléfono.
- **Claves guardadas más seguras:** las claves de Groq, Gemini, Spotify, Slack y rutas se escriben de forma durable. Un
  apagón mientras se guardan ya no las deja ilegibles, y borrar una clave no deja una copia vieja cifrada.
- **Orden interno del asistente:** los pasos locales de un pedido (notas, recordatorios, rutinas, catálogo, Ajustes de
  Insto y cadenas) se deciden en un solo componente. No cambia lo que responde.
