# Plan #758 — ticket de factura en moneda extranjera (central): otras monedas y detalle de pagos

Rama `fix/impresion-ticket-factura-moneda-extranjera` (desde `develop`). Pieza: central. Es el mismo arreglo
que el filial #301 (PR filial #304), portado al ticket que imprime el central.

## Causa

`FacturaLegalGraphQL.printTicket58mmFacturaMonedaExtranjera` imprime en «Totales» solo la línea de la moneda
de la factura, sin Gs. ni la otra moneda, y no tiene bloque Detalles (pagos y vuelto). Además el prefijo
`monedaExtranjera.toUpperCase() + ". "` (`"USD. "`, 5 caracteres) da una línea de 33 columnas. Por eso
`usarLayoutAlternativo` es **siempre** true, y los Totales salen en el formato de una línea por dato
(«USD.», «Parcial: …», «Desc.: …», «Final: …»).

Lo usan los tres caminos de impresión de factura del central, todos por `printTicket58mmFactura`:

- `reimprimirFacturaLegal`: reimpresión desde la lista de facturas, en la impresora del servidor.
- `FacturaPrintRouterGraphQL`: «Imprimir en la sucursal».
- `TicketEscposGraphQL`: «Imprimir desde esta PC».

## Fase 1 (única) — `fix(impresion): ...`

1. **Totales en filas de 32 columnas**, con el formato del filial: 4 de moneda, 9 de parcial, 9 de desc./aum.
   y 10 de final. Las filas son:
   - la moneda de la factura, a su cotización (`tipoCambio`);
   - Gs.;
   - la otra moneda (o las dos, si la factura está en una moneda que no es R$ ni US$). Su cotización es, en este
     orden:
     1. la del pago en esa moneda: `cobro_detalle.cotizacion` y, si falta, `cambio`, así cuadra con Detalles;
     2. la de la venta (`venta.cotizacion`), si la venta se hizo en esa moneda;
     3. la del día.

     Sin ninguna cotización, la fila no se imprime: con el respaldo de 1,0 mostraría los Gs. como si fueran de
     esa moneda.

   La cabecera dice «Desc.» o «Aum.» según el signo del ajuste, porque la factura guarda el aumento como
   descuento negativo.

   Si un monto no entra con un espacio de separación (parcial de más de 9 caracteres, ajuste de más de 8 o
   final de más de 9; por ejemplo, Gs. de 10 millones o más), esa moneda sale en varias líneas: `Gs.`,
   `Parcial: x`, `Desc.: x` (o `Aum.: x`) y `Final: x`. La cabecera de columnas se imprime igual y ningún
   monto se corta.
2. **Detalles**: pagos y vuelto por moneda y forma de pago, desde los `CobroDetalle` del cobro de la venta
   (`findByCobroId(cobro.id, venta.sucursalId)`).
   - Los pagos con la misma forma de pago se suman (`PagosTicketAgrupador`, portado del filial con su test).
   - Las líneas de aumento marcadas como vuelto no cuentan.
   - Sin venta o sin cobro, no hay bloque, igual que en el filial.
   - El bloque no puede tumbar el ticket. Una línea sin moneda se saltea, y una sin forma de pago sale con
     «?». Si falla la lectura de los detalles, el ticket sale sin Detalles: la reimpresión devolvería `false`
     y no imprimiría nada.
3. **Abreviaturas** («Gs», «Rs», «Us»; «E», «TJ», «T», «CH», «C»): el central no tiene `getAbreviatura()` en
   `Moneda` ni en `FormaPago`. Van en un helper del ticket (`AbreviaturaTicket`), con el mismo mapeo que el
   filial. No se agregan a las entidades, para no cambiar cómo se serializan. El código ISO también vive ahí
   (`AbreviaturaTicket.iso`, la misma lógica que `CodigoIsoMoneda` del filial). `FacturaLegalGraphQL`
   inyecta `MonedaService`.
4. **Moneda de la factura**: se busca entre las monedas 2 y 3 por código ISO. El ISO sale de
   `moneda.codigo_iso` o, si está vacío, de la denominación (`DOLAR` → USD, `REAL` → BRL), y del lado de la
   factura, de `monedaExtranjera`, que puede ser un ISO o una denominación. Sin coincidencia, la fila usa
   el ISO con punto («EUR.»).
5. **El layout de los ítems no cambia.** `anchoLineaTotales` da siempre 33, así que el layout alternativo
   queda siempre activo; las dos ramas viejas de Totales se reemplazan por las filas nuevas. `usarLayoutAlternativo` sigue calculándose igual que hoy, así que
   los ítems salen como siempre. Corregir ese cálculo cambiaría la diagramación de los ítems, y eso no es
   parte de #758.

## Tests

`FacturaLegalTicketMonedaExtranjeraTest`, con `destino` en memoria y mocks:

- Totales con tres filas que no pasan de 32 columnas;
- Detalles con un pago US$ en efectivo, otro R$ con tarjeta y el vuelto en Gs.;
- dos pagos con la misma forma de pago, sumados;
- ajuste negativo con la cabecera «Aum.»;
- sin venta, sin Detalles;
- un monto largo sale en el bloque de varias líneas, incluida la fila de Gs. de 10 millones o más;
- una línea de cobro sin moneda o sin forma de pago no rompe el ticket;
- la otra moneda sin cotización no se imprime;
- el orden de las cotizaciones: la del pago, después la de la venta y al final la del día;
- moneda desconocida (EUR): sale con su ISO y las dos otras.

Además, `PagosTicketAgrupadorTest`, portado del filial. La batería es `./mvnw clean verify -B -DskipFlyway=true`.

## Pruebas de runtime

Central de la rama en el 8081 y desktop en 127.0.0.1:4200. Hay que copiar a `bodega@5551`, por SQL, una
factura en US$ de la `general` con su venta, su cobro y sus detalles (factura 0037438, pago mixto US$ + R$
con tarjeta), y borrarla al final. Desde la lista de facturas del central:

- reimprimir en la impresora del servidor, en la cola de captura;
- «Imprimir desde esta PC»;
- «Imprimir en la sucursal».

Cierre con una impresión real en `frc-ticket`.

## Datos nuevos

Ninguno. Sin migraciones ni cambios de GraphQL.

## Qué queda sin verificar

- Una factura no vinculada a una venta sale siempre sin Detalles.
- Monedas fuera de Gs./R$/US$: la fila de la moneda de la factura sale con su ISO, igual que en el filial.
- El ticket en Gs. del central sigue con su formato viejo (Total Gs., sin Detalles). No es parte de #758.
