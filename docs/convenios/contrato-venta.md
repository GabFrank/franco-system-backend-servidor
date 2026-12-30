# Red de convenios — contrato venta por venta (v2, F4/G4)

Fuente acordada con Gourmet: página Loom «red-convenios-contrato-venta» (10/12/2026). Reemplaza a `contrato-lote.md` (borrado con el lote).
Transporte, bandeja, duplicados (F1), deudas/pagos/compensación (F2) y padrón (F3) no cambian.

## Versiones y cambios cruzados
- `version` = cambios de la **vendedora** (VENTA_CONVENIO=1, VENTA_CORREGIDA, VENTA_ANULADA, RECLAMO_RECHAZADO). Va en la huella y en CIERRE_PERIODO.
- `version_empleadora` = cambios de la **empleadora** (RECLAMO_ABIERTO, RECLAMO_RETIRADO, NO_DESCONTAR). Arranca en 0.
- Cada mensaje de cambio lleva `version` (contador propio del emisor) y `vistoDelPar` (último contador del otro lado que vio).
- Quien recibe descarta si `version` ≤ lo último que tiene de ese lado.
- Reclamo no visto: CORREGIDA/RECHAZADO con `vistoDelPar` < `version_empleadora` y venta EN_RECLAMO → el reclamo sigue abierto (el monto nuevo se aplica igual).
- ANULADA es final.
- Implementación: `VentaRedService.recibirCambio`; pruebas en `ConvenioVentaRedIT` (`cambiosCruzadosTerminanIguales`, `anulacionCruzadaConReclamoQuedaAnulada`).

## Mensajes
| Tipo | Emisor | Campos |
|---|---|---|
| VENTA_CONVENIO | vendedora | ventaUuid, version, rucVendedora, rucEmpleadora, idRemotoFuncionario, tipoDoc, documentoCanonico, nombre, ventaIdOrigen, numeroComprobante, sucursalId, fecha, periodo, fueraTermino, monedaIso, monto, huella |
| VENTA_ANULADA | vendedora | ventaUuid, version, vistoDelPar, motivo |
| VENTA_CORREGIDA | vendedora | ventaUuid, version, vistoDelPar, montoNuevo, motivo, huella |
| RECLAMO_ABIERTO | empleadora | ventaUuid, version, vistoDelPar, motivo (NO_RECONOCIDA, MONTO, NO_ES_FUNCIONARIO), nota |
| RECLAMO_RETIRADO | empleadora | ventaUuid, version, vistoDelPar |
| RECLAMO_RECHAZADO | vendedora | ventaUuid, version, vistoDelPar, evidencia |
| NO_DESCONTAR | empleadora | ventaUuid, version, vistoDelPar, motivo |
| LIMITE_ASIGNADO | empleadora | idRemotoFuncionario, limite, vigenteDesde, [version] |
| DESCUENTO_APLICADO | empleadora | descuentoUuid, ventaUuid, periodo, montoDescontado, remanente, descontadoAlFuncionario, liquidacionRef |
| DESCUENTO_REVERTIDO | empleadora | descuentoUuid, motivo (BORRADOR_REARMADO, LIQUIDACION_ANULADA) |
| CIERRE_PERIODO | vendedora | cierreUuid, version, rucVendedora, rucEmpleadora, periodo, total, ventas[ventaUuid, version, estado, monto], ajustes, [cierreAnteriorUuid, saldoAnterior], huella |
| CIERRE_CONFIRMADO | empleadora | cierreUuid, version, periodo, huella |
| CIERRE_DESCUADRE | empleadora | cierreUuid, version, periodo, huella, detalle |

## Límite que asigna la empleadora (#830)
- Manda la empleadora: su límite reemplaza al crédito que el cliente tenía en la vendedora, hacia arriba o hacia abajo, y sobrevive a cualquier recálculo.
- Con varias empleadoras rige el límite mayor. Al dar de baja el último vínculo vuelve el crédito propio.
- Un límite que llega para un vínculo que no está ACTIVO se guarda, pero no da crédito.
- `version` (opcional, crece con cada cambio): la vendedora descarta una menor o igual a la última que aplicó. Sin `version` se aplica siempre.
- Consulta de la empleadora a la vendedora: `convenioCreditoFuncionarios(idsRemotos)` → `idRemoto, estado, credito`. Si la par no la tiene, la empleadora muestra solo lo que asignó.

## Estados, período, liquidación, crédito y deuda
Ver la página Loom (texto completo). Resumen: entra VIGENTE (o PENDIENTE_VINCULO); EN_RECLAMO no se descuenta y pasa al período siguiente;
NO_DESCONTAR entra en la deuda pero no en el recibo; liquidaciones generadas y aprobadas solas a las 00:01 del día 1 (flag `rrhh.liquidacion.auto-aprobar.enabled`, apagado);
una línea por empresa + anexo; crédito repuesto por DESCUENTO_APLICADO y reajustado con DESCUENTO_REVERTIDO; límite por empresa con LIMITE_ASIGNADO
(suma ≤ descontable); una deuda CONVENIO por par y período tras CIERRE_CONFIRMADO.

## Cambios después de un cierre confirmado y saldo negativo (OK de Gabriel, 11/12)
- Un cierre confirmado no se reabre: anular o corregir una venta ya cerrada genera un ajuste que entra en el cierre del mes siguiente.
- Si un cierre confirmado da total negativo (a favor de la empleadora), no genera deuda: el cierre siguiente lo trae en
  `cierreAnteriorUuid` + `saldoAnterior` (≤ 0) y `total = ventas + ajustes + saldoAnterior`. Si sigue negativo, vuelve a pasar.
  La empleadora valida que `cierreAnteriorUuid` sea un cierre negativo que confirmó con ese mismo total y que no lo absorbió otro período;
  si no, CIERRE_DESCUADRE.
- Antes de eso, el responsable del convenio de la vendedora puede cancelarlo a mano (`convenioCierreCancelarSaldo`): propone una deuda
  PRESTAMO a favor de la empleadora por el saldo (flujo normal de deudas, la otra empresa la confirma) y ese saldo ya no se arrastra.
- Huella: si hay saldo se agrega al final la línea `saldo|<cierreAnteriorUuid en minúsculas>|<saldoAnterior>`; sin saldo no cambia.

## Huella
SHA-256 sobre el texto canónico de `VentaRedHash` (venta y cierre). Vectores de referencia (`VentaRedHashTest.vectoresDeReferencia`, entradas completas ahí):
- venta1 (v1, 150.000, 2026-12, sucursal 13, fecha 2026-12-31T23:59:59-03:00): `476ff11223667cb0461988dafc514c44a3ab82e86d2c0a032fac272c70f41faf`
- venta2 (v3, 85.000, 2027-01 fuera de término, sin sucursal): `914bc7fdf5ab4b4f20fda36be646fff5e10400ac893139352008fde7017a13f2`
- cierre1 (2 ventas + 1 ajuste de −20.000, total 180.000): `3aff0a044a00951dacf66a13873022eea47a05dc6b822d4b252816c31dbb985f`
- cierre2 (cierre1 con saldo anterior −30.000 del cierre 4d4d4d4d-0000-4000-8000-000000000004, total 150.000): `bed48d64df8be6fbc1e9c14495ca58d5bfa5917f3712ccb573e8ccae402f7c24`
