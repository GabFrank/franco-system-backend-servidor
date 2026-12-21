# Plan — redondeo de hasta ₲ 1.000 al pagar RRHH con el rol TESORERIA CAJA

Rama `feature/tesoreria-caja-redondeo-rrhh` en central y desktop, desde `develop` (21/12/2026).

## Qué resuelve

Una gerente con `TESORERIA CAJA` + `RRHH SUCURSAL` paga desde su caja una liquidación (la de diciembre trae
el aguinaldo) de ₲ 3.191.583 y quiere entregar ₲ 3.191.000: no hay monedas para los 583. Hoy el rol acotado
paga solo efectivo por el monto exacto, sin línea de ajuste: el desktop oculta el ajuste (`!soloCaja`) y el
central lo rechaza en dos puntos.

Decisión de Franco (21/12): el rol acotado puede redondear **hasta ₲ 1.000**, con **descuento o aumento**,
**solo en pagos de RRHH** (liquidación y finiquito, que es lo único de RRHH que ese rol paga). Gastos y
proveedores siguen igual.

## Regla

Para quien paga acotado en RRHH (`RrhhAlcanceService.pagaAcotado()`: no tiene `RRHH PAGAR`):

- Se admiten líneas `fuente = AJUSTE` además del efectivo `CAJA_MAYOR`.
- Cada línea de ajuste: moneda = moneda del documento, que tiene que ser la **principal** (`monedaPrincipal()`,
  no un id fijo: el tope es en guaraníes y no hay cotización); `monto = 0` (no mueve caja); sin
  `cajaVirtualId` (si no, la anulación pediría acceso a esa caja); `montoSolicitud > 0`; exactamente una de
  `descuento`/`aumento`.
- La suma de `montoSolicitud` de las líneas de ajuste **de todo el pedido** (no por documento: un lote de N
  documentos no suma N × 1.000; el desktop también acota la diferencia del pago entero) ≤ **1.000**.
- Las líneas `CAJA_MAYOR` siguen sin poder llevar `descuento`/`aumento` (una línea de efectivo con aumento
  saca caja y resta deuda sin tope).
- Lo demás no cambia: el efectivo sale en la moneda del documento, por el monto que sale de la caja, desde una
  caja que puede mover; el documento se paga entero (`pagarRrhhMixto` sigue exigiendo saldo cubierto).

## Auditoría del plan (paso 5)

- Eje A y eje B: la prueba de anulación con la gerente fallaba (no puede anular RRHH) → corregida a rol
  completo y anotada en riesgos. Eje A: el desktop usaba `soloCaja` y el central `RRHH PAGAR` → el desktop
  sigue la regla del central. Menores aplicados: tope por pedido, `montoSolicitud > 0`, ajuste sin caja,
  efectivo sin descuento/aumento, moneda principal por `monedaPrincipal()`.

## Fases

### Fase 1 — central

- `PagoRrhhTesoreriaService`: constante `TOPE_REDONDEO_ACOTADO = 1000`; `exigirEfectivoEnLaMonedaDelDocumento`
  acepta las líneas de ajuste que cumplen la regla y acumula su total por documento; el resto de las líneas
  se valida como hoy.
- `PagoRrhhTesoreriaGraphQL.exigirPagoAcotado`: la exigencia `CAJA_MAYOR` + caja que puede mover se salta para
  `fuente = AJUSTE` (no tiene caja); la valida el servicio.
- Tests:
  - `PagoRrhhTesoreriaServiceRedondeoAcotadoTest` (nuevo, unitario con mocks): pasa descuento 583 y aumento
    417 en guaraníes; rechaza 1.001, dos ajustes que suman más de 1.000, ajuste en documento en otra moneda,
    ajuste con `monto ≠ 0`, con caja, con `montoSolicitud ≤ 0`, sin marca o con las dos, ajustes en dos
    documentos que suman más de 1.000, efectivo con `aumento=true`, efectivo por otro monto (como hoy).
  - `RolRrhhSucursalAlcanceTest`: el resolver deja pasar una línea AJUSTE sin caja al servicio y sigue
    rechazando banco y caja ajena.
- Sin migración, sin cambio de `.graphqls` (los campos `descuento`/`aumento`/`fuente AJUSTE` ya existen).

### Fase 2 — desktop

- `rol-rrhh-sucursal.ts`: `pagaAcotadoRrhh()` = sin `RRHH PAGAR` (la misma regla que
  `RrhhAlcanceService.pagaAcotado()`, que es la que aplica el central; `soloCaja` mira roles de tesorería y no
  coincide: un TESORERIA GESTIONAR + RRHH SUCURSAL vería el 0,5 % y el central lo rechazaría) y la constante
  `TOPE_REDONDEO_RRHH_ACOTADO = 1000`.
- `pagar-compras-dialog.component.ts` → `recalcularPago`: si `esRrhh` y `pagaAcotadoRrhh`, el ajuste se ofrece
  solo con moneda de la deuda principal y diferencia ≤ 1.000, sin `ajusteSobreTope`. Si no, igual que hoy
  (incluido `!soloCaja`).
- Sin cambios en el HTML: la tarjeta de ajuste y la revisión ya muestran descuento/aumento.

## Datos nuevos

| Dato | Escribe | Lee |
|---|---|---|
| constante `TOPE_REDONDEO_ACOTADO` (central) | — | `PagoRrhhTesoreriaService.exigirEfectivoEnLaMonedaDelDocumento` |
| constante `TOPE_REDONDEO_ACOTADO` (desktop) | — | `PagarComprasDialogComponent.recalcularPago` |
| línea AJUSTE del rol acotado | `distribuirFifo` (ya existe) | `pagarRrhhMixto` / `procesarEvento` (ya existen) |

Sin columnas ni claves nuevas. El tope es constante y no clave de `configuracion`: Franco lo fijó en 1.000 y
nadie pidió cambiarlo sin deploy.

## Orden de despliegue

Central primero. Desktop nuevo con central viejo: la gerente ve el ajuste y el central lo rechaza con el
mensaje de hoy (nada se asienta). Central nuevo con desktop viejo: no cambia nada. Sin replicación: las tablas
de pago son central-only y el filial no se toca.

## Pruebas de runtime (local, central 8081 + desktop web)

Con un usuario `TESORERIA CAJA` + `RRHH SUCURSAL` y una liquidación aprobada en guaraníes de su sucursal:

1. Entregar 583 de menos → aparece «Registrar diferencia … como descuento», se paga, la liquidación queda
   pagada, la caja baja solo el efectivo, detalle AJUSTE con descuento.
2. Entregar 417 de más → aumento, la caja baja el efectivo entregado.
3. Diferencia 1.001 → no aparece el ajuste y no se puede pagar.
4. Mismo usuario en «Pagar Gasto»/«Pagar Compras» con diferencia chica → sin ajuste (como hoy).
5. Usuario con `RRHH PAGAR` → el ajuste se ofrece como hoy (0,5 %).
6. Usuario `TESORERIA GESTIONAR` + `RRHH SUCURSAL` con diferencia 1.500 → no se ofrece el ajuste.
7. Llamada directa a la mutation con ajuste de 1.001 → rechazo del central.
8. Anular el pago del punto 1 con un usuario de tesorería completo → revierte entero (liquidación a APROBADA,
   caja revierte solo el efectivo).

## Sin verificar / riesgos

- **La gerente no puede anular pagos de RRHH** (con o sin ajuste): `pagableEnModoAcotado` devuelve false para
  `RRHH` (`PagoProveedorService`) y `AnulacionPagoRrhhService` exige `CPP PAGAR`. Es así desde antes; un
  redondeo mal hecho lo corrige tesorería. Fuera de alcance.

- No se pudo leer producción (auto mode bloqueó el ssh): se asume que el caso de Fredy Barrios es una
  liquidación en guaraníes, porque con ese rol el desktop no ofrece «Pagar Aguinaldo».
- El recibo imprime el monto del documento, no lo entregado: con descuento firma por hasta 1.000 más de lo que
  recibe (decisión de Franco, ya avisada).
