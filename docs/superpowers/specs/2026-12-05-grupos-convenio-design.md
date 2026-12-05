# Grupos de convenio para clientes (#735)

Fecha: 2026-12-05 · Repos: filial, central, desktop, PWA · Issue: central #735

## Intención

Que el sistema registre a qué grupo de convenio pertenece cada cliente conveniado (por ejemplo:
funcionarios de la Bodega, del Restaurante, de la Farmacia), que esos grupos puedan compartir reglas
de descuento y de límite, y que a fin de mes se pueda cobrar **por grupo** en vez de cliente por
cliente.

## Cómo funciona hoy (develop)

- `personas.cliente`: `tipo` (CONVENIADO), `credito` (límite), `descuento_tope_porcentaje` (tope propio,
  V118.3 filial). No existe ninguna entidad de grupo.
- **Tope de descuento**: en la filial, `TopeDescuentoFacturaValidator.topePropio()` decide: el del
  cliente (> 0) o, si no tiene, el global de `ConfiguracionCobro`. El desktop toma el tope del cliente en
  `pago-touch` (`descuentoTopePorcentaje`) y lo valida antes de mandar la venta.
- **Límite de crédito**: el central calcula `Cliente.saldo` (`ClienteResolver.saldo`) =
  `credito − Σ valorTotal de ventas a crédito ABIERTO`. El desktop (`add-venta-credito-dialog`) rechaza la
  venta a crédito si el total supera ese saldo.
- **Cobro de convenio**: en Ventas a crédito (desde Clientes) se elige un cliente, se filtran las abiertas,
  "Cobrar todo" o "Cobrar selección" las pasa a FINALIZADO con `fecha_cobro` en el central
  (`finalizarVentaCredito`, una llamada por venta) y se imprime el reporte de cobro. No mueve caja, banco
  ni tesorería.

## Objetivos

1. **Grupos de convenio (ABM)** en el central: nombre, descripción, activo, tope de descuento (%) y límite
   de crédito, los dos opcionales.
2. **Pertenencia N:M** cliente ↔ grupo con **un único principal**. Si el cliente tiene al menos un grupo,
   tiene exactamente un principal.
3. **Reglas del grupo principal**, con esta precedencia (la propia del cliente gana):
   - Tope de descuento: cliente (> 0) → grupo principal (> 0, grupo activo) → global.
   - Límite de crédito: cliente **no NULL** (incluido 0, que sigue siendo un bloqueo) → grupo principal
     (> 0, grupo activo) → 0. Ver decisión 2.
4. **Cobro consolidado por grupo**: igual que el cobro de convenio de hoy (finalizar ventas a crédito +
   reporte), pero para todos los clientes del grupo a la vez, con vista previa y selección.
5. **Clientes (desktop)**: elegir grupos y principal en el alta y la edición; columna y filtro por grupo
   en la lista.

## No-objetivos

- **Tesorería, caja mayor y banco: no se tocan.** El cobro consolidado no registra ingresos de dinero, igual
  que el cobro de hoy.
- Sin pago parcial ni imputación por cuota: se finalizan ventas completas, como hoy.
- Sin anulación del cobro consolidado (hoy finalizar tampoco se revierte).
- El crédito en la otra empresa (`ConvenioRemoto`, #632) no cambia salvo que lee el límite efectivo
  (decisión 3).
- PWA: solo pasa a mostrar el límite efectivo (decisión 3); no muestra el grupo.
- El convenio sigue sin admitir descuento en el PDV (#284). El tope del grupo rige donde hoy rige el tope
  del cliente: factura legal desde el cobro y la venta por convenio con descuento del cliente (#291).

## Anti-objetivos

- Que el POS dependa de la conexión al central para conocer el tope del grupo.
- Que un cliente quede con dos principales o con grupos y sin principal.
- Cambiar el resultado para un cliente sin grupos: todo tiene que seguir exactamente igual que hoy.

## Decisiones de Diego (2026-12-05)

1. **Permisos con el mismo peso que hoy.** Crear y editar grupos sin reglas: rol nuevo
   `GRUPOS CONVENIO`. Poner o cambiar el tope de un grupo: lo mismo que el tope del cliente hoy
   (`TESORERIA GESTIONAR`, `saveClienteDescuentoTope`). Poner o cambiar el límite de un grupo: lo mismo que
   cambiar `credito` hoy (superusuario, `ClienteGraphQL.protegerCredito`). Meter o sacar a un cliente de un
   grupo **con** límite: lo mismo que cambiarle el crédito a ese cliente (si es funcionario, también
   `RRHH GESTIONAR`/`RRHH CONFIG`); de un grupo **con** tope: `TESORERIA GESTIONAR`; de un grupo sin
   reglas: el permiso de editar el cliente.
2. **`credito` NULL = sin definir, 0 = bloqueado.** Solo NULL hereda el límite del grupo. Antes de
   desplegar hay que contar en prod (copia local bodega3) cuántos clientes CONVENIADO/FUNCIONARIO tienen 0
   y si alguno debería ser NULL; **no se migra ningún dato** sin que Diego lo decida. Revisar que el alta
   de cliente y la sincronización con `funcionario.credito` no conviertan un vacío en 0.
3. **Límite efectivo para todos los lectores.** El central expone `limiteCreditoEfectivo` en `Cliente`, y
   lo usan `ClienteResolver.saldo`, `ConvenioRemotoService` (hoy lee `cliente.credito`, línea ~106) y la
   PWA (`mis-finanzas.service.ts`, `resumirCredito`, que usan Inicio y Mis finanzas).
4. **El tope del grupo habilita el descuento en convenio.** Donde hoy se pregunta si el cliente tiene tope
   propio (desktop `tieneTopePropio` en `pago-touch`; filial, venta por convenio #291) se pregunta si tiene
   tope efectivo de cliente o de grupo. El global sigue sin habilitar descuento en convenio.

5. **El cobro por grupo va en la lista de Clientes, no en una pantalla nueva.** La lista ya cobra varios
   clientes a la vez ("Cobrar todo" → `finalizarVentaCreditos`) e imprime un reporte combinado; se le suma
   el filtro por grupo y el botón "Cobrar grupo" con vista previa. Sin PDF nuevo.

## Enfoques considerados

- **A. Replicar los grupos a la filial (elegido).** Dos tablas nuevas en el central, MAIN_TO_ALL, con su
  espejo en la filial; la filial resuelve la precedencia localmente. Un cambio en el grupo rige al instante
  para todos sus clientes. Costo: dos tablas en la réplica y la filial primero.
- B. Copiar la regla al cliente (el central escribe el tope efectivo en cada fila de cliente). Descartado:
  cambiar un grupo reescribe a todos sus clientes en masa y un fallo a mitad deja topes viejos sin aviso.
- C. La filial consulta al central en cada venta. Descartado: el POS deja de funcionar sin conexión.

## Diseño

### Datos (central, réplica MAIN_TO_ALL)

```
personas.grupo_convenio
  id bigserial PK
  nombre varchar not null           -- único (case-insensitive)
  descripcion varchar
  descuento_tope_porcentaje numeric(5,2) null   -- 0 < x <= 100; null = sin regla
  limite_credito numeric(18,2) null             -- > 0; null = sin regla, en la moneda de la empresa
  activo boolean not null default true
  creado_en timestamp, usuario_id bigint

personas.cliente_grupo_convenio
  id bigserial PK
  cliente_id bigint not null FK personas.cliente
  grupo_convenio_id bigint not null FK personas.grupo_convenio
  principal boolean not null default false
  creado_en timestamp, usuario_id bigint
  unique (cliente_id, grupo_convenio_id)
  unique index parcial (cliente_id) where principal   -- un solo principal
```

- Migraciones: **filial V123.3** (espejo, primero) y **central V298.3** (tablas + `replication_table` +
  `ALTER PUBLICATION central_pub ADD TABLE` en la misma migración, como V285.3/V292.3). Antes de crear,
  volver a mirar el mayor número en todas las ramas remotas.
- "Al menos un principal si tiene grupos" lo garantiza el servicio (no se puede con constraint simple).

### Central

- `GrupoConvenio`, `ClienteGrupoConvenio` (dominio, repos, servicios, GraphQL).
- ABM: `grupoConvenio`, `gruposConvenio(texto, activo, page, size)`, `saveGrupoConvenio`,
  `deleteGrupoConvenio` (solo sin clientes; si tiene, se inactiva).
- `saveClienteGruposConvenio(clienteId, grupoIds[], principalId)`: reemplaza la pertenencia del cliente
  en una transacción; valida que `principalId ∈ grupoIds` y que haya principal si la lista no está vacía.
- `Cliente.gruposConvenio` y `Cliente.grupoPrincipal` como campos del tipo GraphQL.
- `ClienteResolver.saldo`: el límite pasa a ser el **límite efectivo** (`credito` no NULL; si no, el del
  grupo principal activo > 0; si no, 0). Nuevo campo `limiteCreditoEfectivo`, que lee también
  `ConvenioRemotoService`.
- `onSearchWithFilters` gana `grupoConvenioId` opcional (filtra por pertenencia, principal o no).
- **Cobro consolidado**:
  - `cobroConvenioPreview(grupoConvenioId, soloPrincipal = true, hasta)`: por cliente, deuda abierta y
    cantidad de ventas a crédito ABIERTO, con **una consulta agregada** (no una por cliente).
  - `cobrarConvenioPorGrupo(grupoConvenioId, clienteIds[], soloPrincipal, hasta)`: en una transacción
    finaliza las ventas abiertas de esos clientes (misma lógica que `finalizarVentaCreditos`: estado
    FINALIZADO + `fecha_cobro`), y devuelve el resumen.
  - Sin PDF nuevo: el desktop imprime el reporte combinado que ya existe
    (`imprimirReporteCobroVentaCreditoMultiples`) con los clientes cobrados.
- Permisos (issue #177: roles leídos de la base por un `*SecurityService`, no por anotación): un
  `ConvenioSecurityService` nuevo según la decisión 1, más `COBRAR CONVENIO` para el cobro consolidado
  (ADMIN pasa siempre). Los roles nuevos se siembran en la migración del central.

### Filial

- Espejo de las dos tablas (entidades de solo lectura, llegan por réplica).
- `TopeDescuentoFacturaValidator.topePropio()` → precedencia cliente → grupo principal → global. El mensaje
  dice de dónde sale el tope ("del cliente", "del grupo Bodega" o el global).
- Venta por convenio (#291): el descuento se habilita con el tope del cliente **o** del grupo principal
  (decisión 4).
- `Cliente` (GraphQL de la filial) expone `descuentoTopeEfectivo` y `grupoPrincipal` para el desktop.

### Desktop

- Pantalla **Grupos de convenio** (Personas): lista con filtro Todos/Activos/Inactivos + diálogo de alta y
  edición.
- **Alta/edición de cliente**: selector múltiple de grupos + cuál es el principal (si hay uno solo, es el
  principal sin preguntar).
- **Lista de clientes**: columna "Grupo" (el principal) y filtro por grupo.
- `pago-touch` y factura legal: usar `descuentoTopeEfectivo` en lugar de `descuentoTopePorcentaje`;
  `tieneTopePropio` mira el efectivo (cliente o grupo), no el global.
- Alta/edición de cliente: el crédito vacío se guarda NULL, no 0 (decisión 2).
- **Cobro por grupo, sobre la lista de Clientes** (decisión 5): con un grupo elegido en el filtro aparece
  "Cobrar grupo" → diálogo de vista previa (cliente, ventas abiertas, deuda; casillas y "Todos"; por
  defecto solo los de grupo principal, con opción "todos los del grupo") → confirmar → el central finaliza
  en una transacción → se ofrece imprimir el reporte combinado de hoy. "Cobrar todo" e "Imprimir recibo"
  por selección siguen como están.

### PWA

- `mis-finanzas.service.ts`: `resumirCredito` usa `limiteCreditoEfectivo` en lugar de `credito`.

### Orden de despliegue

Filial primero (espejo), central después (tablas + publicación + campos nuevos), desktop y PWA al
final. Los campos GraphQL viejos (`credito`, `descuentoTopePorcentaje`) se mantienen.

## Lo que queda a criterio del que construye

- Nombres de componentes y rutas del desktop, siguiendo los módulos existentes.
