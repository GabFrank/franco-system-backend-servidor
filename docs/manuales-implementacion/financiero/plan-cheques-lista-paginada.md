# Plan: tablero de cheques sin rango obligatorio, con chips de estado y paginado

Rama `feature/financiero-cheques-lista-paginada` en central y desktop (pedido de Franco, 2026-12-12).

## Qué se pide

1. La lista de cheques carga sin depender del rango de fecha.
2. El estado de cada cheque se muestra como chip de color, para ver de un vistazo los pagados (cobrados).
3. La lista se pagina.

Decisiones de Franco (12/12): **paginar en el central** (página + total, sin el tope de 500) y **el rango queda
opcional y vacío al abrir** (los atajos y «Fecha de» siguen sirviendo para acotar).

## Estado actual (develop)

- Desktop `cheques-dashboard`: abre con «hoy por emisión», manda siempre `desde`/`hasta`; un Nº buscado usa el rango
  2000–2100 (#767). Tabla `MatTableDataSource` con `matSort` del lado del cliente, sin paginador; estado en texto.
- Central `chequesDashboard(desde: String!, hasta: String!, …): [Cheque]`, tope 500 (`TOPE_TABLERO`), del más nuevo al
  más viejo. `chequesResumenPorDia` (el KPI «Total del filtro») pasa por el mismo `filtrar` con tope: con más de 500
  cheques en el filtro, el KPI suma de menos.
- Otro llamador: `numeros-inutilizados-dialog` usa `onGetChequesDashboard` con rango 2000–2100. **No se toca.**
- La PWA y `mobile` no usan estas queries (grep 12/12).

## Diseño

### Central (PR primero)

- Fechas nulas: **el servicio las reemplaza por topes fijos** (`desde` nulo → 1900-01-01, `hasta` nulo → 9999-12-31),
  como ya hace `saldosPorChequera`. El `where` del repositorio no cambia: nada de `:desde is null` con un
  `LocalDateTime` nulo, que en PostgreSQL puede fallar por tipo indeterminado (auditoría, eje A M2 / eje B 4). Efecto
  buscado: con «Fecha de Cobro» y sin rango quedan solo los cobrados (sin fecha de cobro no entran), igual que hoy.
- `ChequeRepository`: el `from … where` del tablero pasa a una constante compartida. `filtrarTablero` conserva su
  `order by` (exacto primero, `c.id desc`) para el diálogo de inutilizados.
- Nuevo `paginarTablero(...)` → `Page<Cheque>`: el mismo `where` con `left join` a chequera y proveedor→persona (N a 1:
  no duplica filas; un join interno perdería los cheques sin proveedor), `order by` **solo** con el «Nº exacto
  primero» (así `:exacto` queda en la query y Spring lo enlaza), y `countQuery` explícito sin joins ni orden. Spring
  agrega el `Sort` del `Pageable` después del `order by` con `, `: por eso el `c.id desc` **no** va en la query sino al
  final del `Sort` (si fuera en la query, la columna elegida nunca ordenaría: id es único).
- `ChequeDashboardService.paginar(filtro, page, size, orden, direccion)`: arma el `Sort` con `JpaSort.unsafe` (Spring
  rechaza expresiones y alias de join en un `Sort` común) a partir de una lista cerrada: `numero` → `c.numero`,
  `chequera` → `ch.nombre`, `beneficiario` → `upper(coalesce(c.beneficiario, pe.nombre))`, `fechaEmision` →
  `coalesce(c.fechaEntrega, c.creadoEn)`, `fechaPago` → `c.fechaPago`, `estado` → `c.estado`, `monto` → `c.total`; y
  siempre `c.id desc` al final. Columna desconocida o vacía = del más nuevo al más viejo. `page` < 0 → 0; `size` se
  **recorta** a 1..5000 (5000 = exportar a Excel).
- `resumenPorDia` sin tope: `filtrar` recibe el `Pageable` (método interno) y el resumen pasa `Pageable.unpaged()`. El
  KPI suma todo el filtro, **también en un desktop viejo** (antes sumaba hasta 500: corrección, va en el PR).
- GraphQL (aditivo):
  - nueva `chequesDashboardPage(desde: String, hasta: String, cuentaBancariaId, chequeraId, tipoFecha, estados, texto,
    proveedorId, page: Int = 0, size: Int = 25, orden: String, direccion: String): ChequePage` (el tipo ya existe);
  - `chequesResumenPorDia`: `desde`/`hasta` pasan de `String!` a `String` (un cliente viejo que las manda sigue igual).
  - `chequesDashboard` no cambia.
- Seguridad: `seg.requireVer()` como primera línea del resolver nuevo; sumarlo a `RolTesoreriaCajaMatrizTest`.
- Sin migración, sin enum nuevo, sin tablas replicadas.

### Desktop (PR después, mismo canal)

- Rango vacío al abrir y al «Restablecer»; una punta vacía = sin límite de ese lado (ya no se completa con la otra ni
  con hoy). Con un Nº buscado, sin rango (en vez de 2000–2100). Los saldos del sidebar siguen con «hasta» = la punta
  del rango o hoy.
- Paginación con la clase de la casa `PaginacionLista` + `<mat-paginator [paginacion]="pag">` (25/50/100). Filtro
  nuevo, Buscar, Restablecer u orden nuevo → página 1 (`pag.filtrar()`); cobrar/anular → misma página
  (`pag.recargar()`).
- Orden por columna en el central: `(matSortChange)` guarda columna y dirección y vuelve a página 1. Se quita el
  `sortingDataAccessor` del cliente (ordenaba solo la página).
- «Números inutilizados» (lista que no viene del central paginado): misma `PaginacionLista`, cortando la lista en el
  cliente.
- Exportar a Excel: pide al central todo el filtro (`size` = total, tope 5000) en el orden elegido, no solo la página,
  con el filtro del momento del clic. Con más de 5000 avisa que el Excel lleva los primeros 5000.
- Chips de estado en la columna Estado, con el estilo `.chip-estado` de `ingresar-retiro-caja-mayor-dialog` (fondo
  tenue, borde y texto del color, punto). Color precalculado en `toRow` (nada de funciones en el HTML):
  Cobrado verde · Diferido azul · Al día sin cobrar naranja · Anulado rojo · Inutilizado gris. Los anulados siguen
  atenuados.
- Fallo de lectura: el aviso «No se pudieron leer los cheques» sigue saliendo (`alFallar` de `PaginacionLista`).

### Tabla de datos nuevos

| Dato | Escribe | Lee |
|---|---|---|
| `orden` / `direccion` | `ChequesDashboardComponent.onSortChange` | `ChequeDashboardService.paginar` |
| `page` / `size` | `PaginacionLista` (paginador) | `ChequeDashboardService.paginar` |
| `ChequeRow._chipColor` / `_chipBg` | `ChequesDashboardComponent.toRow` | `cheques-dashboard.component.html` |

## Fases

1. **Central** — repositorio + servicio + resolver + `.graphqls` + tests. Commit `feat(financiero): …`.
   Tests: `ChequeDashboardServiceTest` (el `Sort` armado por columna y dirección, desconocida → id desc, `size` y `page`
   recortados, fechas nulas → topes, el resumen pasa `Pageable.unpaged()` y la lista paginada el `PageRequest`),
   `ChequeDashboardGraphQLTest` (filtro con fechas nulas), `RolTesoreriaCajaMatrizTest` (rechaza la query nueva sin rol).
   Batería: `./mvnw clean verify -B -DskipFlyway=true` (en copia fuera del workspace, por jdtls).
2. **Desktop** — `graphql-query.ts` (query nueva y `chequesResumenPorDia` con `$desde`/`$hasta` opcionales), GQL nuevo,
   `cheque.model.ts` (`ChequeDashboardFiltro.desde/hasta` opcionales), `cheque.service.ts`, componente + HTML/SCSS + specs. Commit `feat(financiero): …`.
   Specs: actualizar `cheques-dashboard.component.spec.ts` y `cheques-dashboard-busqueda.spec.ts` (rango nulo por
   defecto, Nº sin rango, orden → página 1, chip por estado). Gate: `npm run check`.

## Prueba de runtime (local)

Central 8081 (perfil dev) + desktop `ng serve -c web`, usuario MR, base local `bodega` (64 cheques: 5 diferidos,
52 anulados, 7 cobrados):

- abrir Cheques: se ven todos, del más nuevo al más viejo, página 1 de 25, total 64;
- pasar de página, cambiar tamaño, ordenar por Nº/monto/emisión/estado/chequera/beneficiario (y ver que cambia el
  orden de todo, no solo de la página);
- chips: cobrados en verde, diferidos azul, anulados rojo atenuado;
- rango (atajo «Este mes», un rango a mano, solo «desde»), Fecha de Pago/Cobro, estado, chequera, texto, Nº;
- «Números inutilizados» paginado; Exportar con más filas que una página; Restablecer;
- cobrar/anular un cheque (datos locales; se restauran por SQL al final) y que quede en la misma página;
- fallo de lectura (central apagado) → aviso; número inutilizado: el diálogo de chequeras sigue encontrando el cheque.

## Riesgos y qué queda sin verificar

- El `Sort` que Spring agrega después del `order by` del exacto (no hay test de repositorio en CI): se verifica en
  runtime con cada columna y las dos direcciones.
- El orden por estado es alfabético por el nombre guardado (`varchar`: ANULADO, COBRADO, DIFERIDO, EMITIDO), no por la
  etiqueta que muestra el desktop.
- Exportar 5000 filas serializa relaciones lazy (chequera, cuenta, proveedor, usuario): se mide en la prueba con la
  base local; si tarda, `@EntityGraph` en `paginarTablero`.
- Volumen en producción no medido (el clasificador no deja consultar prod); `resumenPorDia` sin tope carga todos los
  cheques del filtro: hoy son cientos.
- Orden de despliegue: **central primero, en todas las instancias del canal** (los deploys son manuales por instancia),
  y recién después el desktop. Un desktop nuevo contra un central viejo pierde la lista (no existe
  `chequesDashboardPage`) y el KPI (`chequesResumenPorDia` sin fechas). Un desktop viejo contra el central nuevo sigue
  igual. Va escrito en los dos PRs.

## Auditoría del plan (paso 5)

| Hallazgo | Qué se hizo |
|---|---|
| A-M1 / B-3: el `Sort` de Spring va después del `order by` de la query; con `c.id desc` en la query la columna nunca ordena; expresiones sin `JpaSort.unsafe` las rechaza | `paginarTablero` solo con el exacto en el `order by`; `Sort` con `JpaSort.unsafe` y `c.id desc` al final |
| A-M2 / B-4: `:desde is null` con `LocalDateTime` nulo | Topes fijos en el servicio (A proponía `cast(:desde as timestamp)`; se eligió la de B, que no toca el `where`) |
| A-m1 / B-5: orden por estado | Corregido: alfabético por nombre |
| A-m2: GQL de `chequesResumenPorDia` y `ChequeDashboardFiltro` con fechas obligatorias en el desktop | Nombrados en la fase 2 |
| A-m3 / B-2: desktop nuevo contra central viejo pierde lista y KPI; el KPI de un desktop viejo deja de topar en 500 | En «Riesgos» y en los PRs |
| A-m4: `""` como fecha | Con los topes del servicio, `""` → sin límite en la query nueva; la vieja no cambia |
| A: `size` fuera de rango sin definir; test del `unpaged` | Se recorta; test agregado |
| B-7: `filtrar(Filtro)` fija `PageRequest` | Método interno con `Pageable` |
| B-8: export de 5000 con lazy y truncado sin aviso | Medir en la prueba; aviso arriba de 5000 |
| B-9: export fuera de `PaginacionLista` | Filtro del momento del clic |
