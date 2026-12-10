# Combos (canasta navideña): plan de implementación

Estado: **aprobado por Franco el 2026-12-07** (rol `EDITAR PRODUCTOS`; sin delivery en fase 1; conteo de canastas vendidas en fase 2).

## Qué resuelve

Un combo es una lista de productos con un código, por ejemplo `00001` para «Canasta navideña».
El cajero escribe o escanea ese código en el PDV y la venta se carga con **cada producto del
combo como una línea normal**. Cada línea descuenta su propio stock, lleva su IVA y sale en la
factura, igual que si se hubieran escaneado de a uno.

En la canasta va un ticket impreso con ese código.

## Decisiones (Franco, 2026-12-07)

| Tema | Decisión |
|---|---|
| Método | El código carga los ítems en el PDV. La alternativa, el combo como un solo producto, rompe la regla de una línea de venta por cada movimiento de stock (`VentaItemService.java:58-93` del filial) y mezcla tasas de IVA en una línea |
| Precio | La suma de sus productos, cada uno a su precio de la sucursal (incluido el especial). El moño y la bolsa son ítems del combo. No hay precio propio ni descuento |
| Código | Identifica el **tipo** de combo: todas las canastas iguales llevan el mismo, en todas las sucursales donde esté habilitado. Se reusa sin límite |
| Stock | Sigue en góndola hasta la venta. No hay reserva al armar la canasta |
| Sucursales | «Todas» o una lista, configurable, como el precio especial |

## Lo que existe hoy

- `Combo`, `ComboItem`, sus servicios, repos y GraphQL en **central y filial** vienen del esquema
  inicial, pero **las tablas `productos.combo` y `productos.combo_item` no existen en la base**:
  verificado en la bodega local, migrada al 05/12. Ningún cliente los usa (grep en el desktop: 0
  referencias). Se reescriben sin migrar datos.
- `producto.combo` (booleano): 302 en false y 8152 en null en la bodega local. **No se toca**: el
  combo de este plan no es un producto.
- La rama `origin/promocion` (junio 2025, sin PR, `V64.1`/`V65.1`) **no se usa**. El modelo por
  sucursal sale de `precio_especial_sucursal` (V232.1 central, V104.1 filial).
- PDV: el buscador (`pdv/layout/buscador/buscador.component.ts:187-213`) resuelve el código con
  `productoPorCodigo` **contra el filial** (`servidor=false`). Si no lo encuentra, abre el
  diálogo de búsqueda (l.130). Ítem: `crearItem` (`venta-touch.component.ts:1015`) elige
  presentación y precio y llama a `agregarConLote` (l.1023 en `develop`), y esta a `addItem` (l.1155).
- Impresión: `ThermalPrinterService.printBarcodeLabel(printer, data, tipo, legible, snackbar, nombre)`
  (`configuracion/thermal-printer/thermal-printer.service.ts:129`), solo Electron.

## Restricciones globales

- Migraciones con sufijo `.1`. Hoy las últimas en `develop` son la `V298.3` del central y la
  `V123.3` del filial, así que estas serían la **`V299.1`** del central y la **`V124.1`** del
  filial. Se vuelve a mirar antes de cada push.
- Las 3 tablas son **MAIN_TO_ALL**. El espejo del filial (PR 1) se despliega y se verifica en cada
  filial **antes** del central (PR 2). Mismo motivo que V232.1: una filial sin la tabla frena toda
  su réplica entrante.
- Seguridad (#177): las escrituras exigen rol por `PrecioSecurityService` en la primera línea del
  resolver. Rol: `EDITAR PRODUCTOS` (o ADMIN), decidido por Franco el 2026-12-07. La lectura alcanza con estar logueado.
- Sin enums nuevos.

## Modelo de datos

```sql
productos.combo          (id bigserial pk, codigo varchar not null unique, descripcion varchar not null,
                          activo boolean not null default true, todas_sucursales boolean not null default true,
                          usuario_id bigint, creado_en timestamp default now())
productos.combo_item     (id bigserial pk, combo_id bigint not null fk → combo on delete cascade,
                          presentacion_id bigint not null fk → productos.presentacion,
                          cantidad numeric not null check (cantidad > 0),
                          usuario_id bigint, creado_en timestamp default now(),
                          unique (combo_id, presentacion_id))
productos.combo_sucursal (id bigserial pk, combo_id bigint not null fk → combo on delete cascade,
                          sucursal_id bigint not null fk → empresarial.sucursal,
                          unique (combo_id, sucursal_id))
```

- El ítem guarda la **presentación**, no el producto: «vino x1 unidad» no es lo mismo que
  «vino caja x6». El precio sale de la presentación en la sucursal, como en el PDV.
- `combo_sucursal` solo se lee cuando `todas_sucursales = false`.
- **Espejo del filial = mismas columnas con los mismos nombres y tipos, PK `id` e índices; nada
  más.** Sin `CHECK`, sin FK y sin `UNIQUE`, como V104.1: las restricciones viven en el
  publicador, y un `UNIQUE` en la filial podría frenar el apply de un reemplazo. Si falta una
  columna, la suscripción se corta.
- **Guarda en las dos migraciones (A-H1):**
  - al inicio va un `DO $$` que hace `RAISE EXCEPTION` si `productos.combo` o
    `productos.combo_item` ya existen sin la columna `codigo` o `combo_id`;
  - el motivo: ninguna migración las crea, pero el filial nace de un dump (`baseline-version=1`)
    y no se puede asegurar que alguna base vieja no tenga la forma original. `IF NOT EXISTS` la
    taparía y se publicaría la tabla vieja;
  - la migración aborta y el deploy vuelve atrás solo. Sin `DROP`.
- `SET LOCAL lock_timeout = '5s'` en el central, como V232.1: las FK toman lock sobre
  `presentacion` y `sucursal`.
- Corte de emergencia: `UPDATE productos.combo SET activo = false WHERE activo;` en el central
  (se replica). Va en el `COMMENT ON TABLE`.

### Datos nuevos: quién escribe y quién lee

| Dato | Escribe | Lee |
|---|---|---|
| `combo.codigo` | `ComboService.save` (central), desde el diálogo del desktop | `comboPorCodigo` (filial) ← buscador del PDV; ticket impreso (desktop) |
| `combo.descripcion` | ídem | lista y diálogo del desktop; aviso del PDV; ticket impreso |
| `combo.activo` | ídem (alta, editar, desactivar) | `comboPorCodigo` (filial) filtra; lista del desktop |
| `combo.todas_sucursales` | ídem | `comboPorCodigo` (filial); diálogo del desktop |
| `combo_item.*` | `ComboService.save` (central) | `comboPorCodigo` (filial) → PDV agrega las líneas; diálogo del desktop |
| `combo_sucursal.*` | `ComboService.save` (central) | `comboPorCodigo` (filial); diálogo del desktop |
| `combo.usuario_id`, `creado_en` | `ComboService.save` | lista del desktop («creado por») |

## PR 1 — filial (se mergea y despliega PRIMERO)

Rama `feature/productos-combos` desde `develop`.

**F1. Espejo y lectura.**
- `V124.1__espejo_combo.sql`: las 3 tablas con `CREATE TABLE IF NOT EXISTS`.
- Reescribir `Combo` / `ComboItem` (sin `producto`, `valorTotal`, `intercambiablePorProducto`) y
  agregar `ComboSucursal`.
- Query `comboPorCodigo(texto: String): Combo`:
  - devuelve el combo activo con ese código si `todas_sucursales` o si tiene fila para la sucursal
    de la property `sucursalId`;
  - si no, `null`.
  - Sus ítems traen `presentacion` con el mismo resolver de precios que `productoPorCodigo`, con
    precio especial incluido.
  - Normaliza el texto con `upper(trim())` antes de comparar, porque el cajero puede tipear en
    minúsculas.
- **Código viejo que se borra o se edita (A1/H2). Ningún cliente lo usa: el grep en desktop,
  mobile-pwa y mobile da 0.**
  - Se borran las mutations y queries viejas de `ComboGraphQL` / `ComboItemGraphQL`,
    `ComboItemService`, `ComboService.findByProductoId`, `ComboItemRepository`, `ComboInput` y
    `ComboItemInput`. En el filial los combos no se escriben: llegan por réplica.
  - `PedidoItemResService.save` (restaurante): se saca el bloque `if (p.getProducto().getCombo())`
    y queda `super.save`. Hoy ese bloque ya falla, porque la tabla no existe y con `combo` null
    revienta por unboxing.
  - Se quitan los imports muertos de `CodigoResolver`, `ProductoIngredienteGraphQL`,
    `ProductoIngredienteService` y `ProductoIngredienteRepository`, los que existan en el filial.
  - Criterio de salida: `git grep -nw 'Combo\|ComboItem'` en `src` solo muestra lo nuevo, y
    `./mvnw clean verify` (la batería completa) da verde.
- Tests: `ComboLectorTest`. El combo inactivo no sale; con `todas_sucursales=false` sale solo en
  la sucursal listada; un código inexistente da `null`; un código en minúsculas encuentra el
  combo.

## PR 2 — central (después del checklist de filiales de su canal)

**C1. Migración y entidades.**
- `V299.1__combo.sql`: las 3 tablas con sus restricciones y los índices `combo(codigo)`,
  `combo_item(combo_id)` y `combo_sucursal(combo_id)`.
- 3 filas en `configuraciones.replication_table` como MAIN_TO_ALL, `ON CONFLICT DO NOTHING`, sin
  `ALTER PUBLICATION` (criterio de V232.1).

**C2. `ComboService.save(input)`, una transacción. Valida:**
- código no vacío, sin espacios y en mayúsculas;
- que el código no exista en **otro** combo ni en **ningún** `productos.codigo`, esté o no activo
  (A4). El PDV busca primero el producto (`findByCodigo` filtra por `producto.activo`, no por
  `codigo.activo`), así que un combo con el código de un producto nunca saldría. La comparación
  es sin distinguir mayúsculas;
- al menos un ítem, sin presentaciones repetidas y con cantidad > 0;
- cantidad **entera** salvo que el producto sea de balanza, porque `addItem` pasa a 1 una
  cantidad no entera;
- con `todas_sucursales=false`, al menos una sucursal.

Ítems y sucursales se guardan **por diferencia** (H3), no borrando todo y volviendo a insertar:
- se actualiza la cantidad de las presentaciones que siguen;
- se insertan las nuevas;
- se borran las que faltan, **antes** de insertar.

Con IDENTITY, Hibernate inserta en el `persist`, antes de los borrados que tiene pendientes: un
reemplazo completo choca con `unique (combo_id, presentacion_id)` en cuanto se conserva una
presentación.

También hay `deleteCombo`; nada de las ventas apunta al combo.

**C3. GraphQL.**
- Queries: `combos(texto, activo, page, size)` paginada y `combo(id)`.
- Mutations: `saveCombo` y `deleteCombo`, con el rol en la primera línea.
- Tests:
  - `ComboServiceTest`: una prueba por cada validación de C2, más «editar conservando una
    presentación y cambiando otra»;
  - `ComboGraphQLSeguridadTest`: sin el rol, se rechaza y no se escribe;
  - `ProductosControlRolMatrizTest`: se quitan las filas de `ComboItemGraphQL` y
    `saveCombo`/`deleteCombo` pasan a exigir el rol elegido. Hoy declaran solo ADMIN y la matriz
    exige exactamente lo declarado.

## PR 3 — desktop (último)

**D1.** Modelo, input, `graphql-query.ts` y un GQL por operación. `ComboService` sobre
`GenericCrudService`, contra el central para el ABM y contra el filial para `comboPorCodigo`.

**D2. Productos > Combos.** Lista con búsqueda y paginación (al filtrar vuelve a la página 1) y
diálogo de alta y edición:
- código, descripción, activo;
- «Todas las sucursales» o un selector de sucursales;
- ítems: buscar producto → presentación → cantidad;
- total informativo con la suma a precio principal.

El menú y los botones de guardar y borrar se gatean por rol con un flag calculado en `ngOnInit`.

**D3. Imprimir ticket** desde la lista: `printBarcodeLabel(impresora, codigo, 'CODE128', true, true,
descripcion)` y la cantidad de copias que se pida. En web avisa que es solo para escritorio.
Hay que confirmar que `printBarcodeLabel` acepta `CODE128`; si no, se agrega el tipo ahí.

**D4. PDV.**

*Buscador* (`buscador.component.ts`):
- Un solo método, `buscarComboOAbrirDialogo()`, reemplaza a las **3 salidas finales** que hoy
  llaman a `buscarProductoDialog()` (A3/H4): el `else` no pesable y las dos del camino pesable. No
  se engancha en el primer «no encontrado», así una etiqueta de balanza no paga un viaje extra.
- Solo consulta si el texto parece un código, sin espacios (`/^[A-Za-z0-9-]+$/`), y si **no**
  está activo `mostrarPrecios`. Un texto libre («coca») va directo al diálogo, como hoy.
- La consulta va con `{ networkError: { propagate: true, show: false }, graphError: { propagate:
  true, show: false } }` (A2/H4). Ante un error (filial sin la query, timeout o red) o un `null`,
  abre `buscarProductoDialog()` **sin avisos**. Nunca `avisarSinRespuesta`: el filial ya respondió
  al producto, así que decir «el servidor no responde» sería falso.
- Si encuentra el combo, emite `comboEvent({ combo, cantidad })` con la cantidad de
  `cantidadControl` (`3*00001` = 3 canastas), y la resetea a 1 como hace con un producto.

*Venta* (`venta-touch.component.ts`), **todo o nada** (H5):
- Se rechaza el combo entero, con un aviso que dice por qué:
  - si está activo `verificandoPrecios`, `pidiendoClienteParaFacturar` o `isDialogOpen`;
  - si la venta es un **delivery**: ahí cada `addItem` guarda en el servidor y un combo a medias
    quedaría persistido. En fase 1 el delivery carga los ítems a mano;
  - si **algún** ítem no tiene precio vendible en la sucursal. Se nombran los ítems y no se agrega
    ninguno: una canasta sin la bolsa es un error, no un aviso.
- La lógica de elegir el precio de `crearItem` se extrae a un método y la usan los dos caminos.
- Mientras se carga, una bandera `cargandoCombo` bloquea el buscador y el cobro, y se limpia en
  `finalize`.
- Los ítems se agregan **en serie**. `agregarConLote` y `addItem` reciben un `alTerminar?: () =>
  void` opcional que se llama en cada salida: lote elegido, lote automático, envase y rechazo.
  Así los diálogos de lote y de envase salen uno por vez. Los llamadores actuales no lo pasan, y
  para ellos nada cambia.
- Cancelar el diálogo de lote **no** frena el combo: el ítem entra con «Lote automático» (#429),
  como en una venta normal. Para sacar la canasta, el cajero borra las líneas.
- Aviso final: «Combo CANASTA NAVIDEÑA: N ítems agregados».

*Tests* (specs):
- armado de los `VentaItem` desde un combo: cantidades multiplicadas, y un ítem sin precio que
  rechaza el combo entero sin agregar nada;
- buscador: un error GraphQL, un error de red y un `null` abren el diálogo de búsqueda sin
  snackbar; un texto con espacio no consulta; con `mostrarPrecios` no emite.

Al final, `npm run check`.

## Prueba de punta a punta, por pantalla (antes de pedir PR)

Central en el 8081 y filial en el 8082 (sucursal 24, SIFEN apagado), con usuario MR y
`ng serve -c web`.

1. Crear el combo `00001` con 3 productos, uno de ellos de balanza o con lote si hay, y la bolsa.
   Rechazos:
   - código de un producto existente;
   - cantidad 1,5 en un producto que no es de balanza;
   - sin rol (por SQL, quitándoselo a un usuario de prueba).
2. Que llegue a la base del filial local. La réplica local se prueba con la copia `zz` del central
   (memoria «Probar replicación con copia zz»).
3. En el PDV:
   - `00001` carga las 3 líneas con el precio de la 24;
   - `2*00001` duplica las cantidades;
   - un producto con precio especial vigente cobra el especial.
4. Guardar la venta y verificar por SQL en el filial: un `movimiento_stock` VENTA por línea, con
   la cantidad correcta.
5. Pasar el combo a `todas_sucursales=false` sin la 24: el código no carga nada y abre el diálogo
   de búsqueda de siempre. Desactivarlo: lo mismo.
6. Imprimir el ticket en Electron por la cola de captura (avisar a Franco), escanearlo o tipearlo
   en el PDV.

Los datos de prueba se borran al final.

## Despliegue (esta sesión no lo ejecuta)

Igual que la sección «Despliegue» de `PLAN-PRECIO-ESPECIAL-SUCURSAL.md`, con las 3 tablas:

0. **Antes de mergear nada** (H1): `select to_regclass('productos.combo'),
   to_regclass('productos.combo_item'), to_regclass('productos.combo_sucursal')` en alpha, beta,
   farmacia, bodega y todas las filiales alcanzables. Tienen que dar los tres null; si alguno no,
   frenar y avisar a Franco.
1. Filial PR 1 a `develop`. Checklist por host: `to_regclass` de las 3 tablas y `124.1` en
   `flyway_schema_history`. La filial 26 está apagada a propósito.
   - **Por canal (A5):** el central de un canal no se despliega hasta que el PR 1 esté promovido
     a ese canal y verificado en todas sus filiales (`develop` → alpha, `release/beta` → las 6 de
     farmacia, `master` → las 18 de bodega). En alpha el alta a la publicación es automática a
     los ~2 min del arranque, así que las filiales alpha van primero.
2. Central PR 2. En alpha el alta a la publicación es automática; en farmacia y bodega es manual,
   sin el botón «Sincronizar publicaciones». Después, `REFRESH` y `srsubstate='r'` en cada filial.
3. Desktop PR 3 después del central de cada canal.

Ningún combo se carga antes de `srsubstate='r'` en todas: con `copy_data=false` no les llegaría
nunca.

## Fuera de alcance (fase 2, si se pide)

- Ticket o factura que muestre solo «Canasta navideña» en vez de los ítems. Solo serviría con un
  mismo IVA en todos los ítems.
- Trazabilidad en la venta (`venta_item.combo_id`) y reporte de ventas por combo. `venta_item`
  sube del filial al central, así que pediría espejo en los dos sentidos.
- Precio propio del combo o descuento.

## Sin verificar todavía

- Que el desktop separe central y filial con `servidor=false` (por la firma de
  `GenericCrudService.onGetAll`: `clientName: servidor ? "servidor" : null`). Se confirma en la
  prueba.
- Que `printBarcodeLabel` imprima un CODE128 legible en la PRT80 de la filial.
- Que un producto creado **después** con el mismo código que un combo lo tape. C2 solo lo
  controla al guardar el combo. Queda como límite conocido: la lista de combos del desktop lo
  puede marcar en fase 2.
- Que las tablas no existan con otra forma en alguna base real: se verifica en el paso 0 del
  despliegue, y la guarda de la migración aborta si existen.

## Registro de la auditoría (paso 5), 2026-12-07

Dos auditores corrieron sin verse entre sí: eje A (contrato y propagación) y eje B
(reversibilidad y estado). Ninguno encontró bloqueantes, y no se contradijeron.

| Hallazgo | Qué se hizo |
|---|---|
| A1 / H2: el código viejo (restaurante, imports, matriz de roles) usa `Combo` y no compilaría | F1/C1 listan cada archivo; criterio de salida: grep + batería completa |
| A2 / H4: el filial sin la query muestra un snackbar rojo; un error de red bloquearía el diálogo | Consulta sin avisos; ante error o `null`, abre el diálogo |
| A3: balanza, texto libre y `mostrarPrecios` | Se engancha solo en las 3 salidas finales, con texto con forma de código y sin `mostrarPrecios` |
| A4: el criterio de colisión con productos era el equivocado; mayúsculas | Contra todo `productos.codigo`; `upper(trim())` en el filial |
| A5 / N3: orden por canal | Paso 1 del despliegue |
| H1: `IF NOT EXISTS` tapa una tabla vieja con otra forma | Guarda `DO $$` en las dos migraciones + paso 0 del despliegue |
| H3: el reemplazo de ítems choca con el `unique` | Guardado por diferencia + test |
| H5: combo cargado a medias (lote asíncrono, cobro durante la carga, ítem sin precio, delivery) | Todo o nada, bandera `cargandoCombo`, `alTerminar` en serie, sin delivery en fase 1 |
| N1 `lock_timeout`, N2 corte de emergencia, espejo sin `UNIQUE` | En «Modelo de datos» |

## Desvíos de la implementación

- **F1 (filial, `780810a6`)**: el plan pedía `ComboLectorTest`. El filtro (activo, sucursal,
  mayúsculas) vive en la consulta SQL, que un test con mocks no ejerce. Quedó así:
  - `ComboServiceTest` cubre la normalización del código y la sucursal propia;
  - el filtro se probó en runtime contra `general@5551`, con 4 combos de prueba: todas,
    solo 24, solo 1 e inactivo, y un código en minúsculas. Los datos se borraron.
- **C3 (central)**: no hay `ComboGraphQLSeguridadTest` aparte. Lo cubren dos cosas:
  - `ProductosControlRolMatrizTest` exige `EDITAR PRODUCTOS` o ADMIN en `saveCombo` y
    `deleteCombo`, rechaza sin rol y con roles ajenos;
  - en runtime, `PRUEBANR` (sin ese rol) no pudo guardar ni borrar.

## Fase 2 — ticket completo del combo (Franco, 2026-12-07)

Pedido: el ticket que se pega en la canasta tiene que parecerse al de venta, con los productos, sus
cantidades, el total en guaraníes, reales y dólares, y abajo el código para el PDV.

- **El central arma el ticket** en ESC/POS (`ComboTicketEscPos` + `ComboTicketService`), como los
  demás comprobantes de «Imprimir desde esta PC»: `ticketEscpos(tipo: COMBO, id, sucId: 0)`. Logo,
  columnas de 32 y formato de montos del ticket de venta. Sin migración.
- **Precio**: el principal de cada presentación al momento de imprimir. El ticket lo dice («Precios
  al dd-MM-yyyy. En caja se cobra el precio del día»): puede quedar semanas en la canasta.
- **Reales y dólares**: total Gs / cambio de la moneda (`moneda.cambio` por denominación REAL y
  DOLAR), la misma cuenta que el PDV para sus totales. Sin cotización sale «-».
- **Código**: CODE128 sin HRI y el código grande debajo (Franco eligió barras sobre QR: todo lector de
  PDV las lee). Ancho de barra 3 si entra en 58 mm, si no 2. La prueba en papel del 07/12 en la PRT80
  se leyó con el lector.
- **Desktop**: el botón de imprimir de la lista pide el ticket una vez y lo imprime N copias por la
  impresora USB local (`ImpresionPosService.imprimir`); ya no usa la etiqueta de código de barras ni
  `printers.ticket`. Solo en Electron.
- **Seguridad**: solo sesión, igual que la lista de combos: muestra precios de venta, nada más.
- **Prueba**: `ComboTicketEscPosTest` (texto, totales, sin cotización, CODE128, ancho de barra). Por
  la API real: combo creado con `saveCombo`, `ticketEscpos COMBO` devolvió 4064 bytes y salió por la
  `frc-ticket`. El botón dentro de Electron no se probó (no se levantó `npm start`).

## Fase 3 — el combo en la venta (Franco, 2026-12-08)

Pedido: que la lista de ventas de la caja muestre agrupados los ítems que entraron por un combo.
Antes, en la prueba del PDV, el código del combo pasó a **solo números**: el lector escribía el
guion como apóstrofo con el teclado en español (`ZZ-TICKET1` → `ZZ'TICKET1`).

### Datos

`operaciones.venta_item.combo_id BIGINT` (null = ítem suelto) y `combo_cantidad INTEGER` (cuántos
combos cargó el cajero; null en un ítem suelto), central `V300.1` y filial `V125.1`.
**Sin FK** en ninguno: `venta_item` sube del filial y `combo` baja del central; una FK frenaría la
réplica en el sentido que fuere. Sin índice: hoy solo lo lee el borrado de un combo (abajo).

### Orden de despliegue — al revés que las tablas de combos

`venta_item` sube por `filial<N>_pub`, **sin lista de columnas**: un filial con la columna la
publica y un central sin ella deja la suscripción en crash-loop. Mismo caso que `precio_moneda_id`
(central V260.5 → filial V110.5). Queda:

1. Filial PR 1 (espejo de combos), como antes.
2. Central PR 2 (combos + `V300.1`).
3. **Filial PR 4** (`feature/productos-combos-venta`: `V125.1` + `comboId` en el input), después
   del central de su canal.
4. Desktop PR 3, después del filial PR 4 de su canal: manda `comboId` solo en los ítems de un
   combo (clave omitida si es null), así que con un filial viejo solo fallaría una venta con combo.

### Cambios

- **Filial**: columnas, `VentaItem.comboId`/`comboCantidad`, `VentaItemInput` (`.graphqls`); se
  guardan en `saveVentaItem` (`comboCantidad` solo si hay `comboId`).
- **Central**: columnas, `VentaItem.comboId`/`comboCantidad`; `type VentaItem` gana `comboId` y
  `combo` (resolver por id; un combo borrado da null). `borrar` rechaza un combo ya vendido («desactivalo»): con el
  id colgado la lista perdería el nombre.
- **Desktop**:
  - `armarItemsDeCombo` marca cada ítem con `comboId` y `comboCantidad`; `toInput` manda las dos
    claves solo si `comboId` no es null (un filial viejo no rechaza el input de un ítem suelto).
  - El carrito **no junta** una línea de combo con una suelta del mismo producto y precio (sí dos
    del mismo combo, sumando `comboCantidad`): si no, el combo absorbería el producto suelto.
  - Los combos de una venta salen de una consulta aparte, solo del central
    (`ventaItemListPorVentaId { id comboId combo {...} }`): `ventaPorId` también se usa contra el
    filial (últimas ventas), que no tiene `combo` en el tipo. La lista de ventas de la caja
    ordena los ítems por grupo (cada combo junto, en el orden en que apareció) y antes de cada
    grupo muestra una fila «COMBO <descripción>» con su subtotal. La agrupación se calcula al
    cargar el detalle (`agruparItemsPorCombo`, sobre copias: los objetos de Apollo están
    congelados), no desde el HTML. El detalle de la lista de movimientos de stock agrupa igual.
    Los ítems del combo llevan una franja roja a la izquierda y el título va subrayado en rojo.

### Reporte de ventas de un combo

Botón «Ventas» en la lista de combos (EDITAR PRODUCTOS): `comboVentas(id, inicio, fin)` del central
devuelve por sucursal los combos vendidos, los tickets y el total (suma de `cantidad × precio` de
sus líneas, sin el descuento del cobro). Combos por venta = `max(combo_cantidad)`; solo ventas
`CONCLUIDA` e ítems activos; el fin es inclusivo (se consulta hasta el día siguiente); rango de
hasta un año. El diálogo filtra por sucursal sin volver al servidor.

### Límites

- Las ventas de combos anteriores a `combo_cantidad` cuentan 0 combos en el reporte (sí suman ticket
  y total).
- Ventas anteriores y deliveries (no aceptan combos) no tienen `combo_id`.
- Cada movimiento de stock sigue siendo por producto; la agrupación es solo de la vista.

## Fase 4 — precio propio del combo (Franco, 2026-12-08)

Decisión de Franco: **precio fijo**. El combo tiene un precio (null = la suma de sus productos, como
hasta ahora) y el PDV lo cobra repartiendo la rebaja entre sus líneas.

### Cómo se cobra: precio cobrado por línea, no descuento por ítem

- `venta_item.descuento_unitario` no se lee igual en todos lados: el ticket simple lo resta, pero la
  factura silenciosa y la con DE facturan `venta_item.precio` («el precio que cobró el PDV»). Con
  descuento por ítem, ticket y factura mostrarían importes distintos. Y el descuento de la venta
  vive en el cobro (CLAUDE.md del filial).
- Por eso cada línea del combo se guarda con su **precio cobrado** rebajado en `venta_item.precio`
  y conserva el precio de lista en `precio_venta_id`. Es el camino que ya respetan factura, DE,
  ticket, lucro y el reporte de ventas del combo. Sin cambios en el filial salvo el espejo.
- Reparto (`repartirPrecioCombo`, desktop, con spec): precio unitario de cada ítem =
  `floor(lista × precio / suma)`, mínimo 1; el resto de guaraníes va a un ítem de cantidad 1 (o se
  reparte por cantidades). Si no cierra exacto (todos con cantidad > 1), se cobra hasta unos pocos
  guaraníes menos, nunca más.
- **Si la suma del día es menor o igual al precio fijo, se cobra la suma** (el combo nunca sale más
  caro que suelto) y el PDV avisa.
- **Solo en guaraníes**: si el PDV cobra en otra moneda o algún ítem tiene precio en otra moneda, se
  cobra la suma y el PDV avisa. shortcut: ampliar si aparecen combos con precios en USD.
- Una línea de combo **no se parte en presentación caja**: el reparto es sobre la presentación del
  combo, y la caja traería otro precio. El stock se descuenta igual, en unidades.

### Datos

`productos.combo.precio NUMERIC` (null = suma), en `V299.1` y en el espejo `V124.1`: ninguna está
pusheada, así que no suma migraciones ni cambia el orden de despliegue.

### Cambios

- **Central**: entidad, input y `.graphqls`; precio entero > 0 si viene. El ticket impreso muestra
  la suma de los productos, el ahorro y el **precio del combo** (y Rs/Ds sobre ese precio) solo
  cuando es menor; si no, solo «Total Gs» con la suma. Sin aviso al pie: un separador entre los
  precios y el código de barras (Franco).
- **Filial**: entidad y `type Combo.precio` (lo pide `comboPorCodigo`).
- **Desktop**: campo «Precio del combo» en el diálogo con la suma actual y el ahorro; columna
  «Precio» en la lista, marcada si la suma del día ya no lo supera; el PDV reparte el precio.

### Verificación (2026-12-08)

- PDV local: combo 900001 a 40.000 (suma 45.500) cargó 9.670 × 2 + 14.067 + 6.593 = 40.000; la venta
  guardó el precio cobrado en `venta_item.precio` y el de lista en `precio_id`, descuento 0.
- SIFEN PROD: factura 001-001-0037422 (número reservado en la filial 24 de producción) con esos
  precios y total 40.000, **aprobada 0260 y cancelada 0600** (evento 90581841).
