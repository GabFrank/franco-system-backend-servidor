# Tope de descuento por cliente

Fecha: 2026-11-28 · Repos: central, filial, desktop

## Intencion

Hoy el descuento del cobro tiene un solo tope global (`financiero.configuracion_cobro`,
`descuento_con_tope` / `descuento_tope_porcentaje`, V272.3 central / V112.3 filial). Se quiere que a
ciertos clientes se les pueda dar un tope propio (tipicamente mas alto: un cliente al que se le puede
hacer mas descuento).

El cliente solo se conoce cuando se hace **factura legal** (el convenio no entra, ver no-objetivos).
Sin factura no hay cliente: rige el tope global, como hoy.

## Objetivos

- Campo nuevo por cliente: tope de descuento propio en porcentaje. Vacio (NULL) = rige el global.
- En el diálogo de factura legal abierto desde el cobro, con el cliente ya elegido, F9 pide un
  descuento validado contra el tope de **ese** cliente.
- El cobro sin factura sigue con el tope global, sin cambios.
- El filial valida el tope al guardar la venta (hoy solo lo controla el desktop).

## No-objetivos

- **Convenio: no se toca.** Sigue sin admitir descuento (desktop `onConvenioClick` y filial
  `exigirConvenioSolo`).
- Delivery (`edit-delivery-dialog`): sigue con el tope global.
- Factura legal abierta fuera del cobro (lista de facturas, modo servidor): sin F9.
- El tope del aumento no cambia.

## Anti-objetivos

- Que una factura se emita con un descuento mayor al tope del cliente que figura en ella (por ejemplo,
  porque se cambio de cliente entre el F9 y la emision).
- Que se emita una factura con la plata del cobro sin cuadrar (pago de mas sin vuelto, o tarjeta ya
  pasada por un total mayor).
- Que un guardado de cliente que no conoce el campo (filial, versiones viejas del desktop) lo pise a
  NULL.

## Enfoques considerados

1. **F9 en la factura vuelve al cobro sin emitir** — elegido por Diego. El diálogo no emite: devuelve
   el cliente y el pedido de descuento; el cobro aplica el descuento, recalcula saldo/vuelto, el
   cajero ajusta el pago y vuelve a F12 con el cliente precargado. La plata siempre cuadra antes de
   emitir; tarjeta no es problema. Cuesta abrir la factura dos veces.
2. F9 descuenta y emite en el mismo paso, con vuelto automatico y F9 bloqueado si hay tarjeta.
   Descartado: vuelto despues de cobrar y un caso bloqueado.
3. Elegir el cliente en el cobro antes del F9. Descartado por Diego: preferia el F9 dentro de la factura.

## Diseño

### Datos

- Central: `personas.cliente.descuento_tope_porcentaje NUMERIC(6,2) NULL`, CHECK `(0, 100]` o NULL.
  Migracion `V{n}.3__cliente_tope_descuento.sql`.
- Filial: espejo **antes** que el central (la tabla esta en la publicacion MAIN_TO_ALL; ver
  `CLAUDE.md` del filial, "Columna nueva en una tabla que publica el central"). Lado subscriber:
  nullable, sin DEFAULT ni CHECK. `V{n}.3__espejo_cliente_tope_descuento.sql`.
- Numeros: el mayor usado en **todas** las ramas remotas de cada repo, +1, con sufijo `.3`.
- Entidad `Cliente` en los dos backends con el campo; tipo GraphQL `Cliente` lo expone.
- El filial no escribe `personas.cliente` local (guarda clientes por el central); igual la entidad
  del filial mapea la columna para no perderla si algun dia hace UPDATE.

### Configuracion del tope (central + desktop)

- `ClienteInput` del central suma `descuentoTopePorcentaje`. Semantica: **campo ausente no pisa** lo
  guardado (los guardados de cliente desde la factura del filial no lo mandan). Para borrarlo hace
  falta una señal explicita (por ejemplo `quitarDescuentoTope: true`, o una mutation aparte
  `saveClienteDescuentoTope(clienteId, porcentaje)` — a eleccion del builder; la mutation aparte es
  mi preferencia porque no toca el `saveCliente` que usan muchos flujos).
- Permiso para cambiarlo: el mismo que Configuracion › Cobro en PDV (`TESORERIA GESTIONAR`). Llamada
  mia: es la misma decision de negocio que el tope global.
- Desktop: en `add-cliente-dialog`, un campo "Tope de descuento (%)" (vacio = usa el global), editable
  solo con el permiso. En `list-clientes`, opcional, una columna/indicador.

### Cobro (desktop, `pago-touch`)

- `topeDescuento(total, config, cliente?)` en `configuracion-cobro.model.ts`: si el cliente tiene
  `descuentoTopePorcentaje`, ese porcentaje reemplaza al global (aunque el global este "sin tope");
  si no, el global como hoy. El mensaje dice de donde sale el tope ("tope del cliente X: 25%").
- `onDescuento()` recibe el cliente opcional. Sin cliente: igual que hoy.
- F12 abre la factura pasando, si existe, el cliente ya elegido (`clientePrecargado`) y un flag
  `permitirDescuento: true` (solo desde el cobro).
- Hoy, con `finalizarConFacturaHabilitado`, `onFactura()` no abre la factura si falta saldo. Cambia:
  la factura **se abre** aunque falte saldo, pero con `puedeEmitir: false`. En ese modo el diálogo
  solo sirve para elegir el cliente y apretar F9 (el boton de emitir queda deshabilitado con el texto
  "Complete el pago para emitir"). Sin `finalizarConFacturaHabilitado` no cambia nada: hoy ya se abre
  con saldo pendiente.
  - Flujo esperado del cajero: F12 → cliente → F9 → descuento → paga → F12 → emitir.
- F9 de la factura **no se ofrece si el cobro ya tiene una linea con tarjeta** (aviso: "Hay un pago
  con tarjeta: aplique el descuento antes de pasar la tarjeta"). Llamada mia: no hay vuelto posible
  sobre una tarjeta ya pasada. Con efectivo ya cargado, el descuento deja saldo negativo y el cobro da
  vuelto como siempre.
- Al cerrar la factura con `{ pedirDescuento: true, cliente }`:
  - guarda `selectedCliente`;
  - si el cobro ya tiene una linea de descuento: avisa "Ya hay un descuento en este cobro; quitelo
    para aplicar el del cliente" y no abre nada (llamada mia: reemplazar la linea automatica toca
    lineas ya guardadas);
  - si no, abre el `DescuentoDialog` de siempre con el tope del cliente (menos los descuentos por
    producto, como hoy). Asi se reutiliza todo el manejo de monedas.
  - Despues el cajero completa/ajusta el pago y aprieta F12 de nuevo.

### Diálogo de factura (`add-factura-legal-dialog`)

- Con `permitirDescuento` y un cliente con `id` elegido, F9 (y un boton "Descuento F9") cierra el
  diálogo **sin emitir** con `{ pedirDescuento: true, cliente }`. Sin cliente con id (factura sin
  guardar cliente, cliente nuevo no sincronizado): aviso y no hace nada.
- Con `clientePrecargado`: arranca con ese cliente cargado (como si se hubiera buscado el RUC).
- Antes de emitir: si `data.descuento` supera el tope que corresponde al cliente elegido en ese
  momento, no emite y avisa. Cubre el cambio de cliente entre el F9 y la emision.

### Donde rige el tope del cliente

- **Solo en la factura legal emitida desde el diálogo del cobro.** En cualquier otra venta con
  cliente (credito, factura silenciosa con `ClienteParaFacturaDialog`, delivery) rige el global, como
  hoy. Llamada mia: es lo que se pidio y no cambia ventas que hoy pasan.
- Un tope del cliente **menor** que el global es valido y, en ese flujo, manda (el campo es "el tope
  de este cliente", no "un extra").

### Validacion en el filial

- Va en **`saveFacturaLegal` del filial, antes de emitir** (antes de consumir timbrado, imprimir y
  mandar a SIFEN), no en `saveVenta`: un rechazo en `saveVenta` dejaria una factura emitida sin venta.
- Regla: el `descuento` de la factura (el del cobro, el que viene en `data.descuento`) no puede pasar
  el tope del cliente de la factura si tiene; si no, el global (si esta con tope). Si lo pasa,
  rechaza con mensaje claro y la factura no se emite.
- **Los descuentos por producto no entran en la validacion del filial.** Llamada mia: hoy el desktop
  a proposito solo avisa cuando ellos solos pasan el tope, y el filial no tiene que empezar a
  rechazar ventas que hoy pasan. El desktop sigue sumandolos al calcular el tope del F9, como hoy.
- Como los descuentos por producto llegan a la factura sumados en `descuento` (el cobro los precarga
  como una linea de descuento), el desktop manda aparte `descuentoCobro` en `FacturaLegalInput`
  (solo la parte del F9; campo de input, sin columna). El filial valida `descuentoCobro`; sin el
  campo (desktop viejo, factura silenciosa de `VentaGraphQL` ~587) no valida nada. Base del
  porcentaje: `totalFinal + descuento` (el total sin descontar, igual que el desktop).
- `saveVenta` no gana validacion nueva.
- Tolerancia de redondeo (moneda de la empresa, decimales de la moneda) para no rechazar por
  centavos; el desktop redondea hacia abajo (`topeDescuento`).
- El diálogo lee el tope del cliente que busca (central); el filial valida con su copia replicada.
  Justo despues de cambiar un tope puede haber un rechazo transitorio hasta que replique: se acepta
  (la replicacion es de segundos) y el mensaje lo deja claro ("tope del cliente: X%").

### Orden de despliegue

1. Filial (espejo de la columna).
2. Central (columna, input/mutation, GraphQL).
3. Desktop.

El desktop nuevo contra un filial viejo: el cliente llega sin el campo → se comporta como global.

## Que queda para el builder

- Mutation aparte vs. campo en `ClienteInput` (preferencia arriba).
- Texto exacto de mensajes y ubicacion del campo en `add-cliente-dialog`.
- Punto exacto de la validacion en el filial y la tolerancia de redondeo.
- Tests: `configuracion-cobro.model.spec.ts` (tope con cliente), spec del diálogo de factura (F9 y
  bloqueo al emitir), test del filial para la validacion, test del central para el permiso.
