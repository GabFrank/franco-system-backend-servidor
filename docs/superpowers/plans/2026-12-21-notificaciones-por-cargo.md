# Notificaciones push por cargo — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** que RRHH configure en la lista de Cargos qué avisos push recibe cada cargo (con rol opcional), y que esos avisos les lleguen solo a esa gente.

**Architecture:** tabla central-only `configuraciones.notificacion_cargo` + `NotificacionCargoService`. Los dos resolvedores de destinatarios por rol (`NotificationRoleService`, `NotificacionPreferenciaService`) consultan primero esa tabla; el interruptor de suspensión de `PushNotificationService` deja pasar los tipos configurados. Desktop: acción «Notificaciones» en el menú ⋮ de la lista de Cargos.

**Tech Stack:** central Spring Boot 2.7 / Java 11 / GraphQL kickstart / Flyway / JUnit 5 + Mockito; desktop Angular 15 + Apollo.

**Spec:** `franco-system-backend-servidor/docs/superpowers/specs/2026-12-21-notificaciones-por-cargo-design.md`

## Global Constraints

- Ramas: central `feat/notificaciones-por-cargo` (ya creada, checkout principal); desktop `feat/notificaciones-por-cargo` en el checkout principal `~/Documentos/angular/frc-sistemas-integrados-angular`. No tocar ni commitear `application.properties` ni `tunnel.log`.
- Migración: `V309.3__notificacion_cargo.sql` (308 es el mayor en todas las ramas remotas al 2026-12-21; re-verificar antes de commitear). Nunca `.5`.
- `./mvnw` borra `target/`: compilar y testear en un worktree detached aparte (`git worktree add --detach` + `git diff | git apply` + archivos nuevos) y borrarlo al terminar.
- Desktop: verificar con `npm run check`, no con `npm test` (Karma roto). No lanzarlo si Diego tiene `ng serve` corriendo.
- Sin push ni PR hasta que Diego lo pida.
- Permiso de lectura y escritura de la configuración: rol `RRHH GESTIONAR` vía `TesoreriaSecurityService.requireAnyRole` (mismo patrón que `CargoGraphQL.saveCargo`).
- Tipos asignables (catálogo cerrado, con nombre legible): `RETIRO` Retiro de caja · `VENTA_TRANSFERENCIA` Venta por transferencia · `FACTURA_ALTO_VALOR` Factura de alto valor · `DIFERENCIA_MALETIN` Diferencia de maletín · `COTIZACION_ACTUALIZADA` Cotización actualizada · `VENTA_STOCK_CRITICO` Venta con stock crítico · `AJUSTE_STOCK` Ajuste de stock · `AJUSTE_COSTO` Ajuste de costo · `PRODUCTO_CREADO` Producto creado · `PRECIO_ACTUALIZADO` Precio actualizado · `TRANSFERENCIA_INICIADA` Transferencia iniciada · `CAMBIO_SUCURSAL_PRE_TRANSFERENCIA` Cambio de sucursal antes de transferir · `INVENTARIO_INICIADO` Inventario iniciado · `RRHH_ALERTA` Alerta diaria de RRHH · `RRHH_SOLICITUD` Solicitudes de RRHH (vales, vacaciones).
- Fuera del catálogo y rechazados: `GASTO`, `VENTA_CREDITO_CLIENTE`, `LOGIN`, `NUEVO_DISPOSITIVO`, `RRHH_VALE_RESULTADO`, `PERSONALIZADA`, `MANUAL`, `SISTEMA`, `GENERAL`. Sus caminos de envío no se modifican.

## Review Focus

- Tipo **sin** líneas de cargo: destinatarios y suspensión idénticos a hoy (no se prende nada por accidente). → Task 2 `sinConfiguracion_usaRoles`, Task 3 `suspendidoSinCargo_noSeEnvia`.
- Funcionario **inactivo** o persona sin usuario con el cargo: no recibe. → Task 1 verificación SQL.
- Línea sin rol + línea con rol del mismo cargo y tipo: gana la más amplia (sin rol), sin duplicar usuarios. → Task 1 verificación SQL (`DISTINCT`).
- Agregar la misma línea dos veces (incluido rol nulo): error claro, no fila duplicada. → Task 1 `agregar_duplicado_falla` + índice único con `COALESCE`.
- Usuario que apagó el tipo en sus preferencias: no lo recibe aunque esté configurado por cargo (ya lo filtra `resolveUsuariosBandeja`). → Task 3 `configuradoPorCargo_respetaPreferencia`.

---

### Task 1: Tabla, entidad y `NotificacionCargoService` (central)

**Files:**
- Create: `src/main/resources/db/migration/V309.3__notificacion_cargo.sql`
- Create: `src/main/java/com/franco/dev/domain/configuracion/NotificacionCargo.java`
- Create: `src/main/java/com/franco/dev/repository/configuracion/NotificacionCargoRepository.java`
- Create: `src/main/java/com/franco/dev/service/configuracion/NotificacionCargoService.java`
- Test: `src/test/java/com/franco/dev/service/configuracion/NotificacionCargoServiceTest.java`

**Interfaces:**
- Produces:
  - `NotificacionCargoService.TIPOS_ASIGNABLES : LinkedHashMap<String,String>` (tipo → nombre legible, orden del catálogo).
  - `boolean tieneConfiguracion(String tipo)`
  - `List<Long> usuariosPorTipo(String tipo)` — ids de usuario distintos.
  - `List<NotificacionCargo> listarPorCargo(Long cargoId)`
  - `NotificacionCargo agregar(Long cargoId, String tipo, Long roleId /*nullable*/, Long usuarioCreadorId)` — `GraphQLException` si el tipo no está en el catálogo, el cargo no existe o la línea ya existe.
  - `boolean quitar(Long id)`
  - Entidad `NotificacionCargo { Long id; Cargo cargo; String tipoNotificacion; Role role; Date creadoEn; Usuario usuario; }`

- [ ] **Step 1: Migración.** `CREATE TABLE configuraciones.notificacion_cargo (id bigserial PK, cargo_id int8 NOT NULL REFERENCES empresarial.cargo(id) ON DELETE CASCADE, tipo_notificacion varchar(100) NOT NULL, role_id int8 NULL REFERENCES personas.role(id), creado_en timestamp DEFAULT now(), usuario_id int8 NULL REFERENCES personas.usuario(id))`; `CREATE UNIQUE INDEX uk_notificacion_cargo ON configuraciones.notificacion_cargo (cargo_id, tipo_notificacion, COALESCE(role_id, 0))`; `CREATE INDEX idx_notificacion_cargo_tipo ON configuraciones.notificacion_cargo (tipo_notificacion)`. Sin registro en replicación (central-only, comentarlo en el SQL).

- [ ] **Step 2: Tests que fallan** (Mockito sobre repo, `CargoService` y `JdbcTemplate`):
  - `agregar_tipoFueraDelCatalogo_falla`: `agregar(1L, "GASTO", null, 9L)` lanza `GraphQLException` con mensaje que contiene `"no se puede asignar"`; repo nunca guarda.
  - `agregar_duplicado_falla`: el repo dice que (1L, "RETIRO", null) ya existe ⇒ lanza `"ya está asignada"`.
  - `agregar_ok_guarda`: cargo existe, no duplicado ⇒ guarda con `tipoNotificacion="RETIRO"`, `role` null.
  - `tieneConfiguracion_delegaEnRepo`: `existsByTipoNotificacion("RETIRO")` true ⇒ true.

- [ ] **Step 3: Correr y ver fallar.** En el worktree de compilación: `./mvnw -q test -Dtest=NotificacionCargoServiceTest -DskipFlyway=true` → FAIL (clase inexistente).

- [ ] **Step 4: Implementar** entidad, repositorio (`existsByTipoNotificacion`; existencia de (cargo, tipo, rol) con `@Query` que trate el rol nulo: `(:roleId is null and n.role is null) or n.role.id = :roleId`; `findByCargoIdOrderByTipoNotificacion`) y servicio. `usuariosPorTipo` con `JdbcTemplate`, una consulta:

  ```sql
  SELECT DISTINCT u.id
  FROM configuraciones.notificacion_cargo nc
  JOIN personas.funcionario f ON f.cargo_id = nc.cargo_id AND f.activo IS TRUE
  JOIN personas.usuario u ON u.persona_id = f.persona_id
  WHERE nc.tipo_notificacion = ?
    AND (nc.role_id IS NULL OR EXISTS (
         SELECT 1 FROM personas.usuario_role ur WHERE ur.user_id = u.id AND ur.role_id = nc.role_id))
  ```
  (verificar nombres reales de columnas de `usuario_role` y si `usuario` tiene flag de activo; si lo tiene, filtrarlo también).

- [ ] **Step 5: Tests pasan.** Mismo comando → PASS.

- [ ] **Step 6: Verificación SQL** contra bodega3 local (nunca 172.25.1.200): aplicar la migración en una transacción con ROLLBACK, insertar líneas (cargo 1 sin rol, cargo 2 con un rol que el gerente de RRHH no tenga) y correr la consulta: cargo 1 devuelve 1 usuario; cargo 2 con rol ajeno devuelve 0; duplicar (1, RETIRO, NULL) viola `uk_notificacion_cargo`.

- [ ] **Step 7: Commit** `feat(notificaciones): tabla y servicio de notificaciones por cargo`.

### Task 2: Resolvedores de destinatarios (central)

**Files:**
- Modify: `src/main/java/com/franco/dev/fmc/service/NotificationRoleService.java`
- Modify: `src/main/java/com/franco/dev/service/configuracion/NotificacionPreferenciaService.java:126` (`obtenerUsuariosPorTipoNotificacion`, cubre RETIRO del listener financiero, DIFERENCIA_MALETIN, VENTA_STOCK_CRITICO, RRHH_SOLICITUD, RRHH_ALERTA)
- Modify callers (cambiar `getUserIdsByRoles(roles)` por `getUserIdsParaTipo("<TIPO>", roles)`):
  - `fmc/controller/PushNotificationController.java:125` FACTURA_ALTO_VALOR · `:216` RETIRO · `:303` VENTA_TRANSFERENCIA (**no** `:173`, es GASTO)
  - `fmc/listener/ProductosNotificationListener.java:58` PRODUCTO_CREADO · `:116` PRECIO_ACTUALIZADO
  - `fmc/listener/OperacionesNotificationListener.java:71` INVENTARIO_INICIADO
  - `fmc/listener/TransferenciaNotificationListener.java:73` CAMBIO_SUCURSAL_PRE_TRANSFERENCIA · `:118` TRANSFERENCIA_INICIADA
  - `graphql/productos/CostoPorProductoGraphQL.java:138` AJUSTE_COSTO · `graphql/operaciones/MovimientoGraphQL.java:250` AJUSTE_STOCK · `graphql/operaciones/InventarioGraphQL.java:446` INVENTARIO_INICIADO · `graphql/productos/PrecioPorSucursalGraphQL.java:237` PRECIO_ACTUALIZADO
  - `graphql/financiero/CambioGraphQL.java:~162` COTIZACION_ACTUALIZADA: si `tieneConfiguracion("COTIZACION_ACTUALIZADA")` usar `usuariosPorTipo`, si no las sesiones activas como hoy.
- Test: `src/test/java/com/franco/dev/fmc/service/NotificationRoleServiceCargoTest.java`

**Interfaces:**
- Consumes: `tieneConfiguracion`, `usuariosPorTipo` (Task 1).
- Produces: `List<Long> NotificationRoleService.getUserIdsParaTipo(String tipo, List<String> rolesPorDefecto)`; `obtenerUsuariosPorTipoNotificacion(tipo)` con la misma regla, devolviendo `List<Usuario>`.

- [ ] **Step 1: Tests que fallan:**
  - `conConfiguracion_usaCargoEIgnoraRoles`: `tieneConfiguracion("RETIRO")` true, `usuariosPorTipo` → `[5L,7L]` ⇒ `getUserIdsParaTipo("RETIRO", ["ADMIN"])` == `[5L,7L]` y `roleService.findByNombre` nunca se llama.
  - `sinConfiguracion_usaRoles`: false ⇒ mismo resultado que `getUserIdsByRoles(["ADMIN"])` (rol con 2 usuarios ⇒ 2 ids).
  - `preferencia_conConfiguracion_devuelveUsuariosDelCargo` y `preferencia_sinConfiguracion_usaNotificacionTipoRole` para `obtenerUsuariosPorTipoNotificacion`.
- [ ] **Step 2: Correr y ver fallar** (`-Dtest=NotificationRoleServiceCargoTest`).
- [ ] **Step 3: Implementar** los dos resolvedores y cambiar los 12 llamadores + `CambioGraphQL`. `rg -n 'getUserIdsByRoles\(' src/main/java` debe quedar solo con la definición, el uso interno y el llamador de GASTO (`PushNotificationController.java:173`).
- [ ] **Step 4: Tests pasan** + `./mvnw -q test -DskipFlyway=true` completo verde.
- [ ] **Step 5: Commit** `feat(notificaciones): destinatarios por cargo en los avisos`.

### Task 3: Suspensión (central)

**Files:**
- Modify: `src/main/java/com/franco/dev/fmc/service/PushNotificationService.java:97` (en `enqueue`)
- Test: `src/test/java/com/franco/dev/fmc/service/PushNotificationServiceBandejaTest.java` (agregar casos; inyectar mock de `NotificacionCargoService` con `ReflectionTestUtils` como los demás)

**Interfaces:**
- Consumes: `tieneConfiguracion` (Task 1).

- [ ] **Step 1: Tests que fallan:**
  - `suspendidoConCargo_seEnvia`: `estaActivo("RETIRO")` false, `tieneConfiguracion("RETIRO")` true ⇒ se guarda la notificación y sus destinatarios.
  - `suspendidoSinCargo_noSeEnvia`: ambos false ⇒ `notificacionRepository.save` nunca se llama.
  - `configuradoPorCargo_respetaPreferencia`: usuario 5 con el tipo deshabilitado ⇒ no queda en destinatarios.
- [ ] **Step 2: Ver fallar.**
- [ ] **Step 3: Implementar**: condición `tipoEstadoService.estaActivo(tipo) || notificacionCargoService.tieneConfiguracion(tipo)`. El chequeo de `PERSONALIZADA` (~línea 396) no cambia.
- [ ] **Step 4: Tests pasan** (clase completa + suite).
- [ ] **Step 5: Commit** `feat(notificaciones): un tipo configurado por cargo se envia aunque este suspendido`.

### Task 4: API GraphQL de configuración (central)

**Files:**
- Create: `src/main/resources/graphql/configuracion/NotificacionCargo.graphqls`
- Create: `src/main/java/com/franco/dev/graphql/configuracion/NotificacionCargoGraphQL.java`
- Test: `src/test/java/com/franco/dev/graphql/configuracion/NotificacionCargoGraphQLTest.java`

**Interfaces:**
- Consumes: Task 1.
- Produces (schema que usa el desktop):
  ```graphql
  type TipoNotificacionAsignable { tipo: String!  nombre: String! }
  type NotificacionCargo { id: ID!  tipoNotificacion: String!  nombre: String  role: Role  creadoEn: Date }
  extend type Query {
    tiposNotificacionAsignables: [TipoNotificacionAsignable!]!
    notificacionesPorCargo(cargoId: ID!): [NotificacionCargo!]!
  }
  extend type Mutation {
    agregarNotificacionCargo(cargoId: ID!, tipoNotificacion: String!, roleId: ID): NotificacionCargo!
    quitarNotificacionCargo(id: ID!): Boolean!
  }
  ```
  `nombre` = nombre legible del catálogo.

- [ ] **Step 1: Tests que fallan:** `sinRol_rechaza` (todas las operaciones llaman `seg.requireAnyRole("RRHH GESTIONAR")` y propagan su excepción), `agregar_pasaUsuarioDeLaSesion` (el creador sale de la sesión, no del cliente).
- [ ] **Step 2: Ver fallar.** **Step 3: Implementar.** **Step 4: Tests pasan.**
- [ ] **Step 5: Arranque.** Levantar el central del worktree contra bodega3 local solo para esto (aplica V309.3) y probar en GraphiQL: listar tipos (15), agregar (cargo 2, RETIRO, sin rol), duplicar (error), listar, quitar. Apagarlo al terminar.
- [ ] **Step 6: Commit** `feat(notificaciones): api para configurar avisos por cargo`.

### Task 5: Diálogo «Notificaciones» del cargo (desktop)

**Files (desktop, `src/app/modules/empresarial/cargo/`):**
- Create: `graphql/notificacion-cargo.ts` (queries/mutations de Task 4 + clases Apollo como `SaveCargo.ts`)
- Create: `notificaciones-cargo-dialog/notificaciones-cargo-dialog.component.{ts,html,scss}`
- Modify: `cargo.service.ts` (`onGetNotificacionesCargo(cargoId)`, `onGetTiposAsignables()`, `onAgregarNotificacionCargo(cargoId, tipo, roleId)`, `onQuitarNotificacionCargo(id)`, por el `GenericCrudService` como los existentes)
- Modify: `list-cargo/list-cargo.component.{html,ts}` (ítem «Notificaciones», ícono `notifications`, entre Editar y Eliminar)
- Modify: `../empresarial.module.ts` (declarar el diálogo)

- [ ] **Step 1: Diálogo.** Título «Notificaciones de {cargo}». Tabla: Notificación (nombre legible) · Rol («Cualquier rol» si null) · Quitar. Botón «Agregar»:
  1. `SearchListDialog` con `inicialData` = tipos asignables (sin `query`), `multiple: true`, `labelAceptar: "Siguiente"`, columna Notificación.
  2. Luego `SearchListDialog` de roles (`roleService.onGetRoles()`, simple) con título «Rol requerido (opcional)» y una fila inicial «Sin rol (todos los del cargo)»; cancelar = no agregar nada.
  3. Una mutation por tipo elegido; recargar la tabla. Duplicado: mostrar el error del central y seguir con los demás.
  Ayuda bajo la tabla: «Le llega a quien tenga este cargo en su legajo (y el rol, si se indica). Las notificaciones personales no se configuran acá.»
- [ ] **Step 2: Menú.** `onNotificaciones(row)` abre el diálogo (`width: 60%`).
- [ ] **Step 3: Verificar.** `npm run check` → build sin errores (si `ng serve` está corriendo, dejarlo pendiente y avisar).
- [ ] **Step 4: Commit** `feat(cargos): configurar notificaciones push por cargo`.

### Task 6: Caja gris (central + desktop en Electron)

- [ ] Levantar central (worktree, bodega3 local) y desktop; loguearse con un usuario de prueba de bodega3 con `RRHH GESTIONAR`.
- [ ] Asignar un cargo al usuario de prueba en su legajo; en Cargos → ⋮ → Notificaciones: agregar `AJUSTE_STOCK` sin rol. Hacer un ajuste de stock ⇒ aparece en la bandeja del usuario de prueba y de nadie más en ese envío.
- [ ] Cambiar la línea a un rol que el usuario no tenga ⇒ un nuevo ajuste no le llega.
- [ ] Quitar la línea ⇒ un nuevo ajuste no se envía (vuelve a suspendido).
- [ ] Cargar un gasto con responsable ⇒ la notificación personal de GASTO sigue llegando igual.
- [ ] Bajar servidores, desactivar el usuario de prueba, borrar el worktree de compilación. Informar en qué rama quedó cada repo.
