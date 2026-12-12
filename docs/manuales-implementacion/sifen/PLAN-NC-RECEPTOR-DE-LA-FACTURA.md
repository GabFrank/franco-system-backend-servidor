# Plan — la nota de crédito declara el receptor de su factura

Ramas: central `fix/sifen-nota-credito-receptor`, desktop `fix/nota-credito-aviso-resultado-sifen` (las dos desde `develop`).

## Problema (producción bodega, 2026-12-12)

La NC 001-001-0000001 (nota 3, sobre la factura 234397 a VENTURIO S.A.) fue **rechazada por SIFEN con 2441**,
«El CDC asociado no corresponde al receptor del documento electrónico».

| | factura (aprobada) | nota |
|---|---|---|
| `iNatRec` | 1 contribuyente | 2 no contribuyente |
| documento | `dRucRec` 80162932, `dDVRec` 2, `iTiContRec` 2 | `iTipIDRec` 1 cédula, `dNumIDRec` 80162932 |

Causa: la factura arma el receptor con `SifenReceptorHelper.determinarConfiguracionReceptor`, que mira
`cliente.tributa` y **calcula el DV** cuando el documento no lo trae. La nota lo arma en
`SifenNotaCreditoBuilder.construirReceptor` con una regla propia sobre el snapshot `nota.ruc`: con guion
es contribuyente **persona jurídica** (siempre PJ, aunque sea PF); sin guion es **cédula**. Con el RUC del
cliente guardado sin DV (`80162932`), la nota contradice a la factura. En los últimos 30 días hay 182
facturas con un RUC de PJ sin guion en bodega; y toda PF contribuyente con guion saldría como PJ.

Dos problemas más que aparecieron al recuperar la nota:

1. **«Reenviar» una nota RECHAZADA reenvía el mismo XML** (`reenviarNotaCredito` → `generarYEnviarSincrono`
   sobre el DE existente). SIFEN la vuelve a rechazar igual: no hay forma de recuperar la nota desde la
   pantalla. En producción se recuperó a mano (RUC del snapshot con guion + borrar el DE rechazado, con
   respaldo).
2. **El desktop no avisa el resultado.** «Generar y enviar» avisa «Enviada a SIFEN. CDC …» aunque SIFEN la
   haya rechazado, y «Reenviar» no avisa nada: el usuario no se entera del rechazo. Igual en notas de remisión.

## Fase 1 — central: receptor de la factura y regenerar lo rechazado

1. `SifenReceptorDesdeXml`: nuevo `receptor(String xmlFactura)` que devuelve el `gDatRec` aprobado de la
   factura **para cualquier tipo de operación** (no solo B2F): `iNatRec`, `iTiOpe`, `cPaisRec`, `dNomRec`,
   `dDirRec`, `dNumCasRec`, y según la naturaleza `iTiContRec` + `dRucRec` + `dDVRec` (contribuyente) o
   `iTipIDRec` + `dNumIDRec` (no contribuyente). `receptorB2F` queda como `receptor` filtrado por `iTiOpe=4`
   (los tests de #666 siguen valiendo) o se reemplaza si ningún llamador lo necesita aparte.
2. `SifenService.receptorB2FDeLaFactura` → `receptorDeLaFactura`: misma regla de nominación (si la factura
   tiene una nominación aprobada, el receptor cambió y va el snapshot), pero ahora para cualquier receptor.
   El snapshot de la nota (`construirReceptor`) queda solo como respaldo si la factura no tiene XML (al
   12/12 todas las facturas aprobadas de bodega lo tienen en el central), no se puede leer o le faltan los
   campos obligatorios de su naturaleza (RUC y DV si es contribuyente; tipo y número de documento si no),
   con un `warn` en el log.
   Se copian **todos** los campos del receptor que la factura declaró (identidad, dirección, número de
   casa, departamento, distrito, ciudad, teléfono, celular, correo): la NC declara exactamente lo que la
   SET aprobó. Si la factura fue innominada, la NC también sale innominada, igual que hoy con el RUC vacío.
3. **Regenerar al reenviar una rechazada.** En `reenviarNotaCredito`, se regenera solo si el DE está
   `RECHAZADO` por **una respuesta de rechazo del lote** (la SET procesó el documento y lo rechazó: no queda
   registrado ni consume número). **No** se regenera con:
   - `1001` (CDC duplicado: la SET ya tiene ese CDC);
   - `0420` / `0421`: los pone `SifenService.actualizarEstadoDENoEncontrado` cuando una **consulta por CDC**
     dice «no existe», y puede ser transitorio mientras la SET procesa el lote (lo advierte
     `SifenEnvioSincronoService.refrescarSiEnLote`). Regenerar ahí puede dejar dos NC aprobadas con el
     mismo número.

   Con esos códigos, o en `EN_LOTE` / `PENDIENTE`, se reenvía el mismo XML como hoy.
   La regeneración trabaja **sobre la misma fila**, en una transacción que primero la **bloquea**
   (`SELECT … FOR UPDATE` por id y sucursal) y vuelve a comprobar que siga `RECHAZADO`; si no, aborta con
   «la nota ya se está reenviando» (dos clics en Reenviar). Deja: mismo número de nota; CDC, XML y QR nuevos;
   `lote_de_id` y `fecha_recepcion_sifen` en null; código y mensaje de respuesta en null; estado
   `PENDIENTE`. Después se envía como cualquier nota (`generarYEnviarSincrono`). Se factoriza
   `crearDocumentoElectronicoNotaCredito` para armar sobre una fila dada sin pasar por
   `createFromNotaCredito` (que crearía una segunda fila con el mismo `nota_credito_id`). El CDC reemplazado
   queda en el log y en la respuesta del lote viejo (`lote_de.respuesta_sifen` trae el CDC de cada DE).

Fuera de alcance (se anota como issue aparte): la **nota de remisión** tiene la misma regla propia en
`SifenNotaRemisionBuilder.construirReceptor`, pero no cuelga de una factura (su receptor sale de un
snapshot del cliente) y el arreglo es otro: usar `determinarConfiguracionReceptor` con el cliente. Su
reenvío de una rechazada tiene el mismo problema del punto 3.

Datos nuevos: ninguno. Sin migración, sin cambios de schema GraphQL (los campos que el desktop necesita ya
existen en `DocumentoElectronico`). Replicación: `nota_credito` es central-only (V228.1). `documento_electronico`
figuró en las `central_filialN_pub` (V77), pero al 12/12 no está en ninguna publicación de bodega
(`pg_publication_tables` vacío): la fila regenerada no viaja.

### Tests (fase 1)

- `ReceptorExtranjeroCentralTest` / nuevo `SifenReceptorDesdeXmlTest`: factura de contribuyente PJ
  (`iNatRec=1`, RUC + DV + `iTiContRec=2`), de PF contribuyente (`iTiContRec=1`), de no contribuyente con
  cédula, B2F (igual que hoy), XML nulo o roto → null.
- `receptorDeLaFactura`: con nominación aprobada → null; sin nominación → el de la factura, sea cual sea el
  tipo.
- `SifenNotaCreditoBuilderTest`: con el receptor de una factura contribuyente, el `gDatRec` de la nota es
  el de la factura aunque el snapshot traiga el RUC sin guion (el caso de producción).
- Receptor sin los campos obligatorios de su naturaleza → null (respaldo al snapshot).
- Resolver (`NotasEnLoteReenvioAnulacionTest` o uno nuevo, con mocks): `RECHAZADO` con un rechazo del
  lote (2441) regenera sobre la fila existente y envía; con `1001`, `0420`, `0421`, `EN_LOTE` o `PENDIENTE`
  no regenera; el DE regenerado queda con `lote_de_id` y `fecha_recepcion_sifen` en null; si al bloquear la
  fila ya no está `RECHAZADO`, aborta sin regenerar.
- Revertir el fix y comprobar que el test del caso de producción (receptor) falla.

## Fase 2 — desktop: avisar el resultado

- Una función pura compartida (`modules/financiero/sifen-resultado.ts`) que, con el DE que devuelve la
  mutation, arma el aviso: `APROBADO` → éxito; `RECHAZADO` → error con el mensaje de SIFEN (decodificando
  las entidades `&#237;` que trae); cualquier otro → aviso «SIFEN todavía no respondió».
- La usan `onEnviar` y `onReenviar` de la lista de notas de crédito **y** de la de notas de remisión (las
  mutations de remisión piden los mismos campos; si falta alguno se agrega a la query).
- Prueba: la función, con los tres estados (spec de Karma corrido a mano: el CI no corre tests).

## Pruebas de runtime (paso 9)

- Central propio (8084 si el 8081 está ocupado) contra la base local, desktop web propio (4201).
  - Una factura electrónica aprobada de un cliente contribuyente con RUC sin guion: emitir la NC y ver
    en el `xml_original` del DE el receptor de la factura.
  - Una NC en `RECHAZADO` (puesta por SQL) → Reenviar: se regenera (CDC nuevo, mismo número) y se envía.
  - El envío real va contra **SIFEN test** si la configuración local lo permite (ver memoria
    «prueba real a SIFEN desde local»); si no, se corta el envío y se verifica hasta el XML regenerado,
    y se le pregunta a Franco antes de dar el punto por probado.
- Desktop: los tres avisos por la pantalla, con respuestas de SIFEN reales o simuladas por parche de la
  respuesta.

## Orden y canales

Central primero, desktop después; son independientes (el desktop solo lee campos que ya existen).
Ninguno toca replicación.

## Qué queda sin verificar

- Si SIFEN acepta en la NC un `dDirRec` / `dNumCasRec` copiados de la factura cuando la nota no los traía
  (hoy la nota no manda número de casa): se verifica con el envío real a SIFEN test.

## Auditoría del plan (paso 5) y qué se hizo

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| A media | El plan decía que `documento_electronico` no se publica; V77 la agregó a `central_filialN_pub` | Verificado en producción: hoy no está en ninguna publicación. Corregido el texto |
| A alta | Entre dejar el DE en `PENDIENTE` y enviarlo, el scheduler general puede tomarlo y mandarlo dos veces | Ya pasa hoy con toda nota nueva (`crearDocumento` → `generarYEnviarSincrono`); en bodega el scheduler del central está apagado a propósito. Se mantiene igual que la creación; queda anotado |
| A media | Copiar un receptor innominado deja la NC innominada | Se mantiene: la NC tiene que declarar lo mismo que la factura (si no, 2441). Hoy ya sale innominada con el RUC vacío |
| A media | `validarNCE` no mira el receptor | `receptor()` devuelve null si faltan los campos obligatorios de su naturaleza → respaldo |
| A baja | No dice qué pasa con departamento, distrito y ciudad | Se copian todos los campos del receptor que traiga la factura |
| A baja | Desktop nuevo con central viejo y al revés | Sin ruptura en ninguna combinación |
| B alta | `RECHAZADO` con 0420/0421 viene de una consulta «no existe», que puede ser transitoria | Se excluyen 0420, 0421 y 1001; solo regenera un rechazo del lote |
| B media | Regenerar y enviar no son atómicos; queda `lote_de_id` viejo | Se limpian `lote_de_id` y `fecha_recepcion_sifen` en la misma transacción que regenera; test del estado |
| B media | Dos clics en Reenviar regeneran dos veces | `SELECT … FOR UPDATE` y se vuelve a comprobar `RECHAZADO` antes de regenerar |
| B media | El CDC viejo se pierde | Queda en el log y en la respuesta del lote viejo, que trae el CDC de cada DE; sin columna nueva |
| B media | Faltaban tests del resolver | Agregados a la sección de tests |
