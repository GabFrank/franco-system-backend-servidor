# Grupos de convenio (#735) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Grupos de convenio con reglas compartidas (tope de descuento y límite de crédito), pertenencia N:M con un principal, y cobro por grupo desde la lista de Clientes.

**Architecture:** Dos tablas nuevas en el central (`personas.grupo_convenio`, `personas.cliente_grupo_convenio`), MAIN_TO_ALL con espejo en la filial. La filial resuelve el tope cliente → grupo principal → global localmente; el central resuelve el límite efectivo y hace el cobro por grupo en una transacción. El desktop suma el ABM, la pertenencia en el diálogo del cliente y "Cobrar grupo" en la lista de clientes; la PWA lee el límite efectivo.

**Tech Stack:** Spring Boot 2.7 / Java 11 / GraphQL kickstart / Flyway / JUnit 5 + Mockito (central y filial); Angular 15 + Material (desktop); Angular + Ionic (PWA).

**Spec:** `docs/superpowers/specs/2026-12-05-grupos-convenio-design.md` (central). Leerlo antes de cada tarea.

## Global Constraints

- Repos y ramas: en el **checkout principal** de cada repo, rama `feature/grupos-convenio` (el central ya está en ella). Nunca `develop`. Los cambios locales del usuario (`application.properties`) se arrastran y no se commitean.
- **Sin push ni PR** hasta que Diego lo pida. Commits locales sí.
- Migraciones con sufijo **`.3`**: filial **V123.3**, central **V298.3**. Antes de crearlas, confirmar que son el siguiente entero libre en **todas** las ramas remotas (`for b in $(git branch -r | grep -v HEAD); do git ls-tree -r --name-only $b src/main/resources/db; done | grep -oE "V[0-9]+(\.[0-9]+)?__" | sort -V | tail -1`).
- Orden de despliegue: **filial → central → desktop y PWA.** Los campos GraphQL viejos (`credito`, `descuentoTopePorcentaje`) no se borran.
- Central: `./mvnw` borra `target/` y mata el backend en marcha. Compilar y testear **solo en un worktree aparte** (`git worktree add --detach ../wt-central-grupos HEAD` + `git diff HEAD | git -C ../wt-central-grupos apply` + copiar archivos nuevos sin trackear), y borrarlo al terminar.
- No levantar servidores fuera de la caja gris.
- Permisos: siempre por `*SecurityService` leyendo roles de la base (issue #177), nunca por anotación. ADMIN pasa siempre.
- Un enum nuevo de Java va también en su `.graphqls` (`SchemaEnumsSincronizadosTest`).
- Desktop: verificar con `npm run check` (Karma está roto). No correrlo si Diego tiene `npm start` activo: dejarlo pendiente y avisar.
- PWA: `source ~/.nvm/nvm.sh && nvm use 20 && npm test` (Node 18 no compila).
- Textos visibles en español, sin nombrar pantallas internas.
- Nunca apuntar a 172.25.1.200: datos y pruebas solo en local (bodega3 :5551) o alpha.

## Review Focus

1. **Cliente sin ningún grupo:** tope, saldo, descuento en convenio y permisos de crédito tienen que dar exactamente lo mismo que hoy (anti-objetivo). Tests en las tareas 2, 6 y 13.
2. **Grupo principal inactivo, o grupo con reglas en NULL:** no aplica ninguna regla; cae al global (tope) o a 0 (límite). Tests en las tareas 2 y 6.
3. **Desktop viejo que manda `credito: 0` por un cliente que tiene NULL:** no debe pedir permiso de superusuario si el límite efectivo no cambia. Test en la tarea 6.
4. **Entre la vista previa y el cobro alguien finaliza una venta, o se manda un cliente que no es del grupo:** el cobro solo toma ventas `ABIERTO` al momento de confirmar y rechaza clientes fuera del grupo. Test en la tarea 8.
5. **Fila del espejo en la filial con columnas NULL** (la réplica no trae constraints): `principal` NULL = no principal, `activo` NULL = inactivo. Test en la tarea 2.

---

### Task 1: Filial — espejo de las tablas

**Files:**
- Create: `~/Documentos/franco-system-backend-filial/src/main/resources/db/migration/V123.3__espejo_grupo_convenio.sql`
- Create: `.../filial/src/main/java/com/franco/dev/domain/personas/GrupoConvenio.java`
- Create: `.../filial/src/main/java/com/franco/dev/domain/personas/ClienteGrupoConvenio.java`
- Create: `.../filial/src/main/java/com/franco/dev/repository/personas/ClienteGrupoConvenioRepository.java`

**Interfaces:**
- Produces: `ClienteGrupoConvenioRepository.findPrincipalActivo(Long clienteId): Optional<GrupoConvenio>` (JPQL: `principal = true and g.activo = true`).

- [ ] **Step 1:** Crear la rama `feature/grupos-convenio` en el checkout principal de la filial desde `develop` actualizado.
- [ ] **Step 2:** Migración espejo siguiendo `V119.3__*.sql`: mismas columnas que el central (spec, sección Datos), **sin NOT NULL, sin FK ni UNIQUE**, índice por `cliente_id`, `COMMENT ON TABLE` que diga que llega por replicación MAIN_TO_ALL y la filial solo la lee.
- [ ] **Step 3:** Entidades JPA de solo lectura (mismo estilo que el `Cliente` de la filial); `ClienteGrupoConvenio` con `@ManyToOne` a `GrupoConvenio` y `clienteId` como `Long`.
- [ ] **Step 4:** Compilar: `./mvnw -q compile` → BUILD SUCCESS.
- [ ] **Step 5:** Commit `feat(convenio): espejo de grupos de convenio (V123.3)`.

### Task 2: Filial — tope del grupo principal

**Files:**
- Modify: `.../filial/src/main/java/com/franco/dev/service/financiero/TopeDescuentoFacturaValidator.java`
- Modify: `.../filial/src/main/java/com/franco/dev/graphql/personas/resolver/ClienteResolver.java`
- Modify: `.../filial/src/main/resources/graphql/personas/cliente.graphqls`
- Test: `.../filial/src/test/java/com/franco/dev/service/financiero/TopeDescuentoFacturaValidatorTest.java`

**Interfaces:**
- Consumes: `ClienteGrupoConvenioRepository.findPrincipalActivo` (Task 1).
- Produces: `TopeDescuentoFacturaValidator.topePropio(Long clienteId): BigDecimal` ahora devuelve el del cliente (> 0) o, si no, el del grupo principal activo (> 0), o null. `VentaGraphQL` (convenio, #291) ya lo llama: con eso el tope del grupo habilita el descuento en convenio (decisión 4) sin tocar `exigirConvenioSolo`.
- Produces (GraphQL filial): `type GrupoConvenio { id: ID, nombre: String, descuentoTopePorcentaje: Float, limiteCredito: Float, activo: Boolean }` (mismo nombre y campos que en el central: el desktop pide lo mismo a los dos servidores); en `Cliente`: `descuentoTopeEfectivo: Float` (= `topePropio`) y `grupoPrincipal: GrupoConvenio` (el principal activo, o null).

- [ ] **Step 1: Tests que fallan** en `TopeDescuentoFacturaValidatorTest` (el repo de grupos entra como mock nuevo en el constructor):
  - `clienteSinTopeConGrupoUsaElDelGrupo`: cliente sin tope, grupo principal activo 30 → `topePropio(5L)` = 30; `validar(5L, 25000d, 75000d, 25000d)` no lanza.
  - `topeDelClienteGanaAlDelGrupo`: cliente 10, grupo 30 → `topePropio` = 10.
  - `grupoSinTopeCaeAlGlobal`: grupo con tope NULL, global 10 con tope → pasar 11% lanza; `topePropio` = null.
  - `sinGrupoActivoNoHayTopePropio`: el repo devuelve `Optional.empty()` → `topePropio` = null (Review Focus 2 y 5).
  - `mensajeNombraAlGrupo`: con tope del grupo "Bodega" 20 y descuento 25% → el mensaje contiene `"del grupo Bodega (20%)"`.
  - Los tests existentes siguen pasando sin cambios en sus aserciones (Review Focus 1).
- [ ] **Step 2:** `./mvnw -q test -Dtest=TopeDescuentoFacturaValidatorTest` → FAIL (constructor/métodos).
- [ ] **Step 3:** Implementar la precedencia. Mensajes exactos: `"El descuento supera el tope del cliente (" + p + "%)."`, `"El descuento supera el tope del grupo " + nombre + " (" + p + "%)."`, y el global sin cambios.
- [ ] **Step 4:** Agregar `descuentoTopeEfectivo` y `grupoPrincipal` al resolver y al `.graphqls`.
- [ ] **Step 5:** `./mvnw -q test -Dtest='TopeDescuentoFacturaValidatorTest,VentaGraphQL*'` → PASS.
- [ ] **Step 6:** Commit `feat(convenio): tope de descuento del grupo principal en la filial`.

### Task 3: Central — tablas, réplica y roles

**Files:**
- Create: `src/main/resources/db/migration/V298.3__grupo_convenio.sql`
- Create: `src/main/java/com/franco/dev/domain/personas/GrupoConvenio.java`, `ClienteGrupoConvenio.java`
- Create: `src/main/java/com/franco/dev/repository/personas/GrupoConvenioRepository.java`, `ClienteGrupoConvenioRepository.java`

**Interfaces:**
- Produces: entidades con el estilo de `PrecioCliente` (`assigned-identity`, `Identifiable<Long>`). `ClienteGrupoConvenioRepository`: `findByClienteId(Long)`, `findPrincipalActivo(Long clienteId): Optional<GrupoConvenio>`, `existsByGrupoConvenioId(Long)`. `GrupoConvenioRepository`: `findByFiltro(String texto, Boolean activo, Pageable)` con orden estable `nombre, id`.

- [ ] **Step 1:** Migración siguiendo V291.3 + V292.3 en un solo archivo: `CREATE TABLE IF NOT EXISTS` de las dos tablas (spec, sección Datos), `UNIQUE (cliente_id, grupo_convenio_id)`, índice único parcial `(cliente_id) WHERE principal`, índice único `upper(nombre)`, CHECKs `descuento_tope_porcentaje > 0 AND <= 100` y `limite_credito > 0`, FK a `personas.cliente` y `personas.usuario` (`ON DELETE SET NULL`), `ON DELETE CASCADE` de la pertenencia al grupo; alta en `configuraciones.replication_table` (`MAIN_TO_ALL`) y el bloque `DO $$` idempotente de `ALTER PUBLICATION central_pub ADD TABLE` para las dos; `INSERT` idempotente de los roles `GRUPOS CONVENIO` y `COBRAR CONVENIO` (mirar cómo sembró roles otra migración: `grep -l "INTO personas.role" src/main/resources/db/migration/*`). Encabezado con "ORDEN DE DESPLIEGUE: la filial (V123.3) va antes".
- [ ] **Step 2:** Entidades y repos.
- [ ] **Step 3:** En el worktree: `./mvnw -q -DskipFlyway=true compile` → BUILD SUCCESS. Aplicar la migración contra bodega3 local (nunca prod) arrancando el central en la caja gris, o con `psql -p 5551` dentro de `BEGIN; ... ROLLBACK;` para validar la sintaxis.
- [ ] **Step 4:** Commit `feat(convenio): tablas de grupos de convenio y réplica (V298.3)`.

### Task 4: Central — permisos y ABM de grupos

**Files:**
- Create: `src/main/java/com/franco/dev/service/personas/ConvenioSecurityService.java`
- Create: `src/test/java/com/franco/dev/service/personas/ConvenioSecurityFalso.java`
- Create: `src/main/java/com/franco/dev/service/personas/GrupoConvenioService.java`
- Create: `src/main/java/com/franco/dev/graphql/personas/GrupoConvenioGraphQL.java`
- Create: `src/main/resources/graphql/personas/grupo-convenio.graphqls`
- Test: `src/test/java/com/franco/dev/graphql/personas/GrupoConvenioGraphQLSeguridadTest.java`, `src/test/java/com/franco/dev/service/personas/GrupoConvenioServiceTest.java`

**Interfaces:**
- Produces `ConvenioSecurityService` (mismo esqueleto que `PrecioSecurityService`): constantes `GRUPOS = "GRUPOS CONVENIO"`, `COBRAR = "COBRAR CONVENIO"`, `TESORERIA_GESTIONAR = "TESORERIA GESTIONAR"`; `hasAnyRole(String...)`, `requireAnyRole(String...)`, `requireSuperusuario()`, `currentUsuario()`.
- Produces GraphQL: `type GrupoConvenio { id, nombre, descripcion, descuentoTopePorcentaje: Float, limiteCredito: Float, activo, cantidadClientes: Int }`, `type GrupoConvenioPage` (como las otras páginas del repo), `input GrupoConvenioInput { id, nombre!, descripcion, descuentoTopePorcentaje, limiteCredito, activo }`; queries `grupoConvenio(id)`, `gruposConvenio(texto, activo, page, size): GrupoConvenioPage`; mutations `saveGrupoConvenio(input): GrupoConvenio`, `deleteGrupoConvenio(id): Boolean`.
- Produces `GrupoConvenioService.save(GrupoConvenioInput, Usuario): GrupoConvenio`, `delete(Long): boolean` (true = borrado; false = tenía clientes y se inactivó).

- [ ] **Step 1: Tests de permisos que fallan** (`GrupoConvenioGraphQLSeguridadTest`, estilo `PrecioClienteGraphQLSeguridadTest`):
  - `sinGruposConvenioNoGuarda`: rol `VER USUARIOS` → `saveGrupoConvenio` lanza y no toca el service.
  - `conGruposConvenioGuardaSinReglas`: rol `GRUPOS CONVENIO`, input sin tope ni límite → guarda.
  - `topeDelGrupoPideTesoreriaGestionar`: `GRUPOS CONVENIO` solo + input con tope distinto al guardado → lanza; con `GRUPOS CONVENIO` + `TESORERIA GESTIONAR` → guarda.
  - `limiteDelGrupoPideSuperusuario`: `GRUPOS CONVENIO` + `TESORERIA GESTIONAR` con límite distinto al guardado → lanza; con `ADMIN` → guarda.
  - `editarNombreSinTocarReglasNoPideMas`: grupo guardado con tope 20 y límite 500000, input con los mismos valores y otro nombre, rol `GRUPOS CONVENIO` → guarda.
  - `leerNoExigeRolExtra`: `gruposConvenio` con `VER USUARIOS` → llama al service.
- [ ] **Step 2: Tests del service que fallan** (`GrupoConvenioServiceTest`): nombre repetido (ignorando mayúsculas) → `GraphQLException("Ya existe un grupo de convenio con ese nombre.")`; tope 0 o 100.01 → error; límite ≤ 0 → error; `delete` con clientes → inactiva y devuelve false; sin clientes → borra y devuelve true.
- [ ] **Step 3:** En el worktree `./mvnw -q -DskipFlyway=true test -Dtest='GrupoConvenio*'` → FAIL.
- [ ] **Step 4:** Implementar. Lecturas: `ROLES_CLIENTES` (`VER USUARIOS`, `VER PERSONAS`) o `GRUPOS CONVENIO`. Valores redondeados a 2 decimales.
- [ ] **Step 5:** Mismo comando → PASS. Correr también `SchemaEnumsSincronizadosTest`.
- [ ] **Step 6:** Commit `feat(convenio): ABM de grupos de convenio con permisos`.

### Task 5: Central — pertenencia del cliente

**Files:**
- Create: `src/main/java/com/franco/dev/service/personas/ClienteGrupoConvenioService.java`
- Modify: `src/main/java/com/franco/dev/graphql/personas/ClienteGraphQL.java` (mutation), `src/main/java/com/franco/dev/graphql/personas/resolver/ClienteResolver.java` (campos)
- Modify: `src/main/resources/graphql/personas/cliente.graphqls`, `grupo-convenio.graphqls`
- Test: `src/test/java/com/franco/dev/service/personas/ClienteGrupoConvenioServiceTest.java`, `src/test/java/com/franco/dev/graphql/personas/ClienteGruposConvenioRolTest.java`

**Interfaces:**
- Consumes: `ConvenioSecurityService` (Task 4), repos (Task 3).
- Produces GraphQL: `type ClienteGrupoConvenio { id, grupo: GrupoConvenio, principal: Boolean }`; en `Cliente`: `gruposConvenio: [ClienteGrupoConvenio]`, `grupoPrincipal: GrupoConvenio`; mutation `saveClienteGruposConvenio(clienteId: ID!, grupoIds: [ID]!, principalId: ID): [ClienteGrupoConvenio]`.
- Produces `ClienteGrupoConvenioService.reemplazar(Long clienteId, List<Long> grupoIds, Long principalId, Usuario u): List<ClienteGrupoConvenio>` (`@Transactional`: borra las que salen, crea las nuevas, mueve `principal`; primero apaga el principal viejo y después prende el nuevo para no chocar con el índice parcial).

- [ ] **Step 1: Tests del service que fallan:** lista vacía → borra todo y devuelve vacío; `principalId` fuera de `grupoIds` → `"El grupo principal tiene que ser uno de los grupos del cliente."`; grupos no vacíos sin principal y con más de uno → `"Elegí cuál es el grupo principal."`; un solo grupo sin principal → ese queda principal; grupo inactivo nuevo → `"El grupo X está inactivo."` (uno inactivo que ya tenía se conserva).
- [ ] **Step 2: Tests de permisos que fallan** (decisión 1), con `ConvenioSecurityFalso`: sin `VER USUARIOS`/`VER PERSONAS` → lanza; agregar o sacar un grupo sin reglas con `VER USUARIOS` → pasa; un grupo con tope que entra o sale sin `TESORERIA GESTIONAR` → lanza; un grupo con límite que entra o sale (o pasa a ser o deja de ser principal) → `ADMIN`, o `RRHH GESTIONAR`/`RRHH CONFIG` si la persona es funcionario (mismo criterio que `protegerCredito`).
- [ ] **Step 3:** En el worktree, correr los dos tests → FAIL.
- [ ] **Step 4:** Implementar.
- [ ] **Step 5:** Mismo comando → PASS.
- [ ] **Step 6:** Commit `feat(convenio): grupos y principal del cliente`.

### Task 6: Central — límite y tope efectivos

**Files:**
- Create: `src/main/java/com/franco/dev/service/personas/ReglasConvenioService.java`
- Modify: `src/main/java/com/franco/dev/graphql/personas/resolver/ClienteResolver.java` (`saldo`, campos nuevos)
- Modify: `src/main/java/com/franco/dev/graphql/personas/ClienteGraphQL.java` (`protegerCredito`)
- Modify: `src/main/java/com/franco/dev/service/financiero/ConvenioRemotoService.java`
- Modify: `src/main/resources/graphql/personas/cliente.graphqls`
- Test: `src/test/java/com/franco/dev/service/personas/ReglasConvenioServiceTest.java`, `src/test/java/com/franco/dev/graphql/personas/ClienteCreditoRolTest.java` (agregar casos), test de `ConvenioRemotoService` existente (agregar caso)

**Interfaces:**
- Produces `ReglasConvenioService.limiteEfectivo(Cliente c): double`: `c.credito` si no es NULL (incluido 0); si no, el `limite_credito` del grupo principal activo; si no, 0. `ReglasConvenioService.limiteEfectivo(Cliente c, Float creditoPropuesto): double` (misma cuenta con otro crédito propio). `ReglasConvenioService.topeEfectivo(Cliente c): BigDecimal` (cliente > 0 → grupo principal activo > 0 → null).
- Produces GraphQL `Cliente.limiteCreditoEfectivo: Float`, `Cliente.descuentoTopeEfectivo: Float` (en el central también: el desktop pide los mismos campos a los dos servidores).

- [ ] **Step 1: Tests que fallan** (`ReglasConvenioServiceTest`): crédito 300000 + grupo 500000 → 300000; crédito NULL + grupo 500000 → 500000; crédito 0 + grupo 500000 → 0 (bloqueo, decisión 2); crédito NULL + grupo inactivo → 0; crédito NULL sin grupo → 0. Tope: cliente 10 + grupo 30 → 10; cliente NULL + grupo 30 → 30; grupo inactivo → null.
- [ ] **Step 2: Tests que fallan** en `ClienteCreditoRolTest`:
  - `creditoCeroPorNullSinGrupoNoPideRol`: guardado NULL, input 0, sin grupo, rol `VER USUARIOS` → guarda (Review Focus 3).
  - `creditoNullPorCeroConGrupoPideRol`: guardado 0, input NULL, grupo principal con límite 500000 → sin `ADMIN` lanza (el límite efectivo pasa de 0 a 500000).
  - Los casos existentes siguen pasando (Review Focus 1).
- [ ] **Step 3:** Caso nuevo en el test de `ConvenioRemotoService`: si la respuesta trae `limiteCreditoEfectivo`, usa ese; si la consulta con ese campo da error de GraphQL (central viejo del otro lado), repite pidiendo solo `credito`.
- [ ] **Step 4:** En el worktree → FAIL.
- [ ] **Step 5:** Implementar. `protegerCredito`: `cambia` compara `reglas.limiteEfectivo(previo)` contra `reglas.limiteEfectivo(previo, in.getCredito())` en una edición; el alta y el caso funcionario mantienen su lógica actual. `saveCliente` guarda `credito` NULL tal cual llega (no lo pasa a 0). `saldo` = `limiteEfectivo − Σ abiertas`.
- [ ] **Step 6:** Mismo comando + `ClienteDescuentoTopeTest` → PASS.
- [ ] **Step 7:** Commit `feat(convenio): límite y tope efectivos del cliente`.

### Task 7: Central — buscar clientes por grupo

**Files:**
- Modify: `src/main/java/com/franco/dev/repository/personas/ClienteRepository.java` (`findByAll`), `src/main/java/com/franco/dev/service/personas/ClienteService.java` (`findByAll2`), `ClienteGraphQL.onSearchWithFilters`, `cliente.graphqls`
- Test: `src/test/java/com/franco/dev/graphql/personas/ClienteBusquedaGrupoTest.java`

**Interfaces:**
- Produces: `onSearchWithFilters(texto, tipo, page, size, grupoConvenioId: ID, soloPrincipal: Boolean)`; los dos parámetros nuevos opcionales y al final (el desktop viejo sigue funcionando). JPQL: `(:grupoId is null or exists (select 1 from ClienteGrupoConvenio m where m.clienteId = c.id and m.grupoConvenio.id = :grupoId and (:soloPrincipal = false or m.principal = true)))`.

- [ ] **Step 1:** Test que falla: el resolver pasa `grupoConvenioId` y `soloPrincipal` (default false) al service.
- [ ] **Step 2:** FAIL → implementar → PASS. Validar la consulta con la caja gris (Task 15), no hay test contra base.
- [ ] **Step 3:** Commit `feat(convenio): filtro de clientes por grupo`.

### Task 8: Central — cobro por grupo

**Files:**
- Create: `src/main/java/com/franco/dev/service/financiero/CobroConvenioGrupoService.java`
- Modify: `src/main/java/com/franco/dev/repository/financiero/VentaCreditoRepository.java`
- Modify: `src/main/java/com/franco/dev/graphql/financiero/VentaCreditoGraphQL.java`, `src/main/resources/graphql/financiero/venta-credito.graphqls`
- Test: `src/test/java/com/franco/dev/service/financiero/CobroConvenioGrupoServiceTest.java`, `src/test/java/com/franco/dev/graphql/financiero/CobroConvenioGrupoSeguridadTest.java`

**Interfaces:**
- Produces GraphQL:
  - `type CobroConvenioCliente { clienteId: ID, nombre: String, documento: String, principal: Boolean, cantidadVentas: Int, deuda: Float, ventas: [VentaCreditoRef] }`, `type VentaCreditoRef { id: ID, sucursalId: ID }`.
  - `cobroConvenioPreview(grupoConvenioId: ID!, soloPrincipal: Boolean = true): [CobroConvenioCliente]`: solo clientes con al menos una venta `ABIERTO`; deuda = Σ `valor_total`; **una sola consulta** agregada (join pertenencia + venta_credito, `group by` cliente), orden por nombre.
  - `cobrarConvenioPorGrupo(grupoConvenioId: ID!, clienteIds: [ID]!, soloPrincipal: Boolean = true): [CobroConvenioCliente]`: `@Transactional`; rechaza la lista entera si un id no pertenece al grupo con ese criterio (`"El cliente X no es del grupo."`); finaliza solo las ventas que están `ABIERTO` en ese momento (estado FINALIZADO + `fecha_cobro = now()`, igual que `finalizarVentaCreditos`); devuelve lo que cobró, con las ventas, para que el desktop imprima el reporte combinado existente (`imprimirReciboMultiplesClientes`).
- Permisos: preview y cobro con `COBRAR CONVENIO` (ADMIN pasa).

- [ ] **Step 1: Tests que fallan** (service con repos mockeados): `previewDevuelveDeudaYCantidadPorCliente`; `cobrarFinalizaSoloLasAbiertas` (una venta ya FINALIZADO entre la vista previa y el cobro no se toca ni se devuelve; Review Focus 4); `clienteFueraDelGrupoRechazaTodo` (no finaliza nada); `soloPrincipalExcluyeALosSecundarios`; `listaVaciaNoHaceNada` (devuelve vacío).
- [ ] **Step 2: Tests de permisos que fallan:** sin `COBRAR CONVENIO` → preview y cobro lanzan; con el rol → llaman al service.
- [ ] **Step 3:** En el worktree → FAIL → implementar → PASS.
- [ ] **Step 4:** Commit `feat(convenio): cobro por grupo de convenio`.

### Task 9: Datos — créditos en 0 (solo lectura)

- [ ] **Step 1:** Contra bodega3 local (:5551, nunca 172.25.1.200), contar por tipo los clientes con `credito = 0` y con `credito IS NULL` entre `CONVENIADO` y `FUNCIONARIO`, y cuántos funcionarios con `funcionario.credito = 0`.
- [ ] **Step 2:** Reportarle a Diego los números en la respuesta. **No modificar ningún dato.** Si decide que algún 0 tiene que ser NULL, va en una migración aparte con su OK.

### Task 10: Desktop — ABM de grupos

**Files:**
- Create: `frc-sistemas-integrados-angular/src/app/modules/personas/grupo-convenio/` (`grupo-convenio.model.ts`, `grupo-convenio.service.ts`, `graphql/graphql-query.ts`, `list-grupo-convenio/`, `edit-grupo-convenio-dialog/`)
- Modify: `src/app/modules/personas/personas.module.ts`, `src/app/modules/personas/roles/roles.enum.ts` (`GRUPOS_CONVENIO = "GRUPOS CONVENIO"`, `COBRAR_CONVENIO = "COBRAR CONVENIO"`), menús `src/app/shared/components/side/side.component.ts` y `side-mini-variant/side-mini-variant.component.ts` (entrada "Grupos de convenio" junto a "Clientes")

**Interfaces:**
- Consumes: GraphQL de la Task 4.
- Produces: `GrupoConvenio` (modelo con `toInput()`), `GrupoConvenioService.onSearch(texto, activo, page, size)`, `onSave(input)`, `onDelete(id)`, `onGetActivos()` (lista para selectores).

- [ ] **Step 1:** Crear la rama `feature/grupos-convenio` en el checkout principal del desktop.
- [ ] **Step 2:** Lista paginada con `PaginacionLista`, filtro Todos/Activos/Inactivos (mismo patrón que proveedores, #665) y columnas Nombre, Descripción, Tope %, Límite, Clientes, Estado. Diálogo de alta y edición; tope y límite deshabilitados si el usuario no tiene `TESORERIA GESTIONAR` / ADMIN (el central igual lo controla). Borrar: si responde false, avisar "El grupo tiene clientes: quedó inactivo.". Estilos con las clases utilitarias de #772.
- [ ] **Step 3:** `npm run check` → sin errores.
- [ ] **Step 4:** Commit `feat(convenio): pantalla de grupos de convenio`.

### Task 11: Desktop — grupos en el alta y edición del cliente

**Files:**
- Modify: `src/app/modules/personas/clientes/add-cliente-dialog/add-cliente-dialog.component.{ts,html}`, `cliente.model.ts`, `cliente.service.ts`, `clientes/graphql/graphql-query.ts`

**Interfaces:**
- Consumes: `saveClienteGruposConvenio` (Task 5), `GrupoConvenioService.onGetActivos()` (Task 10).
- Produces: `ClienteService.onSaveClienteGruposConvenio(clienteId, grupoIds, principalId)`; `Cliente.gruposConvenio`, `Cliente.grupoPrincipal`, `Cliente.limiteCreditoEfectivo`, `Cliente.descuentoTopeEfectivo`.

- [ ] **Step 1:** Selector múltiple de grupos + selector del principal (oculto con un solo grupo, que queda principal). Se guarda **después** del cliente, encadenado igual que `guardarDescuentoTopeYCerrar`; si no cambió, no se llama. Si falla: `"El cliente se guardó, pero no se pudieron guardar los grupos de convenio."` y el diálogo queda abierto.
- [ ] **Step 2:** Crédito: `creditoControl` arranca en `null` (no 0) y un campo vacío se manda NULL (decisión 2). Bajo el campo, si está vacío y hay grupo principal con límite: "Usa el límite del grupo X: N".
- [ ] **Step 3:** `npm run check` → sin errores.
- [ ] **Step 4:** Commit `feat(convenio): grupos del cliente en el alta y la edición`.

### Task 12: Desktop — lista de clientes: grupo, filtro y "Cobrar grupo"

**Files:**
- Modify: `src/app/modules/personas/clientes/list-clientes/list-clientes.component.{ts,html}`, `cliente.service.ts` (`onSearchConFiltros` con `grupoConvenioId`)
- Create: `src/app/modules/personas/clientes/cobrar-grupo-dialog/cobrar-grupo-dialog.component.{ts,html,scss}`
- Modify: `src/app/modules/financiero/venta-credito/venta-credito.service.ts` (`onCobroConvenioPreview`, `onCobrarConvenioPorGrupo`)

**Interfaces:**
- Consumes: `onSearchWithFilters(..., grupoConvenioId, soloPrincipal)` (Task 7), `cobroConvenioPreview` / `cobrarConvenioPorGrupo` (Task 8), `onImprimirReporteCobroMultiplesClientes` (existente).

- [ ] **Step 1:** Columna "Grupo" (nombre del principal) y filtro por grupo junto al de tipo; cambiar el filtro vuelve a la página 1.
- [ ] **Step 2:** Botón "Cobrar grupo", visible solo con un grupo elegido y rol `COBRAR CONVENIO` (o ADMIN). Abre el diálogo: casilla "Incluir a los que tienen otro grupo principal" (apagada = `soloPrincipal: true`), tabla Cliente / Ventas abiertas / Deuda con casillas y "Todos" (tildados por defecto), total de lo tildado. Sin clientes con deuda: "No hay ventas a crédito abiertas en este grupo.".
- [ ] **Step 3:** Confirmar → `dialogoService.confirm` con "¿Cobrar las ventas de N cliente(s) del grupo X?" → mutation → éxito `"Se cobraron las ventas de N cliente(s)."` → ofrecer imprimir y llamar a `onImprimirReporteCobroMultiplesClientes` con lo que devolvió el central (`clienteId` + `ventaCreditoInputList` armados con `id` y `sucursalId`). Ante un corte de red, mismo manejo que `procesarAccionMasiva` (`avisoTrasMutacion` + recarga).
- [ ] **Step 4:** `npm run check` → sin errores.
- [ ] **Step 5:** Commit `feat(convenio): grupo en la lista de clientes y cobro por grupo`.

### Task 13: Desktop — tope efectivo en el cobro

**Files:**
- Modify: `src/app/modules/financiero/configuracion-cobro/configuracion-cobro.model.ts` (`ClienteTope`, `tieneTopePropio`, `porcentajeTopeDescuento`), `src/app/modules/personas/clientes/graphql/graphql-query.ts` (las 5 consultas que piden `descuentoTopePorcentaje` piden también `descuentoTopeEfectivo` y `grupoPrincipal { id nombre }`), `src/app/modules/pdv/comercial/venta-touch/pago-touch/pago-touch.component.ts` (`seguirDescuentoEnConvenio` copia `descuentoTopeEfectivo`)
- Test: `src/app/modules/financiero/configuracion-cobro/configuracion-cobro.model.spec.ts`

**Interfaces:**
- Produces: `ClienteTope = { descuentoTopePorcentaje?, descuentoTopeEfectivo?, nombre? } | null`; `tieneTopePropio` y `porcentajeTopeDescuento` usan `descuentoTopeEfectivo ?? descuentoTopePorcentaje`.

- [ ] **Step 1:** Casos en el spec (aunque Karma no corre, quedan escritos para cuando se arregle): efectivo 30 sin propio → `tieneTopePropio` true y 30%; propio 10 y efectivo 10 → 10; nada → global (Review Focus 1).
- [ ] **Step 2:** Implementar. El diálogo del cliente (`add-cliente-dialog`) sigue editando solo `descuentoTopePorcentaje`.
- [ ] **Step 3:** `npm run check` → sin errores.
- [ ] **Step 4:** Commit `feat(convenio): tope del grupo en el cobro y la factura`.

### Task 14: PWA — límite efectivo

**Files:**
- Modify: `frc-mobile-pwa/src/app/graphql/personas/cliente/graphql/graphql-query.ts` (líneas con `credito`: sumar `limiteCreditoEfectivo`), `src/app/domains/cliente/cliente.model.ts`, `src/app/pages/mis-finanzas/mis-finanzas.service.ts:162`, `src/app/pages/mis-finanzas/mis-finanzas.page.ts:243`
- Test: spec existente de `mis-finanzas.service`

- [ ] **Step 1:** Crear la rama `feature/grupos-convenio` en el checkout principal de la PWA.
- [ ] **Step 2:** Test que falla: un cliente con `credito: null` y `limiteCreditoEfectivo: 500000` resume con límite 500000.
- [ ] **Step 3:** Implementar con `cliente.limiteCreditoEfectivo ?? cliente.credito ?? 0` en los dos lugares.
- [ ] **Step 4:** `source ~/.nvm/nvm.sh && nvm use 20 && npm test -- --watch=false` → PASS.
- [ ] **Step 5:** Commit `feat(mis-finanzas): límite de crédito efectivo (grupo de convenio)`.

### Task 15: Caja gris

- [ ] **Step 1:** Con OK de Diego: filial y central contra bodega3/general6 local (V123.3 en la filial **antes** que V298.3 en el central; REFRESH de la suscripción en general6, sin prender `replication.sync`), desktop con `ng serve`. Usuarios de prueba propios, desactivados al final.
- [ ] **Step 2:** Recorrer: crear grupos (con y sin reglas, con cada nivel de permiso); asignar dos grupos y principal a un cliente; verificar en la filial el tope del grupo en factura y en convenio, y el aviso con el nombre del grupo; verificar el saldo con crédito NULL (hereda), 0 (bloquea) y propio; filtrar la lista por grupo; "Cobrar grupo" con selección parcial y con todos; imprimir el reporte; repetir el cobro (no queda nada abierto).
- [ ] **Step 3:** Matar todos los servidores levantados. Reportar en qué rama quedó cada repo (filial, central, desktop, PWA: `feature/grupos-convenio`).
