# Reporte PDF de movimientos de productos

Rama `feature/operaciones-reporte-movimientos-producto` en central y desktop, desde `develop` (2026-12-28).

## Problema

En «Movimientos de stock» el botón «Generar Pdf» no hace nada ni avisa: `onGenerarPdf() { }` está vacío desde
2023 (`list-movimiento-stock.component.ts`), en stable, beta y develop. El central no tiene ese reporte.

## Qué hace

- PDF A4 con los filtros del **último Filtrar** (producto, fechas y horas, sucursales, tipos, usuario). Trae todos los
  movimientos, no solo la página visible.
- Encabezado: producto, filtros, quién y cuándo lo generó, cantidad de movimientos, stock actual de las sucursales
  elegidas y total del período por tipo (solo activos, igual que el resumen de la pantalla).
- Tabla agrupada por sucursal: fecha, tipo, cantidad, **saldo**, usuario, estado. Los inactivos salen tachados.
- **Saldo** = stock de esa sucursal después del movimiento. Cuenta todo el historial activo del producto aunque el
  filtro de tipo o usuario oculte movimientos: sumar solo lo filtrado daría un stock falso. Un inactivo no lo mueve.
- Avisos (uno solo, con el motivo): sin filtrar todavía, sin movimientos, más de 10.000 movimientos, error o corte.

## Decisiones

- **Una consulta** con `sum(...) over (partition by sucursal_id order by creado_en, id)` sobre el historial del producto
  hasta `fin`, y los filtros afuera. Medido en la base local: 0,85 s con el producto de más historial (917, 336.594
  filas), usando `movimiento_stock_producto_id_idx`. Sin índice nuevo.
- **Tope de 10.000 movimientos**: hay productos con 122.000 en un año. Al pasarse se rechaza pidiendo acortar el rango;
  nunca se recorta en silencio. Se detecta pidiendo una fila más que el tope.
- **COMPRAS**: el resolver usa `sucursalesVisibles` (#731), como el resumen.
- El PDF se abre con `ImpresionService.imprimir(..., soloPdf)`, como el de caja mayor.

## Auditoría del plan (2 ejes) y qué se hizo

| Hallazgo | Decisión |
|---|---|
| Limpiar, o Filtrar sin producto, no borraba `filtrosAplicados`: el PDF saldría del producto anterior | `null` en `vaciarResultados`, con test |
| «Todas» manda `[null]`; en SQL nativo una lista vacía o null rompe | El resolver las toma como «sin filtro» y el servicio siempre expande las listas |
| Si solo se pidió COMPRAS sin rol, la lista queda vacía | No consulta y avisa que no hay movimientos, con test |
| Los tests con repositorio simulado no prueban el saldo | `MovimientosConSaldoIT` contra PostgreSQL (`-Dit.movimientosConSaldo=true`) |
| El modelo de caja mayor retiene la conexión mientras arma el PDF | Sin `@Transactional` en el servicio |
| Aviso doble o sin motivo | El error llega a la pantalla, que avisa y devuelve `EMPTY` |
| Límite de reportes simultáneos (semáforo) | No se agrega: el diálogo de carga es modal y el tope acota cada uno. Ver la medición |
| El «Stock final» del detalle en pantalla corta la hora al minuto: dos movimientos del mismo minuto muestran el mismo stock, y a un inactivo le suma su cantidad | **Diferencia conocida**: el PDF acumula bien. El detalle no se toca acá |
| La pantalla exige `VER_INVENTARIO` en el menú y el central no lo exige en el listado | Igual que el listado: el reporte no da datos que hoy no se puedan consultar |

## Fases

1. **Central** — `reporteMovimientosProducto` en `movimiento-stock.graphqls` y `MovimientoGraphQL`; consulta en
   `MovimientoStockRepository`; `ReporteMovimientosProductoService`; `reports/movimientos-producto.jrxml`.
   Tests: contenido y totales, inactivos, tope, sin movimientos, texto impreso de la plantilla, COMPRAS oculta.
2. **Desktop** — query, servicio y `onGenerarPdf`. Tests: usa los filtros aplicados y no los del formulario, avisa sin
   filtro, un solo aviso con el motivo del central.

Sin migración, sin enum nuevo, sin variables de entorno, sin tabla replicada (filial: N/A, la pantalla lee del central).

## Datos nuevos

| Dato | Lo escribe | Lo lee |
|---|---|---|
| query `reporteMovimientosProducto` | `MovimientoGraphQL` | `MovimientoStockService.onImprimirReporte` (desktop) |

## Orden y reversa

Central primero en cada canal. Desktop nuevo con central viejo: la query no existe y se avisa el error; el resto de la
pantalla sigue igual. Volver atrás es desplegar la versión anterior: no hay cambios en la base.

## Verificación

- Batería del central y `npm run check` del desktop.
- Saldo del PDF contra SQL independiente (acumulado a mano y stock actual), con y sin filtro de tipo.
- Por pantalla: PDF correcto, sin filtrar, sin movimientos, tope superado, central apagado, reset.
- Central local con Flyway apagado: `develop` trae V312.1, que borra una tabla de la base local compartida.
- Sin verificar en local: tiempo con la carga de producción.

## Resultados (2026-12-28)

- Central: batería completa 5.022 tests, 0 fallos; después solo cambió el redondeo de los números, con los tests del
  reporte repetidos (18). `MovimientosConSaldoIT` 3/3 contra PostgreSQL.
- Desktop: build de producción sin errores y spec de la pantalla 9/9. Ese spec ya no corría en `develop` (el componente
  usa `inject()`): se arregló. Otros 4 specs ajenos no compilan en `develop` y siguen igual.
- Por pantalla, producto 147 en febrero de 2026: totales y stock iguales a la pantalla, y los saldos iguales a un cálculo
  aparte en SQL en 237 (todas), 44 (tipo y dos sucursales) y 23 filas (usuario).
- Avisos por pantalla: sin buscar, sin movimientos, 24.542 movimientos, después de Limpiar y con el central apagado.
- Peso: 9.417 movimientos = 206 páginas, 758 KB y 8,4 s, con el central en `-Xmx2g`.
- Auditoría del diff: autorización y contrato, sin hallazgos altos. Esquema: N/A, no hay migración.

## Logo de la empresa (2026-12-29)

Pedido de Franco tras aprobar el PDF. Usa `ImageService.getLogoReporte()`, como el reporte de solicitudes de pago: cada
instancia imprime su `logo.png`, y si no lo tiene el PDF sale sin logo. Probado por pantalla con el producto 147 y con un
nombre de dos renglones (6099).
