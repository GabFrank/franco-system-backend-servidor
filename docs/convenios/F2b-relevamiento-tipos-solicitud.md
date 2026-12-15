# Red de convenios (#746) — usos de TipoSolicitudPago y reportes (F2b, punto A.2)

PRESTAMO y CONVENIO son deudas con otra empresa de la red. Solo existen con `convenio.red.enabled=true`: con la red
apagada (producción hoy) ningún reporte ni lista cambia. Criterio: las listas y reportes **operativos** de compras,
gastos y RRHH no las muestran (se gestionan desde la red); la deuda entre empresas se ve en `convenioSaldoEmpresa` y
`convenioDeudas`. En este PR **no cambia la cifra de ningún reporte de producción**.

| Uso | Qué hace | PRESTAMO/CONVENIO | Por qué |
|---|---|---|---|
| `SolicitudPagoGraphQL.specCompras` (lista de Compras y su PDF `reporteSolicitudesPago`) | `tipo = COMPRA` | Excluye (sin cambio) | Es la vista de compras. |
| `SolicitudPagoGraphQL.exigirLectura` | Quién puede leer una solicitud por id | **Cambia**: solo tesorería (antes, sin rol, como GASTO) | Es deuda entre empresas: no la ve caja chica. |
| `SolicitudPagoGraphQL.exigirSolicitudDeCompra` / `SolicitudPagoService:723` | Mutations de compras solo sobre COMPRA | Rechaza (sin cambio) | Además ya rechaza `exigirNoConvenio`. |
| `SolicitudPagoRepository.findAsignadasACajas` (rol acotado) | COMPRA/null o GASTO | Excluye (sin cambio) | No se asignan a cajas (`asignarACaja` las rechaza). |
| `PagoProveedorService.listarPendientes` (diálogo de pago a proveedores) | Antes: todo menos GASTO y RRHH | **Cambia**: excluye también PRESTAMO y CONVENIO | Se pagan desde la red; con pagos parciales (PARCIAL) habrían aparecido. |
| `PagoProveedorService.listarGastosPendientes`, `pagableEnModoAcotado`, `cancelarGasto` | Solo GASTO | Excluye (sin cambio) | — |
| `PagoProveedorService.clasificar` (concepto del evento de pago) | GASTO / RRHH / resto = COMPRA | Se define en F2b C (pago por la red) | El pago común está bloqueado. |
| `PagoResolver` | Oculta RRHH a quien no tiene rol | Sin cambio | Solo lectura de pagos ya hechos. |
| Servicios RRHH (vale, liquidación, finiquito, aguinaldo), `PreGastoService`, `GastoTesoreriaService` | Reaccionan solo a su tipo | No aplica | — |

Reportes de «deuda total con proveedores»: no hay un reporte en el central que sume el saldo abierto de todas las
solicitudes por proveedor (las «cuentas por pagar» de la caja, `mostrarCuentasPorPagar`, son una opción de pantalla
que lista pendientes); el único reporte de solicitudes es el PDF de la lista de Compras (solo COMPRA). Si se
quiere ver la deuda entre empresas junto a la de proveedores, es un cambio de cifras y se propone aparte al
propietario.

## CARGO del convenio y límite de crédito (punto A.3)
- El «utilizado» del crédito (`ConvenioRemotoService.consultar`, tarjeta de convenio en ventas) se calcula sumando
  `ventaCreditoPorCliente(estado: ABIERTO)`, no con `cliente.saldo_actual`.
- `cliente.saldo_actual` solo lo lee y escribe `ClienteCuentaService.registrar` (libro del cliente).
- Por eso el CARGO del convenio sube el saldo de la cuenta del cliente-empresa pero **no consume su límite de
  crédito ni bloquea ventas**. Los ITs verifican saldo anterior/posterior y que cajas y bancos no cambian.
