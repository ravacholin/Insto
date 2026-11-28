# Rendimiento del Centro de salud y Omniremote

La revisión partió de `5de683d` en `main`. Los PR #84, #86 y #87 incorporaron AIDL v1, el registro de ejecución, la verificación y los controles por nombre. Los PR #85 y #88 fijaron la firma de distribución. Los PR #89 y #90 incorporaron diagnósticos con vigencia, comprobaciones simultáneas compartidas y agrupación del informe.

## Centro de salud

El `Mutex` del motor protege las revisiones en memoria. Un escritor serializado toma la revisión más reciente disponible al iniciar cada escritura y registra la última revisión guardada. Una solicitud antigua ya cubierta por una escritura se omite. El archivo temporal se sincroniza antes del reemplazo atómico. La carga inicial se comparte fuera del `Mutex`.

El intervalo ordinario es de 5 segundos a partir del primer cambio pendiente. Un incidente operativo, un cambio de autorización o configuración, una invalidación, una pérdida de verificación y una reserva de recuperación solicitan una escritura inmediata. El motor reserva el presupuesto de recuperación antes de reparar y reintenta errores de escritura hasta tres veces mientras no lleguen nuevas observaciones. Un cierre del proceso antes del reemplazo conserva el último snapshot completo. Las métricas ordinarias del lote pendiente se pueden perder en un cierre abrupto.

La admisión de observaciones se realiza en memoria y tiene dos cupos de 128 entradas. Si se llena el de incidentes, se conservan resúmenes por capacidad registrada para pérdida y restablecimiento de autorización, ejecución incierta y fallos operativos. El informe cuenta consolidaciones, descartes y el máximo de entradas pendientes. El registro de Android avisa cuando hay descartes. Una ráfaga de incidentes distintos que exceda todos los cupos puede perder detalles individuales. El diagnóstico conserva una evidencia por grupo y se drena cuando disminuye la carga. El historial durable conserva las últimas 64 entradas y la cantidad de ocurrencias de cada resumen.

El diagnóstico general reutiliza observaciones vigentes y coloca primero las capacidades con actividad reciente. Las comprobaciones de solo lectura estables extienden su vigencia hasta dos veces el plazo base. Los fallos transitorios se revisan con un plazo menor y la ejecución o una invalidación selectiva pueden aportar evidencia nueva. Las pruebas de recursos y las acciones externas siguen teniendo sus propios requisitos. La caducidad se evalúa cuando se consulta el estado. En reposo no se inician comprobaciones periódicas.

El catálogo vivo agrupa cambios durante una ventana fija de 5 segundos. Si se detecta una pérdida de autorización o disponibilidad puede cerrar la ventana antes. Una observación equivalente puede renovar la vigencia anunciada al acercarse su vencimiento. Los contadores y las muestras de latencia por sí solos no generan un envío. Si hay cambios durante una publicación, el trabajo programa otro envío al finalizar. El protocolo de Instinct conserva sus campos vigentes.

## Omniremote

El administrador comparte conexión y negociación por proceso. Mantiene el vínculo hasta 8 segundos después del último uso, escucha la muerte de Binder y aplica una pausa de 1 segundo tras un fallo de conexión. Seis workers atienden operaciones ordinarias y dos quedan reservados para la negociación de versión y las consultas al registro. Una transacción síncrona que supera el plazo puede seguir ejecutándose en el proveedor. Insto limita la espera y consulta el registro con el mismo ID cuando la admisión es incierta. El administrador no vuelve a despachar la acción.

El catálogo de Insto mantiene detalles de hasta 256 dispositivos durante 30 segundos y comparte descubrimientos simultáneos. Las vistas de descubrimiento con datos reutilizados validan la autorización en el proveedor. El Centro de salud puede usar una observación de transporte de hasta 5 segundos. Los cambios del paquete, del contrato o de autorización y la muerte de Binder invalidan los metadatos correspondientes. Un rechazo de dispositivo invalida los detalles de ese destino y obliga a reconstruir la lista cuando se vuelve a pedir. Los alias se cargan de su archivo local y se actualizan después de confirmar el guardado.

Las órdenes usan los metadatos para resolver el destino y preparar el despacho. La API de Omniremote comprueba el certificado en cada transacción. La sesión cubre el despacho, las consultas al registro y, si falta evidencia, la lectura física de verificación. Un recibo que confirma el apagado permite cerrar la ejecución aunque después el dispositivo deje de responder. El encendido conserva Wake-on-LAN. Las operaciones concurrentes por destinos independientes tienen un tope de cuatro. El despacho y la verificación del mismo destino se serializan. Los workflows y los planes avanzan según su registro existente y una ejecución incierta detiene el avance automático.

AIDL v1 carece de notificaciones de dispositivos o resultados. La espera del registro comienza en 100 ms y retrocede hasta 800 ms. La espera ocurre en quien llamó a la API síncrona de Insto, fuera de los workers Binder y del hilo principal. Una suscripción a cambios de catálogo y resultados, o un campo de revisión de metadatos para evitar sondeos, requerirían una versión coordinada con Omniremote.

## Cómo medir

Las pruebas `measuresFileWritesOverOneVirtualMinute` y `measuresRepeatedVoiceDispatchWithTheSameProviderFixture` usan el mismo escenario en el commit base y en la rama del PR. La primera procesa 60 observaciones de éxito en un minuto virtual y cuenta las escrituras reales del archivo temporal. La segunda ejecuta 12 órdenes por nombre contra el mismo servicio de prueba y registra enlaces, consultas de metadatos, transacciones y latencia total. Estos escenarios controlados miden operaciones del cliente. Las cifras de latencia física, memoria y batería se obtienen por separado en un teléfono.

| Escenario controlado | `main` | Insto 1.27.0 | Variación |
| --- | ---: | ---: | ---: |
| Escrituras, 60 observaciones ordinarias en un minuto virtual | 60 | 10 | −83,3 % |
| Conexiones, 12 órdenes por nombre | 60 | 1 | −98,3 % |
| Consultas de metadatos, 12 órdenes por nombre | 72 | 2 | −97,2 % |
| Transacciones, 12 órdenes por nombre | 156 | 38 | −75,6 % |
| Latencia p50 total, mediana de tres ejecuciones JVM | 21,6 ms | 9,6 ms | −55,7 % |
| Latencia p95 total, mediana de tres ejecuciones JVM | 1.417 ms | 1.684 ms | +18,8 % |

Para Binder se ejecutaron los clientes de ambos commits contra un proveedor y una conexión Android simulados en JVM. Los conteos coincidieron en las tres repeticiones. Los percentiles incluyen el arranque de la JVM y variaron con la carga del host compartido. El p95 de este ensayo no mostró una mejora. Las verificaciones físicas, la latencia de cola en Android y el consumo en reposo siguen pendientes de medición en dispositivo.

En Ajustes → Centro de salud → Exportar informe, el campo `performance` contiene los contadores acumulados desde el inicio del proceso y percentiles de las últimas 128 muestras por tipo. Para comparar intervalos o aislar una orden, exportá un informe antes y otro después y calculá las diferencias. Las transacciones totales incluyen el descubrimiento y la actividad de Instinct. La memoria informada corresponde al heap Java de todo el proceso.

## Verificación en Android 15 y 16

1. Instalá en el mismo perfil las versiones compatibles de Insto y Omniremote con las firmas autorizadas. En cada sistema, comprobá que una TV y otro dispositivo figuren con su nombre, habitación y controles en Ajustes → Omniremote.
2. Arrancá con una TV apagada. Pedí el encendido y luego un volumen absoluto mediante un workflow. Si el encendido queda incierto, el cambio de volumen debe quedar pendiente. Probá también apagar la TV y comprobar el recibo cuando deja de responder.
3. Lanzá órdenes sobre destinos independientes. Repetí con Omniremote cerrado a la fuerza durante un despacho, luego volvé a abrirlo y revisá que Insto recupere el resultado con el mismo ID. Revocá la autorización para confirmar que una orden y el catálogo respetan el cambio incluso con metadatos vigentes.
4. Con Instinct configurado, provocá pérdida y restablecimiento de disponibilidad mientras llega actividad. Compará el catálogo publicado con Ajustes y revisá el informe técnico con dos capturas antes y después de la carga.
5. Para comparar batería y memoria, repetí en ambos APK una hora de reposo con la misma red y ajustes y muestreá `adb shell dumpsys batterystats` y `adb shell dumpsys meminfo com.aistudio.pingassist.qvrtkm`. Medí las órdenes físicas con el mismo hardware y la misma versión de Omniremote.

[AIDL v1 de Omniremote](https://github.com/ravacholin/Omniremote/blob/c8e715a8af4fda01021bd3399d8e75c70b5bb552/docs/EXTERNAL-CONTROL-API.md)
