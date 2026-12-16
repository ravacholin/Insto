# Modelos de IA: perfiles y modelos por función

Ajustes → Voz e IA → **Modelos de IA** reúne qué modelo usa Insto para cada tarea. Las opciones están solo en Ajustes.
No aparecen en la pill ni en Inicio.

## Fuente única

- `ai/AiModels.kt` es el **catálogo**: cada modelo tiene su id, su proveedor, las funciones que admite, los niveles de
  razonamiento que acepta y si se puede usar con el plan gratuito. Ningún cliente escribe un id de modelo propio. Los
  ids que quedaban sueltos (`gemini-3.5-flash-lite`, `gemini-3.1-flash-lite`, `openai/gpt-oss-20b`) ahora salen del
  catálogo.
- `AiModelPlanner` convierte el perfil y las elecciones manuales en el **plan** de cada función: modelos en orden y
  razonamiento.
- `AiModelCenter` publica la configuración en todo el proceso. Los clientes leen el plan en cada pedido, así que un
  cambio vale desde el pedido siguiente, sin reiniciar Insto.
- Los reconocedores de voz siguen configurándose en **Transcripción**. Lo que se elige ahí es la elección manual de
  Personalizado, así que cada decisión se guarda en un solo lugar. El viejo selector «Modelo de Decisions» de
  Interpretación se reemplazó por un enlace a este centro.

## Funciones

| Función | Modelos compatibles | Recomendado (Automático) |
| --- | --- | --- |
| Clasificación de intenciones | Gemini Decision 2, Decision 1, reglas del teléfono | Decision 2 → Decision 1 |
| Enrutamiento (Insto, ChatGPT o tu agente) | Usa la misma consulta que Clasificación | — |
| Extracción de parámetros | Gemini 3.5 / 3.1 Flash-Lite, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Verificación semántica | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Pedidos complejos (varios pasos o borrador) | Gemini 3.5 / 3.1 Flash-Lite, reglas del teléfono | 3.5 → 3.1, razonamiento mínimo |
| Interpretación alternativa | GPT-OSS 20B (Groq) | GPT-OSS 20B, razonamiento bajo |
| Reescritura de dictados | Gemini 3.5 / 3.1 Flash-Lite, GPT-OSS 20B | 3.5 → GPT-OSS 20B |
| Contexto e imágenes | Gemini 3.5 / 3.1 Flash-Lite | 3.5, sin respaldo |
| Transcripción de archivos | Gemini Transcribe 1, Whisper Turbo / Large V3, Vosk | Transcribe 1 → Whisper Turbo |
| Reconocimiento en directo | Gemini Transcribe Live 1 | Live 1 |
| Reconocimiento offline | Vosk | Vosk |

Automático usa **exactamente** los modelos y niveles que Insto ya usaba antes del centro. Quien no abra esta sección
no nota ningún cambio. Todos los predeterminados son de proveedores con plan gratuito (Gemini y Groq).

Clasificación y enrutamiento son hoy **la misma llamada** a Decisions. Por eso el enrutamiento muestra «la misma
consulta que clasificación» en vez de un selector que no cambiaría nada. Separarlos es parte de la independencia de
proveedores.

## Perfiles

- **Automático (recomendado):** los modelos recomendados. Usa el respaldo cuando el principal no está disponible.
  Elige el modelo de pedidos complejos cuando el pedido tiene varios pasos o un borrador en curso.
- **Rápido:** los mismos modelos, con el razonamiento más bajo que acepta cada uno. Desactiva la interpretación
  alternativa, que es una llamada adicional. Fija Whisper Turbo. **La verificación semántica sigue activa.**
- **Solo local:** clasificación, extracción y pedidos complejos usan solo las reglas del teléfono, y la transcripción
  usa solo Vosk. Lo que necesita un modelo remoto (reescritura, contexto, transcripción en directo) queda desactivado
  y lo dice. Solo cambian los modelos que usa Insto: lo que mandás a ChatGPT o a tu agente sigue llegando a ellos.
- **Personalizado:** modelo principal, respaldo (activado o no) y razonamiento de cada función. Solo se ofrecen los
  modelos compatibles con esa función y los niveles que acepta el modelo elegido.

## Garantías

- **Solo local se cumple en el envío**, no en la pantalla. Todo pedido HTTP a un proveedor de IA pasa por
  `ProviderHttp.postReadingHeaders`, y el socket de Live pasa por `GeminiLiveTranscriber`. Los dos llaman a
  `AiModelCenter.requireRemote()`. Si el perfil es Solo local, el pedido se corta antes de que salga un byte
  (`HealthCode.DISABLED`). Si la configuración guardada todavía no se leyó, la guardia la lee antes de decidir.
- **Combinaciones incompatibles imposibles:** `AiModelCatalog.sanitize` cambia por el recomendado un modelo
  desconocido o incompatible, sea de un respaldo, de una versión vieja o de un valor dañado. También descarta un
  respaldo igual al principal o incompatible, y ajusta el razonamiento a uno que el modelo acepte. Las reglas del
  teléfono nunca son respaldo.
- **Sin atajos de seguridad:** la verificación semántica no tiene opción «apagada» en ningún perfil. Si no se puede
  correr, cuenta como fallida, nunca como confirmada. El centro no toca confirmaciones, autorizaciones de contexto ni
  el umbral de Decisions.
- **Probar** manda un texto de ejemplo fijo, nunca algo tuyo, por los mismos clientes que un pedido real. No ejecuta,
  no envía, no guarda nada y no cuenta en el Centro de salud. La voz se prueba en el Centro de salud, que ya tiene sus
  propias pruebas.

## Guardado, actualización y respaldo

- Se guarda en el DataStore del asistente, clave `ai_models`: JSON con ids estables, perfil y elecciones manuales.
- **Actualización:** una instalación que nunca guardó nada acá y había elegido a mano un motor de transcripción o
  Whisper Large V3 empieza en **Personalizado**, con lo mismo que usaba. Las demás, en Automático. Un «Modelo de
  Decisions = Decision 1» guardado antes del centro sigue valiendo hasta el primer cambio en el centro.
- **Exportar y restaurar:** `ai_models` está en `BACKUP_KEYS` y en el esquema de la sección Asistente. Se valida al
  restaurar (JSON de hasta 8 KiB con un perfil conocido), y los modelos fuera del catálogo se descartan al leer.
- **Restaurar configuración recomendada** vuelve a Automático y borra las elecciones manuales. Los ajustes propios
  de Transcripción no se tocan.

## Diagnóstico

Para cada función, en «Opciones avanzadas», se muestra: el modelo configurado, el último que respondió, la
disponibilidad (por las claves guardadas, sin consultar la red), la latencia media, la tasa de éxito y el motivo del
último cambio de modelo. Los números de texto salen de `AiFunctionStats`, que se alimenta en los mismos puntos que ya
medían los clientes. Los de voz salen de `TranscriptionDiagnostics`. Ninguna llamada periódica, nada persistido, sin
texto ni claves.

## Pendiente en los PR siguientes

- **Independencia de proveedores:** separar clasificación y enrutamiento en llamadas distintas y sumar al catálogo
  modelos de otros proveedores por función. Solo con modelos gratuitos como predeterminados.
- **Gemini 4 Hydrogen:** sumarlo al catálogo con sus funciones y niveles de razonamiento verificados contra la
  documentación oficial. Hoy no está en el repositorio y no se inventó su id. Después, decidir con mediciones si
  pasa a ser el recomendado de alguna función.
- Usar latencia y disponibilidad medidas para que Automático elija entre modelos equivalentes. Hoy elige por tarea y
  disponibilidad (respaldo), con los modelos de siempre.
