# Origen de la asignación del lote en la venta

Issues: central #798, filial #321, desktop #895 (parte de lotes flexibles, #429).

**Objetivo:** saber en cada venta con lote quién decidió el lote, y poder listarlo por cajero y por día.

## Decisiones

Columna `operaciones.movimiento_stock_lote.origen_asignacion VARCHAR(20)`, nullable, sin backfill:

| Valor | Cuándo | Quién lo informa |
|---|---|---|
| `ELEGIDO` | el cajero marcó o tipeó el lote | desktop, por lote |
| `SUGERIDO` | confirmó el lote premarcado sin tocarlo | desktop, por lote |
| `UNICO` | había un solo lote, no se abrió el selector | desktop, por lote |
| `AUTOMATICO` | cerró el selector sin elegir; asignó FEFO | desktop (`loteAutomatico = true`) |
| `COMPLETADO` | FEFO / SIN LOTE cubrió lo que faltaba, sin que nadie cerrara el selector | filial |
| `NULL` | fila vieja, desktop viejo, o movimiento que no es venta | — |

`SUGERIDO` no está en el pedido original: el selector abre con el lote más próximo a vencer marcado, y
sin este valor confirmar sin mirar contaría como `ELEGIDO`.

- El origen va **por lote**: una línea puede juntar cargas con orígenes distintos. Mismo lote con dos
  orígenes: queda el más dudoso (`SUGERIDO` > `UNICO` > `ELEGIDO`).
- No cambia qué lote sale ni cuánto: FEFO, saldos y bloqueos quedan igual. El origen solo se anota.
- El desktop manda las claves nuevas solo en productos con control de lote.

## Replicación

La tabla viaja en los dos sentidos: la venta sube por `filial<N>_pub` y las compras, transferencias y
ajustes bajan por `central_..._filial<N>_pub`. Una columna que el publicador tiene y el suscriptor no,
corta la suscripción (`missing replicated column`). Sin más, no hay orden de despliegue sin corte.

Solución: la migración del central deja sus publicaciones de bajada con **lista de columnas** (las de
hoy). `origen_asignacion` solo sube, que es lo único que hace falta: la escribe la filial.

PostgreSQL no admite lista de columnas con `REPLICA IDENTITY FULL` (rechaza UPDATE y DELETE), así que la
tabla pasa en el central a identidad por clave primaria `(id, sucursal_id)`. `LogicalReplicationService`
no debe volver a ponerla en FULL.

Probado en un PostgreSQL 18 aparte, con dos bases y suscripciones cruzadas.

**Orden de despliegue: central → filiales → desktop.** El central puede ir cualquier día antes.

## Tareas

1. Central: V307.3, entidad, enum, GraphQL, protección de la identidad, tests.
2. Central: consulta `lotesAsignadosEnVentas` (fechas, sucursal, cajero, orígenes), paginada; mismo
   permiso que `lotesDeVenta`. `lotesDeVenta` suma el origen.
3. Filial: V126.3, entidad, enum, input, `VentaLoteService`, GraphQL de lectura, tests.
4. Desktop: origen en el selector y en el carrito, input, detalle de la venta, tests.
5. Prueba en pantalla con las bases locales y replicación.

## A vigilar

- Desktop viejo contra filial nueva: vende igual, origen `NULL`.
- Reasignación por edición del ítem: el desglose se rehace con lo que mande esa edición.
- Anular desde el central una venta de la filial no borra el origen.
- Lote elegido sin saldo suficiente: lo elegido `ELEGIDO`, el resto `COMPLETADO`.
- Una columna futura de esta tabla que deba bajar a las filiales hay que sumarla a la lista.
