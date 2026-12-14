# Plan — KuDE de las notas con el establecimiento de la sucursal (#769)

Rama: `fix/sifen-kude-establecimiento` (desde `develop`). Un solo repo: central.

## Problema

`KudeNotaCreditoService.numeroFormateado` y `KudeNotaRemisionService.numeroFormateado` arman el
número como `001-<punto>-<número>`, con el establecimiento fijo en `001`. El XML (`SifenNotaCreditoBuilder`,
`SifenNotaRemisionBuilder`) usa `SifenTimbradoHelper.codigoEstablecimiento(sucursal)`. En la Sucursal KM2
(24, establecimiento 021) la NC n.º 1 del td 108 tiene CDC `…021001…` y el KuDE imprime `001-001-0000001`.

## Cambio

En las dos `numeroFormateado`: establecimiento = `SifenTimbradoHelper.codigoEstablecimiento(timbradoDetalle.getSucursal())`.

Por qué de `timbradoDetalle.getSucursal()` y no un parámetro nuevo: los resolvers (`imprimirNotaCredito`,
`imprimirNotaRemision`) buscan el timbrado con `findByIdAndSucursalId(nota.getTimbradoDetalleId(), sucursalId)`,
y `armarDocumento` le pasa al builder `sucursalService.findById(sucursalId)`: es la misma sucursal.
`TimbradoDetalle.sucursal` es `@ManyToOne(fetch = EAGER)`, así que no hay riesgo de carga perezosa fuera de
la transacción. Sin sucursal (o sin código), el helper devuelve `001`. Sin timbrado (el resolver del KuDE
hace `.orElse(null)`) se guarda antes de llamar al helper y queda `001`, como hoy: sin la guarda sería un NPE
nuevo (auditoría eje B).

Fuera de alcance: la lista del desktop (issue desktop #875) y el `gTimb.setdEst("001")` de la factura en
`SifenService` (deuda ya anotada en el helper; la factura no pasa por estos KuDE).

## Fases

1. **Fase única** — `fix(sifen): imprimir el establecimiento de la sucursal en el kude de las notas`
   - `KudeNotaCreditoService`, `KudeNotaRemisionService`.
   - Tests en `NotaCreditoKudeJrxmlTest` y `NotaRemisionKudeJrxmlTest`: con una sucursal de
     establecimiento `21`, `parametros` da `021-001-…` y el texto renderizado lo contiene; las fixtures
     actuales (sin sucursal) siguen dando `001-001-…`, y con `timbradoDetalle == null` el número sale
     `001-001-…` sin excepción. Revertir el fix y ver que el test nuevo falla.

## Persistencia y datos nuevos

N/A: sin migración, sin columnas ni campos GraphQL nuevos. Lee `sucursal.codigo_establecimiento_factura`,
que ya escribe el alta de sucursal y ya lee el builder del XML.

## Pruebas de runtime

Central local con perfil dev contra la base local, y la query `imprimirNotaCredito` / `imprimirNotaRemision`
desde la pantalla del desktop sobre una nota de una sucursal con establecimiento ≠ 001. Verificar con
`pdftotext` que el número del PDF coincide con los dígitos 11-16 del CDC.

## Auditoría del plan (paso 5)

- Eje A: un solo llamador por KuDE; misma sucursal que el builder en crear, regenerar y reenviar. Riesgo
  menor: sin timbrado el KuDE de la NC cae a `001` sin avisar — ya pasaba, no es regresión. Se deja.
- Eje B: (1) NPE con `timbradoDetalle == null` → aplicado (guarda + test). (2) La fuente es viva y no la
  emitida: si alguien cambia `codigo_establecimiento_factura` de una sucursal que ya emitió, el KuDE de las
  notas viejas se aparta del CDC. No aplicado: el punto de expedición ya tiene esa misma propiedad y el XML
  usa la misma fuente; cambiar el establecimiento de una sucursal que emite no es una operación prevista.

## Sin verificar

- Notas de sucursales sin `codigo_establecimiento_factura` cargado: el XML ya usaba `001` ahí, así que el KuDE
  sigue igual al XML.
- Cambio posterior del establecimiento de una sucursal (ver eje B 2).
