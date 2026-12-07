# Precio reservado para clientes — Plan de implementación

> **Para agentes:** SUB-SKILL REQUERIDO: superpowers:subagent-driven-development (recomendado) o superpowers:executing-plans. Los pasos usan checkbox (`- [ ]`).

**Objetivo:** un precio de una presentación se puede reservar para uno o más clientes. Se carga normal en el POS y solo se cobra por convenio o con factura legal a un cliente habilitado.

**Arquitectura:**
- Tabla `productos.precio_cliente`: la escribe el central y baja `MAIN_TO_ALL` a las filiales.
- La filial valida al guardar la venta con una lectura JDBC fresca. Además expone `reservado` / `clientesReservadosIds` en `PrecioPorSucursal` desde un snapshot de 60 s, para el aviso del POS.
- El central administra las reservas y expone los mismos campos, para que las queries del escritorio sirvan contra los dos backends.

**Stack:** Spring Boot 2.7 / Java 11 / graphql-java-kickstart / Flyway 5 / PostgreSQL; Angular 15 (escritorio); Angular + Vite (PWA).

**Spec:** `docs/manuales-implementacion/productos/SPEC-PRECIO-RESERVADO-CLIENTE.md` (central).

## Restricciones globales

- **Migraciones:**
  - central `V291.3__precio_cliente.sql`;
  - filial `V119.3__espejo_precio_cliente.sql`;
  - sufijo `.3`, nunca `.5`;
  - antes de crear cada archivo, revisar de nuevo el mayor número en todas las ramas remotas.
- **Orden de despliegue:** filial → central (y refresco de suscripciones con `srsubstate='r'` en todas) → escritorio y PWA.
  - El escritorio pide campos nuevos a la filial: un POS nuevo contra una filial vieja rompe la query.
- **Ramas:** `feat/precio-reservado-cliente` en el **checkout principal** de cada repo:
  - central: `~/Documentos/angular/franco-system-backend-servidor`;
  - filial: `~/Documentos/franco-system-backend-filial`;
  - escritorio: `~/Documentos/angular/frc-sistemas-integrados-angular`;
  - PWA: `~/Documentos/angular/frc-mobile-pwa`.
- **Sin PR ni push** hasta que Diego lo pida. Commits locales sí. No commitear `application.properties`.
- **Compilación y tests:**
  - `./mvnw` del central borra `target/`: compilar y testear en un worktree aparte, copiado del checkout (`git worktree add --detach` + `git diff | git apply` + archivos nuevos), y borrarlo al terminar.
  - Escritorio: verificar con `npm run check` (Karma está roto), no lanzarlo si Diego tiene `ng serve` corriendo.
  - PWA: Node 20 (`nvm use 20` en la misma línea).
- **No levantar servidores** salvo para la caja gris final, y apagarlos al terminar.
- **Textos:** en español. Mensaje de rechazo exacto (filial y POS):
  `«<producto> - <presentación>»: precio reservado para ciertos clientes. Cobrá por convenio o con factura a un cliente habilitado, o cambiá el precio.`
  (varios ítems: las descripciones distintas separadas por `, ` antes de los dos puntos).

## Foco de revisión

1. **Otros caminos que ponen `principal=true`** en el central (por ejemplo, al elegir el principal se apagan los demás con un update en bloque): un reservado no puede quedar principal por ningún camino. Test en la Tarea 4.
2. **Precio especial de sucursal sobre un precio reservado:** la copia de `PrecioEspecialLector` conserva el id, así que `reservado` tiene que seguir saliendo `true`. Test en la Tarea 3.
3. **Reintento de factura por cliente (#473):** el segundo envío llega con `facturar=true` y el cliente elegido, y tiene que pasar si ese cliente está habilitado. Test en la Tarea 2.
4. **Reserva quitada y vuelta a cargar para el mismo cliente:** con el `UNIQUE (precio_id, cliente_id)` se reactiva, no se inserta. Test en la Tarea 4.
5. **Ítems sin `precioVentaId`** (envases, ventas viejas): no se validan ni rompen. Test en la Tarea 1.

---

## FILIAL (`~/Documentos/franco-system-backend-filial`)

### Task 1: espejo + lectura + validador

**Archivos:**
- Crear: `src/main/resources/db/migration/V119.3__espejo_precio_cliente.sql`
- Crear: `src/main/java/com/franco/dev/service/productos/PrecioClienteFuente.java`
- Crear: `src/main/java/com/franco/dev/service/productos/PrecioReservadoValidador.java`
- Test: `src/test/java/com/franco/dev/service/productos/PrecioReservadoValidadorTest.java`

**Interfaces:**
- Produce `PrecioClienteFuente` (`@Component`, `NamedParameterJdbcTemplate` como `PrecioEspecialFuente`):
  - `List<Reserva> porPrecios(Collection<Long> precioIds)`: solo filas `activo = true`. Join a `precio_por_sucursal` → `presentacion` → `producto` para `descripcion = producto.descripcion || ' - ' || presentacion.descripcion`.
  - `List<Reserva> todasActivas()`
  - `Reserva`: clase estática inmutable con `Long precioId, Long clienteId, String descripcion`.
- Produce `PrecioReservadoValidador` (`@Service`, constructor `(PrecioClienteFuente, Environment)`):
  - `void exigir(Long clienteEfectivoId, Collection<Long> precioIds)`, que lanza `GraphQLException`.

- [ ] **Paso 1: migración espejo.** Mismas columnas que el central, todas nullable, PK `id`, índice `(precio_id)`, sin FK, CHECK ni seed. Cabecera con "ORDEN DE DESPLIEGUE: ESTA VA ANTES QUE LA DEL CENTRAL (V291.3)", copiando el estilo de `V104.1__espejo_precio_especial_sucursal.sql`.
- [ ] **Paso 2: tests que fallan** (`PrecioReservadoValidadorTest`, `fuente` mockeada, `env.getProperty("precio.reservado.habilitado","true")` → `"true"`):
  - `sinReservasPasa`: `porPrecios` → vacío; `exigir(null, [10L])` no lanza.
  - `reservadoSinClienteRechaza`: reserva `(10, 55, "PAN - UNIDAD")`; `exigir(null,[10L])` lanza con mensaje que empieza `«PAN - UNIDAD»: precio reservado`.
  - `reservadoConClienteCeroRechaza`: `exigir(0L,[10L])` lanza.
  - `reservadoConClienteHabilitadoPasa`: `exigir(55L,[10L])` no lanza.
  - `reservadoConOtroClienteRechaza`: `exigir(56L,[10L])` lanza.
  - `variosItemsListaDescripcionesSinRepetir`: reservas en 10 y 11, dos ítems con 10; el mensaje contiene `«PAN - UNIDAD, LECHE - CAJA»` una sola vez cada una.
  - `idsNulosSeIgnoran`: `exigir(null, [null])` no lanza y no consulta la fuente.
  - `fallaDeLecturaRechaza`: `porPrecios` lanza `RuntimeException`; `exigir` lanza `GraphQLException("No se pudo verificar si hay precios reservados para clientes. Intentá de nuevo.")`.
  - `interruptorApagadoPasa`: propiedad `"false"`; no lanza y no consulta.
- [ ] **Paso 3:** correr `./mvnw test -Dtest=PrecioReservadoValidadorTest` → FAIL (clases inexistentes).
- [ ] **Paso 4: implementar fuente y validador.** Agrupar por `precioId` en `Map<Long, Set<Long>>`. Un precio con reserva cuyo set no contiene `clienteEfectivoId` va a la lista de rechazados (con `LinkedHashSet` de descripciones).
- [ ] **Paso 5:** correr los tests → PASS.
- [ ] **Paso 6:** commit `feat(precios): validador de precios reservados para clientes`.

### Task 2: enganchar el validador en el guardado de la venta

**Archivos:**
- Modificar: `src/main/java/com/franco/dev/graphql/operaciones/VentaGraphQL.java`, en `saveVenta` (~l.280, junto a `exigirConvenioSolo`) y en `saveVentaDelivery` (~l.1360).
- Test: `src/test/java/com/franco/dev/graphql/operaciones/VentaGraphQLPrecioReservadoTest.java` (mismo armado `@InjectMocks` que `VentaGraphQLConvenioSoloTest`).

**Interfaces:** consume `PrecioReservadoValidador.exigir` (Tarea 1).

**Regla del cliente efectivo**:
- `saveVenta`:
  - si `ventaCreditoInput != null` → `ventaCreditoInput.getClienteId()`;
  - si no, si `Boolean.TRUE.equals(facturar)` → `ventaInput.getClienteId()`;
  - si no → `null`.
- `saveVentaDelivery`: `ventaCreditoInput != null ? ventaCreditoInput.getClienteId() : null`. Los ids salen de `ventaItemService.findByVentaId(venta.getId())` → `getPrecioVenta().getId()`.
- En los dos se llama **antes de la huella y de cualquier write**, solo cuando hay ítems: en `saveVenta`, el tramo que no es la edición de delivery sin ítems.

- [ ] **Paso 1: tests que fallan.**
  - `efectivoConReservadoRechazaSinEscribir`: validador real con fuente mockeada (reserva 10→55), ítem con `precioVentaId=10`, sin crédito y `facturar=false` → lanza el mensaje exacto; `verify(cobroGraphQL, never()).guardarCobro(...)`.
  - `convenioConClienteHabilitadoPasaLaValidacion`: con crédito `clienteId=55` no lanza el mensaje de reservado.
  - `facturaConClienteHabilitadoPasa`: `facturar=true`, `ventaInput.clienteId=55`.
  - `reintentoFacturaConClienteHabilitadoPasa` (#473): `facturar=true` con el cliente elegido.
  - `facturaConOtroClienteRechaza`: `facturar=true`, `clienteId=56`.
  - `deliveryConReservadoSinConvenioRechaza`.
- [ ] **Paso 2:** `./mvnw test -Dtest=VentaGraphQLPrecioReservadoTest` → FAIL.
- [ ] **Paso 3:** inyectar `@Autowired PrecioReservadoValidador` y agregar las dos llamadas con un helper privado `Long clienteEfectivo(VentaInput, VentaCreditoInput, Boolean facturar)`.
- [ ] **Paso 4:** test nuevo → PASS; `./mvnw test` completo → mismos verdes que en `develop`.
- [ ] **Paso 5:** commit `feat(ventas): rechazar precios reservados sin cliente habilitado`.

### Task 3: campos `reservado` / `clientesReservadosIds` para el POS

**Archivos:**
- Crear: `src/main/java/com/franco/dev/service/productos/PrecioReservadoCache.java`
- Modificar: `src/main/java/com/franco/dev/graphql/productos/resolver/PrecioPorSucursalResolver.java`
- Modificar: `src/main/resources/graphql/productos/producto/precio-por-sucursal.graphqls`
- Test: `src/test/java/com/franco/dev/service/productos/PrecioReservadoCacheTest.java`

**Interfaces:**
- Produce `PrecioReservadoCache` (constructor `(PrecioClienteFuente, Clock)` + `@Autowired` con `Clock.systemUTC()`):
  - `Map<Long, Set<Long>> snapshot()`: recarga con `todasActivas()` si pasaron más de 60 s; si la recarga falla, devuelve el snapshot anterior (o vacío) y loguea.
- Schema: `reservado: Boolean` y `clientesReservadosIds: [ID]` en `type PrecioPorSucursal`.
- Resolver:
  - `Boolean reservado(PrecioPorSucursal p)`
  - `List<Long> clientesReservadosIds(PrecioPorSucursal p)`

- [ ] **Paso 1: tests que fallan.**
  - `cacheaSesentaSegundos`: dos llamadas en 59 s → `todasActivas` una vez; a los 61 s → dos veces.
  - `fallaDeRecargaConservaElAnterior`.
  - `copiaDePrecioEspecialSigueReservada`: el resolver con un `PrecioPorSucursal` nuevo con id 10 (como la copia de `PrecioEspecialLector`) y el snapshot `{10:[55]}` → `reservado == true`.
- [ ] **Paso 2:** FAIL → implementar → PASS.
- [ ] **Paso 3:** commit `feat(precios): exponer reserva de clientes en PrecioPorSucursal`.

---

## CENTRAL (`~/Documentos/angular/franco-system-backend-servidor`, ya en la rama)

### Task 4: tabla, entidad y servicio

**Archivos:**
- Crear: `src/main/resources/db/migration/V291.3__precio_cliente.sql`
- Crear: `domain/productos/PrecioCliente.java`, `repository/productos/PrecioClienteRepository.java`, `service/productos/PrecioClienteService.java`
- Modificar: `service/productos/PrecioPorSucursalService.java` (guarda del principal en `save`).
- Tests:
  - `src/test/java/com/franco/dev/service/productos/PrecioClienteServiceTest.java`
  - el caso del principal en un `PrecioPorSucursalServicePrincipalReservadoTest.java`.

**Interfaces:**
- Entidad `PrecioCliente`:
  - `id`, `precioPorSucursal` (EAGER, `precio_id`), `cliente` (EAGER), `activo`, `usuario` (LAZY), `creadoEn`;
  - `getUsuarioNickname()`, como `PrecioEspecialSucursal`.
- Repositorio (extiende `HelperRepository`):
  - `findByPrecioPorSucursalIdAndActivoTrue(Long)`
  - `existsByPrecioPorSucursalIdAndActivoTrue(Long)`
  - `findByPrecioPorSucursalIdAndClienteId(Long, Long)`
  - `findByActivoTrue()`
- `PrecioClienteService`:
  - `List<PrecioCliente> clientesDePrecio(Long precioId)`
  - `List<PrecioCliente> reservar(Long precioId, List<Long> clienteIds, Usuario usuario)`
  - `PrecioCliente quitar(Long id)`: `activo=false`, nunca DELETE.
  - `Map<Long, Set<Long>> snapshot()`: caché de 60 s, que `reservar`/`quitar` invalidan.

- [ ] **Paso 1: migración** con la tabla del spec:
  - `UNIQUE (precio_id, cliente_id)`;
  - FK a `precio_por_sucursal` ON DELETE CASCADE;
  - FK a cliente;
  - `CHECK (cliente_id <> 0)`;
  - índice `(precio_id)`;
  - alta en `configuraciones.replication_table` (`'productos.precio_cliente', 'MAIN_TO_ALL', 'Precio reservado para clientes', true, false, NOW()`).

  Cabecera con el orden de despliegue y `copy_data=false`, igual que V232.1.
- [ ] **Paso 2: tests que fallan.**
  - `reservarPrecioPrincipalRechaza`: «Un precio principal no se puede reservar: elegí otro precio como principal primero.»
  - `reservarClienteCeroRechaza`: «El consumidor final no puede tener precios reservados.»
  - `reservarClienteInexistenteRechaza`: «Cliente no encontrado: <id>».
  - `reservarDosVecesNoDuplica`.
  - `quitarYVolverAReservarReactiva`: el mismo id, con `activo=true`.
  - `quitarDejaInactivoNoBorra`.
  - `hacerPrincipalUnReservadoRechaza`, en `PrecioPorSucursalService.save`: «Este precio está reservado para clientes: no puede ser el principal.»
  - Un test por cada otro camino que ponga `principal=true` (buscar `setPrincipal(true)` y updates de `principal` en `service/` y `repository/` del central).
- [ ] **Paso 3:** FAIL → implementar → PASS (en el worktree de compilación).
- [ ] **Paso 4:** commit `feat(precios): precio reservado para clientes (V291.3)`.

### Task 5: API GraphQL del central

**Archivos:**
- Crear: `src/main/resources/graphql/productos/producto/precio-cliente.graphqls`
- Crear: `graphql/productos/PrecioClienteGraphQL.java`
- Modificar:
  - `precio-por-sucursal.graphqls` (`reservado`, `clientesReservadosIds`);
  - `presentacion.graphqls` (`preciosPublicos: [PrecioPorSucursal]`);
  - `graphql/productos/resolver/PrecioPorSucursalResolver.java`;
  - `graphql/productos/resolver/PresentacionResolver.java`.
- Tests:
  - `PrecioClienteGraphQLSeguridadTest.java`, con `PrecioSecurityFalso`, como el de precio especial;
  - `PresentacionPreciosPublicosTest.java`.

**Interfaces** (las consumen las Tareas 6 a 9):

```graphql
type PrecioCliente { id: ID! precioPorSucursal: PrecioPorSucursal cliente: Cliente activo: Boolean creadoEn: Date usuarioNickname: String }
extend type Query { clientesDePrecio(precioId: ID!): [PrecioCliente] }
extend type Mutation {
  reservarPrecioParaClientes(precioId: ID!, clienteIds: [ID!]!): [PrecioCliente]
  quitarClienteDePrecio(id: ID!): PrecioCliente
}
# en PrecioPorSucursal: reservado: Boolean, clientesReservadosIds: [ID]   (del snapshot)
# en Presentacion: preciosPublicos: [PrecioPorSucursal]  (precios sin reserva activa)
```

- [ ] **Paso 1: tests que fallan.**
  - Las mutaciones sin `CREAR PRECIOS`/`EDITAR PRECIOS`/ADMIN lanzan; con el rol pasan (`seg.requireGestionar()`).
  - `preciosPublicosExcluyeReservados`.
  - `preciosSigueDevolviendoTodos`: la ficha no cambia.
- [ ] **Paso 2:** FAIL → implementar → PASS; `./mvnw test` completo verde, incluido `SchemaEnumsSincronizadosTest`.
- [ ] **Paso 3:** commit `feat(precios): API de precios reservados para clientes`.

---

## ESCRITORIO (`~/Documentos/angular/frc-sistemas-integrados-angular`)

### Task 6: clientes del precio en la ficha del producto

**Archivos:**
- Crear: `src/app/modules/productos/precio-cliente/{precio-cliente.model.ts, graphql/graphql-query.ts, precio-cliente.service.ts, precio-cliente-dialog/precio-cliente-dialog.component.{ts,html,scss}}`
- Modificar:
  - `productos.module.ts`;
  - `producto/edit-producto/producto.component.{html,ts}` (columna nueva junto a `especial`, ~l.1532);
  - la query de presentaciones de la ficha (`presentacion/graphql/graphql-query.ts`): agregar `reservado clientesReservadosIds` en `precios`.

**Interfaces:**
- Consume la API de la Tarea 5.
- `PrecioClienteService`:
  - `onGetClientes(precioId)`
  - `onReservar(precioId, clienteIds)`
  - `onQuitar(id)`
- Diálogo: `data: { precio: PrecioPorSucursal, presentacion: Presentacion }`.

- [ ] **Paso 1: columna `clientes`.** Ícono `group`, visible con `puedeGestionarPrecios`, igual que `local_offer`. Si `clientesReservadosIds?.length > 0`, muestra `Reservado (N)`.
- [ ] **Paso 2: diálogo.**
  - Buscador de clientes: reusar el buscador de `cliente-para-factura-dialog`, sin crear uno nuevo.
  - Tabla de habilitados con Quitar.
  - Al cerrar, recargar la presentación.
  - Errores del backend tal cual, por snackbar.
- [ ] **Paso 3:** `npm run check` → sin errores (no lanzarlo si `ng serve` está corriendo).
- [ ] **Paso 4:** commit `feat(precios): reservar precios para clientes desde la ficha`.

### Task 7: POS — etiqueta y fuera de la selección automática

**Archivos:**
- Crear: `src/app/modules/pdv/comercial/venta-touch/precio-reservado.ts`
- Modificar:
  - `venta-touch.component.ts` (los 3 `find` de precio de ~l.1180, ~1233 y ~1464);
  - `pdv-categoria/graphql/graphql-query.ts`;
  - las queries de producto y presentación que usa el POS (`precios {` en `productos/producto/graphql/graphql-query.ts` y `productos/presentacion/graphql/graphql-query.ts`): agregar `reservado clientesReservadosIds`;
  - el template donde se lista el precio a mano (`producto-categoria-dialog` y la lista `mostrarPrecios`).

**Interfaces:**
- `export function esReservado(p: PrecioPorSucursal): boolean`
- `export function itemsBloqueados(items: VentaItem[], clienteId: number | null): VentaItem[]`: un ítem está bloqueado si `precioVenta` es reservado y `clienteId` no está en `clientesReservadosIds`; `null` y `0` nunca están.
- `export function mensajeBloqueo(items: VentaItem[]): string`: el texto exacto de las restricciones globales, con `producto.descripcion + ' - ' + presentacion.descripcion`.
- Modelo: `reservado?: boolean; clientesReservadosIds?: number[]` en `precio-por-sucursal.model.ts`.

- [ ] **Paso 1:** las 3 selecciones automáticas agregan `&& !esReservado(p)`.
- [ ] **Paso 2:** en las listas de elección manual, chip "Convenio" en los reservados.
- [ ] **Paso 3:** `npm run check` → sin errores.
- [ ] **Paso 4:** commit `feat(pdv): precios reservados con etiqueta y fuera de la selección automática`.

### Task 8: cobro — avisar antes de enviar

**Archivos:**
- Modificar: `src/app/modules/pdv/comercial/venta-touch/pago-touch/pago-touch.component.ts`, en `onFinalizar` (~l.980).

**Interfaces:** consume `itemsBloqueados` y `mensajeBloqueo` (Tarea 7).

- [ ] **Paso 1:** al principio de `onFinalizar`, calcular el cliente efectivo con la misma regla que la filial:
  - si `ventaCredito != null` → `ventaCredito.cliente?.id`;
  - si no, si la venta sale con factura (la misma condición que decide facturar en `onFinalizar`, l.1002-1007, y `desdeFactura`) → el cliente de la factura;
  - si no → `null`.
- [ ] **Paso 2:** si `itemsBloqueados(...)` no está vacío → `notificacionSnackbar.openWarn(mensajeBloqueo(...), 8)` y `return` sin cerrar el diálogo. El rechazo de la filial ya se muestra por el camino de error existente; verificar que el texto llega completo.
- [ ] **Paso 3:** `npm run check` → sin errores.
- [ ] **Paso 4:** commit `feat(pdv): avisar precio reservado al cobrar`.

---

## PWA (`~/Documentos/angular/frc-mobile-pwa`)

### Task 9: el kiosco no muestra precios reservados

**Archivos:**
- Modificar: la query del kiosco en `src/app/graphql/productos/graphql-query.ts` (la que usa `pages/producto/kiosco.page`): `precios {` → `preciosPublicos {`, y adaptar el mapeo si el componente lee `precios`.

- [ ] **Paso 1:** cambiar la query y el mapeo.
- [ ] **Paso 2:** `nvm use 20 && npm test && npm run build` → verde.
- [ ] **Paso 3:** commit `feat(kiosco): ocultar precios reservados para clientes`.

---

### Task 10: caja gris en alpha (al final)

Se hace con la filial y el central desplegados en alpha, en ese orden, y las suscripciones refrescadas. Seguir la memoria de caja gris: levantar, probar y apagar.

- [ ] Venta normal sin reservas → igual que hoy.
- [ ] Reservar UNIDAD de un producto para el cliente A. En la ficha aparece `Reservado (1)`. No deja marcarlo principal.
- [ ] POS: el precio aparece con "Convenio" y no sale solo.
- [ ] Cobro en efectivo → aviso, no cobra.
- [ ] Convenio con A → cobra. Factura con A → cobra. Factura con B → aviso.
- [ ] Forzar el envío sin el aviso (por ejemplo, desde GraphiQL) → la filial rechaza con el mensaje exacto.
- [ ] Kiosco: el precio reservado no aparece.
- [ ] Quitar a A → a los 60 s la etiqueta desaparece y el efectivo cobra.
