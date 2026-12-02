# Tope de descuento por cliente — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Un cliente puede tener su propio tope de descuento (%) que rige en la factura legal emitida desde el cobro; sin cliente rige el tope global.

**Architecture:** Columna nueva `personas.cliente.descuento_tope_porcentaje` (central, replica MAIN_TO_ALL al filial). El central la edita con una mutation aparte; el filial la expone y valida el descuento del F9 al emitir la factura. El desktop agrega F9 al diálogo de factura: cierra sin emitir, el cobro aplica el descuento con el tope del cliente y se vuelve a F12.

**Tech Stack:** Spring Boot 2.7 / Java 11 / GraphQL kickstart / Flyway / PostgreSQL (central y filial); Angular + Karma/Jasmine (desktop).

**Spec:** `angular/franco-system-backend-servidor/docs/superpowers/specs/2026-11-28-tope-descuento-por-cliente-design.md`

## Global Constraints

- Solo se trabaja dentro de `~/Documentos/infinity` (CLAUDE.md del workspace). Nunca `~/Documentos/angular/...`.
- Rama `feature/tope-descuento-cliente` desde `origin/develop` en el **checkout principal** de cada repo (central ya creada). No tocar ni commitear `application.properties`.
- Migraciones con sufijo `.3`: filial `V118.3__espejo_cliente_tope_descuento.sql`, central `V290.3__cliente_tope_descuento.sql` (mayores en todas las ramas remotas: filial 117, central 289 al 2026-11-28; re-verificar antes de commitear).
- Compilar/testear backends en un worktree detached (`./mvnw` borra `target/`), nunca levantar servidores (solo Diego lo hace).
- Porcentaje: `(0, 100]`, escala 2 (`NUMERIC(6,2)`), NULL = rige el global.
- Permiso para editar el tope del cliente: `TESORERIA GESTIONAR` (`TesoreriaSecurityService.requireGestionar()`).
- Convenio y delivery no se tocan.
- Orden de despliegue: filial → central → desktop.

## Review Focus

1. Un `saveCliente` del central (edicion normal o el que dispara la factura del filial) sobre un cliente con tope → el tope se conserva (test en Task 3).
2. Cajero cambia de cliente entre el F9 y la emision a uno con tope menor → la factura no se emite, ni en desktop ni en filial (tests en Task 2 y Task 7).
3. Cobro con pago de tarjeta ya cargado y F9 en la factura → no se abre el descuento, aviso (test en Task 8).
4. `finalizarConFacturaHabilitado` con saldo pendiente → F12 abre la factura pero no deja emitir (tests en Task 7 y Task 8).
5. Factura silenciosa / desktop viejo sin `descuentoCobro` → el filial no rechaza nada (test en Task 2).

---

## FILIAL — `~/Documentos/infinity/franco-system-backend-filial`

### Task 1: Espejo de la columna y campo en Cliente

**Files:**
- Create: `src/main/resources/db/migration/V118.3__espejo_cliente_tope_descuento.sql`
- Modify: `src/main/java/com/franco/dev/domain/personas/Cliente.java`
- Modify: `src/main/resources/graphql/personas/cliente.graphqls` (type `Cliente`)

**Interfaces:**
- Produces: `Cliente.getDescuentoTopePorcentaje(): BigDecimal` (nullable); campo GraphQL `Cliente.descuentoTopePorcentaje: Float`.

- [ ] **Step 1:** `git checkout -b feature/tope-descuento-cliente origin/develop` en el checkout principal del filial.
- [ ] **Step 2:** Migracion, estilo de `V112.3__espejo_configuracion_cobro_tope_descuento.sql`: `ALTER TABLE personas.cliente ADD COLUMN IF NOT EXISTS descuento_tope_porcentaje NUMERIC(6, 2);` sin DEFAULT ni CHECK, cabecera "ESTA VA ANTES QUE LA DEL CENTRAL (V290.3)" y `COMMENT ON COLUMN` ("Tope de descuento propio del cliente en % del total; NULL = rige el global").
- [ ] **Step 3:** `@Column(name = "descuento_tope_porcentaje") private BigDecimal descuentoTopePorcentaje;` en `Cliente` y `descuentoTopePorcentaje: Float` en el type.
- [ ] **Step 4:** En worktree: `./mvnw -q test -Dtest=SchemaGraphqlCompletoTest` → PASS.
- [ ] **Step 5:** Commit `feat(clientes): espejo del tope de descuento por cliente`.

### Task 2: Validacion del tope al emitir la factura

**Files:**
- Create: `src/main/java/com/franco/dev/service/financiero/TopeDescuentoFacturaValidator.java`
- Modify: `src/main/java/com/franco/dev/graphql/financiero/input/FacturaLegalInput.java` (+`private Double descuentoCobro;`)
- Modify: `src/main/resources/graphql/financiero/factura-legal.graphqls` (input `FacturaLegalInput`: `descuentoCobro: Float`)
- Modify: `src/main/java/com/franco/dev/graphql/financiero/FacturaLegalGraphQL.java:214` (`saveFacturaLegal`)
- Test: `src/test/java/com/franco/dev/service/financiero/TopeDescuentoFacturaValidatorTest.java`

**Interfaces:**
- Consumes: `ClienteService.findById(Long)`, `ConfiguracionCobroService.findOrDefault()` (`getDescuentoConTope()`, `getDescuentoTopePorcentaje()`), Task 1.
- Produces: `void validar(Long clienteId, Double descuentoCobro, Double totalFinal, Double descuento)`, lanza `GraphQLException`.

Regla: `descuentoCobro == null || <= 0` → no valida. Base = `totalFinal + (descuento ?? 0)`. Porcentaje = el del cliente si no es null; si no, el global solo si `descuentoConTope`; si no hay ninguno, no valida. Tope = `floor(base × pct) / 100` en centesimos, como `topeDescuento` del desktop; rechaza si `round(descuentoCobro×100) > round(tope×100) + 100` (1 unidad de tolerancia).

- [ ] **Step 1: Tests que fallan** (mocks de los dos servicios):
  - `sinDescuentoCobroNoValida`: `validar(5L, null, 80000d, 20000d)` no lanza y no consulta servicios.
  - `clienteConTopePropioPermiteMasQueElGlobal`: cliente 25%, global 10% con tope, `validar(5L, 25000d, 75000d, 25000d)` no lanza.
  - `clienteConTopePropioRechazaSiPasa`: cliente 25%, `validar(5L, 30000d, 70000d, 30000d)` lanza; el mensaje contiene `"25"` y `"cliente"`.
  - `clienteConTopeMenorQueElGlobalManda`: cliente 5%, global 15% → `validar(5L, 10000d, 90000d, 10000d)` lanza.
  - `sinTopeDelClienteUsaElGlobal`: cliente null, global 10% → `validar(5L, 15000d, 85000d, 15000d)` lanza; `validar(5L, 10000d, 90000d, 10000d)` no.
  - `sinClienteYGlobalSinTopeNoValida`: `validar(null, 50000d, 50000d, 50000d)` con global `descuentoConTope=false` no lanza.
- [ ] **Step 2:** En worktree `./mvnw -q test -Dtest=TopeDescuentoFacturaValidatorTest` → FAIL (clase no existe).
- [ ] **Step 3:** Implementar el validator (`@Service`, `@AllArgsConstructor`). Mensaje: `"El descuento supera el tope del cliente (X%)."` o `"El descuento supera el tope del X% del total."`. Agregar campo al input y al schema.
- [ ] **Step 4:** En `saveFacturaLegal`, dentro del `try`, despues del chequeo de `pdvId` y **antes** de `exigirSinFacturaVigente`: `topeDescuentoValidator.validar(entity.getClienteId(), entity.getDescuentoCobro(), entity.getTotalFinal(), entity.getDescuento());`. Si el `catch` del metodo envuelve excepciones, verificar que la `GraphQLException` sale con su mensaje. La llamada interna de `VentaGraphQL:587` no setea `descuentoCobro`: no se toca.
- [ ] **Step 5:** `./mvnw -q test -Dtest='TopeDescuentoFacturaValidatorTest,FacturaLegalGraphQLCajaTest,SchemaGraphqlCompletoTest'` → PASS (si `FacturaLegalGraphQLCajaTest` construye el resolver a mano, agregarle el mock).
- [ ] **Step 6:** Commit `feat(facturacion): validar tope de descuento por cliente al emitir`.

---

## CENTRAL — `~/Documentos/infinity/angular/franco-system-backend-servidor` (rama ya creada)

### Task 3: Columna, campo y conservarlo en saveCliente

**Files:**
- Create: `src/main/resources/db/migration/V290.3__cliente_tope_descuento.sql`
- Modify: `src/main/java/com/franco/dev/domain/personas/Cliente.java`
- Modify: `src/main/resources/graphql/personas/cliente.graphqls` (type `Cliente`)
- Modify: `src/main/java/com/franco/dev/graphql/personas/ClienteGraphQL.java:104-112` (`saveCliente`)
- Test: `src/test/java/com/franco/dev/graphql/personas/ClienteDescuentoTopeTest.java`

**Interfaces:**
- Produces: `Cliente.descuentoTopePorcentaje: BigDecimal` / GraphQL `Float`.

- [ ] **Step 1:** Migracion: `ADD COLUMN IF NOT EXISTS descuento_tope_porcentaje NUMERIC(6,2) NULL` + `CHECK (descuento_tope_porcentaje IS NULL OR (descuento_tope_porcentaje > 0 AND descuento_tope_porcentaje <= 100))` con nombre `cliente_descuento_tope_porcentaje_chk`; cabecera: "ESTA VA DESPUES DEL ESPEJO DEL FILIAL (V118.3)". Campo en entidad y type.
- [ ] **Step 2: Test que falla** `saveClienteConservaElTopeDeDescuento` (setup como `ClienteCreditoRolTest`): previo con id 9 y tope 25 → `saveCliente(input con id 9, sin el campo)` → el `Cliente` guardado (captor de `service.save`) tiene `25.00`.
- [ ] **Step 3:** `./mvnw -q test -Dtest=ClienteDescuentoTopeTest` en worktree → FAIL.
- [ ] **Step 4:** En `saveCliente`, junto a `setSaldoActual(previo...)`: `if (previo != null) e.setDescuentoTopePorcentaje(previo.getDescuentoTopePorcentaje());`. Revisar con `grep -rn "new Cliente()\|map(.*Cliente.class" src/main/java` otros guardados que reconstruyan un cliente existente y aplicar lo mismo.
- [ ] **Step 5:** Tests PASS + `SchemaSinCamposDuplicadosTest`.
- [ ] **Step 6:** Commit `feat(clientes): tope de descuento propio del cliente`.

### Task 4: Mutation `saveClienteDescuentoTope`

**Files:**
- Modify: `ClienteGraphQL.java` (inyectar `TesoreriaSecurityService`), `cliente.graphqls` (`extend type Mutation`)
- Test: `ClienteDescuentoTopeTest.java`

**Interfaces:**
- Produces: `saveClienteDescuentoTope(clienteId: ID!, porcentaje: Float): Cliente!` — `porcentaje` null = quitar el tope. Java: `Cliente saveClienteDescuentoTope(Long clienteId, BigDecimal porcentaje)`.

- [ ] **Step 1: Tests que fallan:**
  - `sinTesoreriaGestionarNoGuarda`: `requireGestionar` lanza → `assertThrows` y `never().save`.
  - `porcentajeFueraDeRangoSeRechaza`: `"0"`, `"-1"`, `"100.01"`, `"0.004"` → `GraphQLException`.
  - `guardaRedondeadoAEscala2`: `"33.333"` → `33.33`.
  - `nullQuitaElTope`: previo 25 → `null` → guardado con null.
  - `clienteInexistente`: id sin fila → `GraphQLException("No existe el cliente 99")`.
- [ ] **Step 2:** FAIL. **Step 3:** Implementar: `seg.requireGestionar()` primero; `porcentaje` con la misma validacion que `ConfiguracionCobroGraphQL.porcentaje` (mensaje: "El tope de descuento del cliente tiene que ser mayor a 0 y hasta 100. Vacío = usa el tope general."); carga, setea, `service.save`.
- [ ] **Step 4:** Si `ControlRolMatrizTest` enumera mutations, agregar la fila `saveClienteDescuentoTope → GEST`. Correr `ClienteDescuentoTopeTest,ControlRolMatrizTest,ClienteCreditoRolTest` → PASS.
- [ ] **Step 5:** Commit `feat(clientes): mutation para el tope de descuento del cliente`.

---

## DESKTOP — `~/Documentos/infinity/angular/frc-sistemas-integrados-angular`

### Task 5: Modelo y tope con cliente

**Files:**
- Modify: `src/app/modules/personas/clientes/cliente.model.ts` (`descuentoTopePorcentaje?: number`)
- Modify: `src/app/modules/personas/clientes/graphql/graphql-query.ts` (agregar `descuentoTopePorcentaje` a `cliente { ... }` de `clientePorPersonaDocumentoDetallado` y a la query de `clienteById`)
- Modify: `src/app/modules/financiero/configuracion-cobro/configuracion-cobro.model.ts:67-106`
- Test: `configuracion-cobro.model.spec.ts`

**Interfaces:**
- Produces (todas con `cliente?: { descuentoTopePorcentaje?: number; nombre?: string } | null` como ultimo parametro opcional, sin romper llamadas actuales):
  `topeDescuento(total, config, cliente?)`, `descuentoPermitido(desc, total, config, cliente?)`, `mensajeTopeDescuento(config, cliente?)`, `tieneTopePropio(cliente?): boolean`.

- [ ] **Step 0:** `git checkout -b feature/tope-descuento-cliente origin/develop`.
- [ ] **Step 1: Tests que fallan:**
  - `topeDescuento(100000, {descuentoConTope:false}, {descuentoTopePorcentaje:25})` → `25000`.
  - `topeDescuento(100000, conTope(10), {descuentoTopePorcentaje:5})` → `5000`.
  - `topeDescuento(100000, conTope(10), {descuentoTopePorcentaje:null})` → `10000`.
  - `mensajeTopeDescuento(conTope(10), {descuentoTopePorcentaje:25, nombre:'JUAN'})` contiene `'25%'` y `'JUAN'`.
  - Los tests existentes siguen pasando sin cambios.
- [ ] **Step 2:** `npx ng test --watch=false --include='**/configuracion-cobro.model.spec.ts'` → FAIL.
- [ ] **Step 3:** Implementar: si `cliente?.descuentoTopePorcentaje > 0` ese pct reemplaza al global (misma aritmetica en centesimos); si no, como hoy.
- [ ] **Step 4:** PASS. **Step 5:** Commit `feat(pdv): tope de descuento propio del cliente en el modelo`.

### Task 6: Campo en el diálogo de cliente

**Files:**
- Modify: `src/app/modules/personas/clientes/add-cliente-dialog/add-cliente-dialog.component.{ts,html}`
- Create: `src/app/modules/personas/clientes/graphql/saveClienteDescuentoTope.ts`; Modify: `graphql-query.ts`, `cliente.service.ts`
- Test: `add-cliente-dialog.component.spec.ts`

**Interfaces:**
- Consumes: Task 4 mutation.
- Produces: `ClienteService.onSaveClienteDescuentoTope(clienteId: number, porcentaje: number | null): Observable<Cliente>` (contra el central, `servidor = true`, como `onSaveCliente`).

- [ ] **Step 1: Tests que fallan:** sin `ROLES.TESORERIA_GESTIONAR` (ni ADMIN) `descuentoTopeControl` esta deshabilitado; con el rol y el valor cambiado, tras guardar el cliente se llama `onSaveClienteDescuentoTope(id, 25)`; sin cambio no se llama; vacio → `null`.
- [ ] **Step 2:** FAIL. **Step 3:** `descuentoTopeControl = new FormControl<number|null>(null, [Validators.min(0.01), Validators.max(100)])`, label "Tope de descuento (%)", hint "Vacío = usa el tope general". Se carga desde el cliente editado; se guarda **despues** de que `onSaveCliente` devuelva el id, solo si cambio.
- [ ] **Step 4:** PASS. **Step 5:** Commit `feat(clientes): editar el tope de descuento del cliente`.

### Task 7: F9 en el diálogo de factura

**Files:**
- Modify: `src/app/modules/financiero/factura-legal/add-factura-legal-dialog/add-factura-legal-dialog.component.{ts,html}`
- Modify: `src/app/modules/financiero/factura-legal/factura-legal.model.ts` (`FacturaLegalInput.descuentoCobro?: number`; `toInput` lo copia)
- Test: `add-factura-legal-dialog.component.spec.ts`

**Interfaces:**
- `FacturaLegalData` suma: `permitirDescuento?: boolean`, `puedeEmitir?: boolean` (undefined = true), `clientePrecargado?: Cliente`, `descuentoCobro?: number` (la parte F9 del descuento, moneda de la empresa).
- Cierre nuevo: `matDialogRef.close({ pedirDescuento: true, cliente: Cliente })`.
- Produces para Task 8: ese resultado de cierre.

- [ ] **Step 1: Tests que fallan:**
  - `F9 con permitirDescuento y cliente con id cierra con pedirDescuento`: keydown F9 → `close({pedirDescuento:true, cliente})`, no llama `onSaveFactura`.
  - `F9 sin cliente con id avisa y no cierra`.
  - `F9 sin permitirDescuento no hace nada`.
  - `puedeEmitir false: onGuardar no emite` y el boton de emitir esta `disabled`.
  - `clientePrecargado carga el cliente al abrir` (llama `setCliente` con el).
  - `no emite si descuentoCobro supera el tope del cliente elegido`: `descuentoCobro: 30000`, total 100000, cliente 25% → `onGuardar` avisa con `mensajeTopeDescuento` y no llama al servicio. Necesita la config de cobro: inyectar `ConfiguracionCobroService` y leer `onGetConfiguracionPdv()` en `ngOnInit` (si falla, `null` = solo cuenta el tope del cliente).
  - `manda descuentoCobro en el input al emitir`.
- [ ] **Step 2:** FAIL. **Step 3:** Implementar: `@HostListener('document:keydown', ...)` para F9 (o extender el existente); boton "Descuento (F9)" visible solo con `permitirDescuento`. La base del tope es `totalFinalControl.value` (bruto); el chequeo usa `descuentoPermitido(descuentoCobro, bruto, configCobro, selectedCliente)` de Task 5. Texto del boton deshabilitado: "Complete el pago para emitir".
- [ ] **Step 4:** PASS. **Step 5:** Commit `feat(facturacion): descuento F9 desde la factura con el tope del cliente`.

### Task 8: Cobro — abrir factura, recibir el pedido de descuento

**Files:**
- Modify: `src/app/modules/pdv/comercial/venta-touch/pago-touch/pago-touch.component.ts` (`onFactura` ~1452, `abrirDialogoFactura` ~1520, `onDescuento` ~1332)
- Test: `pago-touch.component.spec.ts`

**Interfaces:**
- Consumes: Task 5 (`topeDescuento(..., cliente)`), Task 7 (`FacturaLegalData` nuevos campos y cierre `pedirDescuento`).
- Produces: `onDescuento(cliente?: Cliente): void`.

- [ ] **Step 1: Tests que fallan:**
  - `con finalizarConFactura y saldo pendiente abre la factura con puedeEmitir false` (hoy avisa y no abre).
  - `con saldo cero abre con puedeEmitir true, permitirDescuento true y clientePrecargado = selectedCliente`.
  - `pedirDescuento con tarjeta en el cobro avisa y no abre DescuentoDialog`: linea con `formaPago.descripcion == 'TARJETA'` → `openWarn("Hay un pago con tarjeta: aplique el descuento antes de pasar la tarjeta.")`.
  - `pedirDescuento con descuento ya cargado avisa` ("Ya hay un descuento en este cobro; quítelo para aplicar el del cliente.").
  - `pedirDescuento abre DescuentoDialog con el tope del cliente`: cliente 25%, valor 100000, global 10% → `data.tope == 25000` y `mensajeTope` contiene `'25%'`; guarda `selectedCliente`.
  - `F12 manda descuentoCobro`: con una linea F9 de 20000 y sin descuento precargado → `data.descuentoCobro == 20000`; con solo el precargado → `0`.
- [ ] **Step 2:** FAIL. **Step 3:** Implementar:
  - `onFactura`: con `finalizarConFacturaHabilitado` y saldo pendiente, ya no corta: abre con `puedeEmitir: false`.
  - `abrirDialogoFactura`: pasa `permitirDescuento: true`, `puedeEmitir`, `clientePrecargado: this.selectedCliente`, `descuentoCobro` (suma de lineas `descuento` menos la precargada de `data.descuento`, convertida igual que `descuento` en `onFactura`).
  - En el `afterClosed`, antes de lo actual: `if (res?.pedirDescuento) { this.selectedCliente = res.cliente; this.onDescuento(res.cliente); return; }` (tarjeta → aviso primero).
  - `onDescuento(cliente?)`: pasa `cliente` a `topeDescuento` y `mensajeTopeDescuento`; el resto igual.
  - `avisarDescuentoPrecargadoSobreTope` y delivery: sin cambios (global).
- [ ] **Step 4:** `npx ng test --watch=false --include='**/pago-touch/**/*.spec.ts'` → PASS, incluidos `convenio-sin-mezcla.spec.ts` y `cotizacion-delivery.spec.ts`.
- [ ] **Step 5:** Commit `feat(pdv): descuento del cliente desde la factura en el cobro`.

### Task 9: Verificacion final

- [ ] `npx ng test --watch=false` (desktop completo) y `./mvnw -q test` en worktrees de central y filial → todo PASS; borrar los worktrees.
- [ ] Re-verificar numeros de migracion contra todas las ramas remotas.
- [ ] Pasos de prueba manual para Diego (no levantar servidores): cliente con 25%, venta 100.000, F12 → RUC → F9 → 25.000 OK / 26.000 rechazado → pagar → F12 → emitir; mismo flujo sin cliente → tope global; con tarjeta → aviso.
- [ ] Informar en que rama quedo cada repo.
