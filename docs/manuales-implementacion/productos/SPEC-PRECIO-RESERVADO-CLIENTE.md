# Precio reservado para clientes

Fecha: 2026-12-02 · Rama: `feat/precio-reservado-cliente` (central, filial, escritorio)

## Para qué

Poder vender una presentación, o un precio de una presentación, más barato a uno o más
clientes concretos sin que ese precio sirva para todos. Ejemplo: "UNIDAD a 10.000 solo para
el cliente X por convenio", mientras el resto paga 18.000.

Es algo **nuevo y opcional**. Si nadie reserva un precio, ningún flujo cambia: hoy no existe
ninguna reserva, así que todos los controles nuevos quedan sin efecto hasta que alguien
configure la primera.

## Decisiones tomadas por Diego

1. **Se carga normal y se controla al cobrar.** El cajero carga en el POS la presentación o el
   precio reservado como cualquier otro. Al cobrar, si en el carrito hay un precio reservado,
   el sistema avisa que ese precio es solo para ciertos clientes. Solo deja cobrar si:
   - es **venta por convenio** (crédito) a un cliente habilitado para ese precio, o
   - es **factura legal** con un cliente habilitado para ese precio.
   Sin cliente (consumidor final, cliente 0) o con un cliente no habilitado, no se cobra.
   El cajero cambia el precio o quita el ítem.

## Decisiones mías (corregibles)

2. **La reserva es por precio, no por presentación.** Una fila de `precio_por_sucursal`
   (presentación + tipo de precio) puede tener una lista de clientes. Reservar "la
   presentación entera" es reservar todos sus precios, así que no hace falta un segundo
   concepto.
3. **Un precio reservado no puede ser el principal.** El POS en modo `NOT` toma el principal
   automáticamente: si fuera reservado, se le cobraría a todos y se trabaría cada cobro. El
   central lo rechaza al reservar y al marcar principal.
4. **La selección automática del POS saltea los reservados.** En modo `MIXTO`/`ONLY` el POS
   elige el primer precio que coincide con los tipos configurados en la caja. Un precio
   reservado nunca entra así: solo se aplica si el cajero lo elige a mano de la lista de
   precios.
5. **La regla vive en la filial** (backend), al guardar la venta, antes de cualquier
   escritura, igual que `exigirConvenioSolo`. El aviso del POS es para que el cajero no se
   entere recién con el error, pero el control que vale es el de la filial.
6. **Si la lectura de reservas falla, la venta se rechaza con un mensaje claro.** Es al revés
   que `PrecioEspecialLector`, donde si falla se vende al precio global: acá dejar pasar
   abriría el precio barato a cualquiera. Es una sola consulta JDBC local, con índice, por los
   `precioVentaId` del carrito. Una falla ahí es tan improbable como la de cualquier otra
   lectura del guardado. Además, con el interruptor `precio.reservado.habilitado=false` se
   apaga el control sin deploy.
7. **El kiosco y los catálogos públicos no muestran precios reservados.**
8. **La ficha del producto en el central** muestra todos los precios, como hoy, con una marca
   "Reservado (N clientes)" en los reservados.

## Fuera de alcance

- Autorización de supervisor para usar un precio reservado con otro cliente.
- Vigencia (desde/hasta) de la reserva. Para cortarla, se quita al cliente o se desactiva la
  reserva.
- Precio distinto por cliente sobre el mismo precio: el precio es el de la fila; para otro
  valor se crea otro tipo de precio.
- Ventas de delivery y pantallas del central que no pasan por `saveVenta`. Igual reciben el
  mismo control en `saveVentaDelivery`, porque es barato y cierra la puerta.

## Enfoques considerados

| Enfoque | Qué implica | Veredicto |
|---|---|---|
| A. Cliente al empezar la venta | Botón "Cliente" en el POS y precios reservados visibles solo con el cliente elegido | Descartado por Diego: cambia cómo trabaja el cajero |
| **B. Carga libre y control al cobrar** | Sin cambios al cargar; aviso en el cobro y rechazo en la filial al guardar | **Elegido**: lo más simple y no toca el flujo actual |
| C. Repreciar al elegir cliente | Al elegir cliente en el cobro se recalcula el carrito | Descartado: el total cambia a último momento |

## Diseño

### Datos (central = publisher, filial = espejo)

Tabla nueva `productos.precio_cliente`:

| columna | tipo | notas |
|---|---|---|
| id | bigserial PK | |
| precio_id | bigint NOT NULL | FK `precio_por_sucursal(id)` ON DELETE CASCADE |
| cliente_id | bigint NOT NULL | FK `personas.cliente(id)`, `CHECK (cliente_id <> 0)` |
| activo | boolean NOT NULL default true | |
| usuario_id | bigint | FK usuario, ON DELETE SET NULL |
| creado_en | timestamp default now() | |

- `UNIQUE (precio_id, cliente_id)` e índice por `precio_id`.
- **Un precio está reservado si tiene al menos una fila activa.** Sin filas, es global (todo lo
  que existe hoy).
- Se replica como `MAIN_TO_ALL`, alta en `configuraciones.replication_table`. `personas.cliente`
  ya es `MAIN_TO_ALL`, así que todas las filiales tienen todos los clientes.
- **Migraciones con sufijo `.3`**, número = mayor usado en todas las ramas remotas + 1.
  **La de la filial (espejo, sin FK ni CHECK, todo nullable) se despliega ANTES que la del
  central**, igual que V104.1/V232.1: una filial sin la tabla corta toda su replicación
  entrante. `copy_data=false`: no se carga ninguna reserva hasta verificar que todas las
  filiales tienen la suscripción refrescada (`srsubstate='r'`).

### Central

- Entidad `PrecioCliente`, repositorio y servicio.
- GraphQL:
  - `clientesDePrecio(precioId)`
  - `reservarPrecioParaClientes(precioId, clienteIds)` (agrega)
  - `quitarClienteDePrecio(id)`
  - campos `PrecioPorSucursal.reservado` y `clientesReservadosIds` (los mismos que la filial, para que las queries del escritorio sirvan contra los dos)
- Permisos: los de editar precios (`PrecioSecurityService`).
- Validaciones:
  - no reservar un precio principal;
  - no marcar como principal un precio reservado (en `PrecioPorSucursalService`);
  - no reservar para el cliente 0.
- Kiosco/catálogo público: campo nuevo `Presentacion.preciosPublicos` (sin reservados); `precios` sigue devolviendo todos.

### Filial

- Migración espejo.
- `PrecioClienteFuente` (JDBC, fuera de Hibernate, como `PrecioEspecialFuente`):
  `reservas(precioIds) → Map<precioId, Set<clienteId>>`.
- `PrecioReservadoValidador.exigir(clienteEfectivo, items)`, que se llama en `saveVenta` y en
  `saveVentaDelivery` antes de la huella, junto a `exigirConvenioSolo`:
  - cliente efectivo = `ventaCreditoInput.clienteId` si es convenio; si no, `ventaInput.clienteId`;
  - si algún `precioVentaId` tiene reserva y el cliente efectivo es null, 0 o no está en su
    lista, lanza `GraphQLException`: «"<producto> – <presentación>" tiene un precio reservado
    para clientes con convenio. Cobrá por convenio o con factura a un cliente habilitado, o
    cambiá el precio.»
- Campo GraphQL `PrecioPorSucursal.reservado: Boolean` (y opcionalmente
  `clientesReservadosIds`), resuelto con una consulta por lote para que el POS pueda avisar.
- Interruptor `precio.reservado.habilitado` (default true) para apagar el control sin deploy.

### Escritorio

- **Ficha del producto → Precios** (`producto.component.html`): ícono nuevo "Clientes" en cada
  fila. Abre un diálogo con buscador de clientes, la lista de habilitados y la opción de
  quitar. La fila muestra la marca "Reservado (N)".
- **POS (`venta-touch`)**:
  - pedir `reservado` en las queries de precios;
  - excluir los reservados de la selección automática (`NOT`/`MIXTO`/`ONLY`, en los 3 lugares
    del componente);
  - en la lista de precios a mano, mostrar el precio reservado con una etiqueta "Convenio".
- **Cobro (`pago-touch`)**: si el carrito tiene ítems reservados y la forma de cobro no es
  convenio o factura con cliente habilitado, avisar y no enviar. Se vuelve a validar con los
  ids del cliente (`clientesReservadosIds`). El rechazo de la filial se muestra tal cual por si
  el aviso no lo atrapó.

## Orden de despliegue

1. Filial: migración espejo + validador (sin reservas, no cambia nada).
2. Central: tabla + API + alta en la publicación; refrescar suscripciones y verificar en
   todas las filiales.
3. Escritorio: diálogo de clientes + POS + cobro.

## Pruebas

- **Filial (unit):** validador con
  - sin reservas → pasa;
  - reservado + cliente 0 → rechaza;
  - reservado + convenio con cliente habilitado → pasa;
  - reservado + factura con cliente no habilitado → rechaza;
  - falla de lectura → rechaza;
  - interruptor apagado → pasa;
  - ítem sin `precioVentaId` → pasa.
- **Central (unit):** no reservar el principal, no hacer principal un reservado, permisos.
- **Caja gris en alpha:**
  - venta normal sin reservas (igual que hoy);
  - reservado en efectivo → aviso;
  - reservado por convenio con cliente habilitado → OK;
  - reservado con factura a otro cliente → rechazo.

## Queda para quien implemente

- Nombres finales de queries y componentes.
- Estilo de la etiqueta "Convenio" en el POS.
- La query exacta del kiosco que hay que filtrar.
