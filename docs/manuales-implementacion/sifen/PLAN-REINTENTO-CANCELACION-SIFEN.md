# Plan: reintentar la cancelación de una factura cuando SIFEN falla

Estado: **aprobado por Franco e implementado el 28/12/2026; falta la prueba con SIFEN real**. Rama `fix/sifen-reintento-cancelacion`, desde `develop`.

## El problema

Al cancelar una venta, `VentaService.darDeBajaFactura` manda el evento de cancelación a SIFEN **una sola vez**. Si
SIFEN responde «0100 Error Inesperado», la venta queda cancelada y la factura sigue activa y APROBADA. Es lo correcto
desde el #408 (la factura sigue a SIFEN), pero nadie vuelve a intentarlo y a las 48 h SIFEN ya no acepta el evento.

- El reintento del 0100 que ya existe (filial #310) es para **emitir**: vuelve a mandar documentos RECHAZADO. La
  cancelación sale del central y no pasa por ahí.
- `EventoSifenScheduler` (cada 5 min) solo **consulta** eventos `PENDIENTE` con protocolo; no reenvía los `RECHAZADO`.

Lo medido en producción (lectura, 28/12/2026):

- El 0100 aparece en cerca de 1 de cada 4 cancelaciones, mezclado con aprobadas en la misma tanda y a cualquier hora:
  es intermitente, no depende del documento.
- **Reintentar funciona**: de los 7 documentos con 0100 que alguien volvió a cancelar, 5 salieron aprobados (casi
  siempre en menos de un minuto), 1 repitió 0100 y 1 se intentó fuera de plazo.
- Hay además facturas de ventas canceladas **sin ningún evento**: la venta se canceló antes de que SIFEN aprobara el
  documento, o el envío lanzó una excepción (`cancelarDE` relanza antes de guardar el evento).

## El cambio

Una tarea nueva, cada 30 minutos, busca las facturas que deberían estar canceladas y no lo están, pregunta a SIFEN cómo
está cada una y llama a la misma `darDeBajaFactura` que usa la cancelación de la venta.

### Qué facturas toma

La venta está `CANCELADA`, la factura está vigente (`activo` true o NULL), tiene el mismo CDC que su documento, y se cumple **A** o **B**:

**A. Falta cancelar en SIFEN.** Todas a la vez:

1. documento `APROBADO`, con `fecha_recepcion_sifen` de menos de **47 h**;
2. sin nota de crédito activa: una factura ya acreditada no se cancela;
3. sin ningún evento `PENDIENTE` ni `APROBADO`, y sin ningún evento con un código fuera de `0100`, `3590` («Fallo al
   Guardar Eventos»), `0160` («XML Mal Formado», SIFEN lo devolvió en masa el 12/12 sin cambio nuestro) o nulo. Así no
   se insiste con `4009` (fuera de plazo), `4002` (CDC inexistente), `2450` (certificado) ni con un código desconocido;
4. ni el último evento ni la cancelación de la venta (`venta_cancelacion`) tienen menos de **10 minutos**, para no
   cruzarse con alguien que está cancelando a mano.

**B. SIFEN ya canceló y falta inactivar la factura**: documento `CANCELADO`. Pasa si el servicio se corta entre las dos
escrituras. `darDeBajaFactura` ya lo resuelve sin llamar a SIFEN.

La consulta se acota a documentos creados en los últimos 5 días para usar el índice de `creado_en`.

### Qué hace con cada una

1. Relee la venta. Si ya no está `CANCELADA`, la saltea.
2. Solo en el caso A, `SifenService.consultarDE(cdc)`. Si SIFEN ya la tenía cancelada (aceptó el evento y se perdió la
   respuesta), ese método registra el evento y deja el documento `CANCELADO`.
   - Si la consulta falla, **termina la corrida**: SIFEN no responde y no tiene sentido seguir con las demás.
   - Si responde algo distinto de `0422` (CDC encontrado), la saltea y lo registra como ERROR. Con `0420`, `consultarDE`
     pasa el documento a `RECHAZADO` y `darDeBajaFactura` inactivaría la factura sin haberla cancelado.
3. `darDeBajaFactura(venta, false)`, cada una en su propio `try`.

### Código

| Archivo | Cambio |
|---|---|
| `repository/financiero/DocumentoElectronicoRepository` | consulta nativa: `venta_id`, `sucursal_id`, `cdc`, `estado`, primero las más cercanas a vencer |
| `service/financiero/DocumentoElectronicoService` | la expone, con la lista de códigos y los plazos como constantes |
| `service/sifen/ReintentoCancelacionScheduler` (nuevo) | la tarea, con **hilo propio** y una corrida a la vez, como `CotizacionMercadoScheduler`: la librería espera hasta 45 s por respuesta y no debe frenar a las demás tareas |
| `service/operaciones/VentaService` | `darDeBajaFactura` pasa a `public`, **sin** `@Transactional`: `cancelarDE` y el guardado de la factura ya abren la suya |
| `service/sifen/SifenService` | corrección en `procesarEventoCancelacion`: falta `setDocumentoElectronicoId(de.getId())` al crear el evento. La columna es obligatoria, el guardado falla y el `catch` lo esconde, así que hoy una cancelación perdida **no** se recupera al consultar |
| `application.properties` | `sifen.cancelacion.reintento.enabled=${SIFEN_CANCELACION_REINTENTO_ENABLED:true}` |

**Encendida por defecto** (decisión de Franco, 28/12, tras la prueba real): corre en toda instancia con
`sifen.enabled=true`, sin tocar ningún `.env`. La variable queda solo como freno de emergencia. Manda eventos reales e
irreversibles: nunca prender SIFEN con el certificado real sobre una copia de producción, ni dos instancias sobre la
misma base.

### Datos nuevos

| Dato | Quién lo escribe | Quién lo lee |
|---|---|---|
| `SIFEN_CANCELACION_REINTENTO_ENABLED` | nadie; solo a mano (`false`) para apagarla en una emergencia | `ReintentoCancelacionScheduler` |

Sin migración, sin cambios de GraphQL, sin cambios en filial, desktop ni PWA.

## Fases

**Fase 1: corregir la recuperación del evento perdido** en `SifenService`. Commit `fix(sifen): …`. Test: consultar un
documento con una cancelación aprobada que no está en la base guarda el evento con su `documentoElectronicoId`. Falla
con el código actual.

**Fase 2: la tarea.** Commit `fix(sifen): …`. Tests unitarios en `ReintentoCancelacionSchedulerTest`:

1. apagada: no consulta la base ni SIFEN;
2. venta cancelada y SIFEN responde `0422`: llama a `darDeBajaFactura(venta, false)`;
3. documento `CANCELADO`: inactiva sin consultar ni enviar nada a SIFEN;
4. venta reactivada entre la consulta y el envío: no hace nada;
5. SIFEN responde `0420`: no llama a `darDeBajaFactura`;
6. la consulta a SIFEN lanza excepción: corta la corrida;
7. falla la baja de una factura: sigue con la siguiente.

La consulta es SQL nativo y el CI no la ejecuta: se prueba contra la base.

## Pruebas de runtime

1. **Consulta**, en la base local con una fila por condición. Salen: 0100 en plazo, sin evento, dos eventos 0100, y
   documento `CANCELADO` con factura activa. No salen: `4009`, evento `PENDIENTE`, evento `APROBADO`, venta reactivada,
   más de 47 h, fecha nula, factura inactiva, nota de crédito activa, cancelación de hace menos de 10 minutos.
2. **Consulta en producción**, solo lectura. Corrida el 28/12: menos de 1 s y exactamente las mismas facturas que el
   conteo a mano.
3. **De punta a punta con SIFEN real**: una factura de prueba de la sucursal 24 emitida y aprobada desde local, venta
   cancelada sin evento, y que la tarea la cancele sola. Es un documento fiscal real: **solo con el visto bueno de
   Franco**. Antes de prender la tarea en local, comprobar que la consulta devuelve únicamente esa factura.

### Resultado (28/12/2026)

- Batería del CI: 5011 tests, 0 fallas.
- Punto 1: 18 casos, todos como se esperaba. Apareció ahí que hay facturas vigentes con `activo` NULL.
- Punto 2: hecho.
- La tarea en el central local, sin salida a internet y con un certificado falso: inactivó la factura con documento
  `CANCELADO` sin llamar a SIFEN, y con SIFEN sin responder cortó la corrida sin tocar la otra.
- Punto 3: hecho, ver «Prueba con SIFEN real».

## Despliegue

1. PR a `develop`, y promoción normal beta → stable.
2. Antes de desplegar en alpha, confirmar que ahí SIFEN está apagado o que su base no es una copia de producción.
3. Deploy del central. La tarea arranca sola a los 2 minutos; mirar el log de la primera corrida.
4. A las 24 h, dos conteos: facturas que siguen cumpliendo A o B (cerca de 0), y documentos `APROBADO` con un evento
   `APROBADO` posteriores al deploy (0).

Para volver atrás: poner `SIFEN_CANCELACION_REINTENTO_ENABLED=false` en el `.env` y reiniciar. No hay nada que revertir en la base; lo que SIFEN ya canceló no se
deshace, pero son facturas de ventas que ya estaban canceladas.

## Auditoría (paso 5) y qué se hizo

| Hallazgo | Resultado |
|---|---|
| Puede cancelar una factura con nota de crédito | **Corregido** (A.2) |
| Si se corta después de que SIFEN acepta, la factura queda activa para siempre | **Corregido** (caso B) |
| SIFEN acepta y se pierde la respuesta | **Corregido**: consulta antes de reenviar. Al revisarlo apareció el defecto de la fase 1 |
| Cruce con una cancelación manual | **Reducido** (A.4). No hay lock: queda una ventana de segundos |
| SIFEN sin respuesta frena a las demás tareas; 20 filas trabadas tapan al resto | **Corregido**: hilo propio, sin tope, y corta si SIFEN no responde |
| `@Transactional` en `darDeBajaFactura` sobra y retiene una conexión | **Corregido** |
| CDC de la factura distinto o vacío | **Corregido** en la consulta. En producción: 0 |
| Varias facturas por venta | En producción: 0 ventas canceladas. Si apareciera, falla esa sola y se registra |
| Eventos `PENDIENTE` sin protocolo que nadie consulta | En producción: 0. No se toca |
| Un cambio posterior del filial puede devolver el documento a `APROBADO` | Pasó hasta agosto; ninguno desde septiembre. Se controla en el paso 4 del despliegue |
| Reactivar la venta mientras se manda el evento | **Aceptado**: ventana de segundos, y ya existe hoy al cancelar |

## Auditoría del diff (paso 8) y qué se hizo

Autorización, migración, espejo en filial y contrato con los clientes: no aplican, el diff no los toca.

| Hallazgo | Resultado |
|---|---|
| Al leer los eventos de una consulta, una cancelación podía heredar el «Aprobado» de otro evento | **Corregido** en `SifenEventoParser`: cada una usa su propia respuesta; si no la hay, queda sin estado y la factura no se toca |
| Un documento cuya consulta no se puede guardar frenaba a todos los demás | **Corregido**: se saltea ese solo |
| Tras la consulta el documento puede quedar `RECHAZADO` y la baja lo inactivaría sin cancelarlo | **Corregido**: se relee el estado |
| Con `0420`, `consultarDE` deja `RECHAZADO` un documento que estaba `APROBADO` | **Aceptado**: ya lo hace el botón de consultar. Queda un ERROR en el log con el CDC, para revisar a mano |
| `darDeBajaFactura` lee la factura antes del envío y pisaría una edición hecha en esos segundos | **Aceptado**: ya existe hoy al cancelar |

## Prueba con SIFEN real (28/12)

Central local con el certificado de producción y salida a internet solo hacia SIFEN, con una factura emitida para esto.

| Caso | Resultado |
|---|---|
| Factura aprobada, venta cancelada, sin evento | La tarea consultó (`0422`), mandó un evento y SIFEN lo aprobó (`0600`): documento CANCELADO y factura inactiva |
| Cancelada en SIFEN, pero en la base sigue aprobada y sin evento (respuesta perdida) | La tarea consultó, registró el evento con su documento y dio de baja la factura **sin mandar otro evento** |

No se pudo provocar un `0100` real: ese camino queda cubierto por los tests y por la consulta sobre datos reales.

## Fuera de alcance

- **Las facturas que ya pasaron las 48 h**: SIFEN no acepta el evento. Van por nota de crédito, a definir con el
  contador.
- Avisar en pantalla, al cancelar la venta, que la factura quedó vigente (ya anotado como seguimiento en
  `FACTURA-SEGUN-SIFEN-AL-CANCELAR-VENTA.md`).
- Guardar el evento cuando el envío lanza una excepción: con la consulta previa, el reintento no lo necesita.

## Sin verificar

- `fecha_recepcion_sifen` es la hora en que nuestro sistema supo de la aprobación, no la de SIFEN. Puede ser algo
  posterior, así que algún intento tardío puede volver con `4009`; en ese caso no se insiste.

## Decisiones (Franco, 28/12/2026)

1. Las facturas sin evento registrado **se incluyen**.
2. Va por `develop`, no como hotfix.
