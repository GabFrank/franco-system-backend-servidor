# Plan: guardar en la base los conteos de efectivo de la caja mayor (#815)

Rama `feature/financiero-conteo-caja-mayor` en central y desktop, desde `origin/develop` (24/12/2026).
Estado: **auditado (dos ejes) y aprobado por Franco el 24/12/2026**. Issue asignado a `maurolando`.

## Cómo está hoy

- `conteo-caja-dialog` (desktop) guarda las cantidades por billete en `localStorage`, una clave por caja y moneda.
  Cada conteo pisa al anterior.
- Al central solo llega «Crear ajuste» (`ajustarCajaVirtualPorConteo`): un movimiento `AJUSTE` con los dos totales en
  la descripción. Sin diferencia el botón está deshabilitado y no queda constancia de que se contó.

## Diseño

### Central

Tablas nuevas en `financiero`, solo del central (**no** van en `configuraciones.replication_table`, igual que
`retiro_verificacion`, V214.5). Son nuevas y no se reusa `financiero.conteo`: esa es del PDV, tiene PK con sucursal y replica.

- `caja_virtual_conteo`: `id`, `caja_virtual_id`, `moneda_id`, `usuario_id` (nullable), `creado_en`, `saldo_sistema`, `contado`,
  `diferencia` (los tres `numeric(18,4)`), `movimiento_id` (nullable, FK al `AJUSTE`, única).
  Índice `(caja_virtual_id, id DESC)`.
- `caja_virtual_conteo_detalle`: `id`, `conteo_id`, `valor`, `cantidad` (entero > 0). Única `(conteo_id, valor)`.
  Se guarda el **valor** y no el id del billete: si la denominación se recrea, el conteo viejo sigue leyéndose igual.

Migración **`V311.1`** (última en `develop`: `V310.1`; re-verificar antes de cada push). Solo `CREATE TABLE` / `CREATE INDEX`.
Sin espejo en el filial: N/A porque las tablas no se publican. Sin variables de entorno ni carpetas nuevas.

Las FK van sin `CASCADE`: una caja con conteos ya no se puede borrar (se desactiva). Es a propósito, el conteo es evidencia.

API (`ajuste-de-saldo.graphqls`):

- `guardarConteoCajaVirtual(cajaVirtualId, monedaId, saldoEsperado, billetes: [BilleteContadoInput!]!, contado: Float!, ajustar: Boolean = false, claveIdempotencia: String): ConteoCajaVirtual!`
- `ConteoCajaVirtual`: `id`, `moneda`, `usuario`, `creadoEn`, `saldoSistema`, `contado`, `diferencia`, `movimientoId`,
  `ajusteAnulado` (sale de `movimiento.activo = false`) y `billetes { valor cantidad }`.
- `conteosCajaVirtual(cajaVirtualId, monedaId, page, size): ConteoCajaVirtualPage`, del más nuevo al más viejo, con la forma
  de página de `movimiento-caja-virtual.graphqls`.
- `ajustarCajaVirtualPorConteo` conserva su firma, para los desktop sin actualizar. Pasa por el mismo servicio: guarda el
  conteo sin detalle de billetes y lo enlaza.

Reglas, en `AjusteDeSaldoService`:

- **El central calcula todo**: `contado = Σ valor × cantidad`, `saldo_sistema` es el saldo leído con lock y refrescado,
  `diferencia = contado − saldo_sistema`.
- `contado` es solo control: si no coincide con la suma del central, se rechaza (lo guardado sería otra cosa que lo visto).
  Se mantiene el `TOPE` de hoy.
- Rechaza un valor que no sea una denominación **activa** de esa moneda, una cantidad ≤ 0 o un valor repetido. La lista vacía vale: es
  una caja vacía, contado 0.
- `saldoEsperado` distinto del actual → se rechaza, con y sin ajuste (misma regla y mensaje que hoy). El borrador local queda.
- `ajustar = false`: guarda y **no toca el saldo**, haya o no diferencia.
- `ajustar = true`: movimiento `AJUSTE` + conteo enlazado, en la misma transacción. Si no hay diferencia, se rechaza como hoy.
- Idempotencia con `IdempotenciaService`: el mismo pedido reenviado no crea otro registro. Huella: caja, moneda,
  `saldoEsperado`, `ajustar` y billetes ordenados por valor. Si el ajuste original ya se anuló, el reenvío se rechaza
  (como `ajusteYaAplicado`).
- Orden, en un solo `@Transactional`: permiso → idempotencia → saldo con lock y refresh → caja → movimiento → conteo. «Ya
  coincide» se comprueba antes que «cambió», y los dos textos no cambian ni se usan en otros rechazos: el desktop los
  reconoce por texto (`rechazo-por-saldo.ts`).
- No hay mutation para editar ni borrar conteos. Anular el `AJUSTE` no toca el conteo: el historial lo muestra «ajuste anulado».

Permisos (guardar con GESTIONAR: decisión de Franco, 24/12): guardar = `requireGestionar` + `requireEscrituraCaja`; historial = `requireVer` + `requireLecturaCaja`. El rol
acotado `TESORERIA CAJA` queda afuera de los dos, como hoy (no ve el botón de conteo).

### Desktop

- Diálogo de conteo: botón **«Guardar conteo»**, habilitado también sin diferencia. «Crear ajuste» pasa a la mutation nueva
  con `ajustar: true` y los billetes. Los dos se deshabilitan sin saldo del sistema o con la grilla sin cargar (#390).
- `localStorage` queda como borrador. Se borra al confirmarse el guardado, para que el próximo conteo empiece en cero.
- Los billetes se arman desde las **filas visibles** de la grilla, agrupados por valor, no desde el borrador: ese puede traer
  denominaciones ya desactivadas que no se ven ni suman.
- **Sin respuesta del central** (patrón de `ajustar-saldo-cuenta-dialog`): el diálogo queda abierto con el pedido congelado
  (billetes, saldo, acción y clave) y solo deja reintentar o cerrar. Hoy se cierra, y con eso se perdería la clave.
  Mientras guarda, la grilla y «Limpiar» quedan bloqueadas.
- **Historial**: botón junto al de conteo en la card de cada moneda, visible con `!soloCaja` (un usuario con VER lo ve). Diálogo paginado con fecha, usuario, saldo del sistema,
  contado, diferencia y si se ajustó; al abrir una fila, los billetes.

## Datos nuevos

| Dato | Lo escribe | Lo lee |
|---|---|---|
| `caja_virtual_conteo.*` | `AjusteDeSaldoService` | `conteosCajaVirtual` → diálogo de historial |
| `caja_virtual_conteo.movimiento_id` | el mismo, con `ajustar = true` | historial: «Ajustado» / «Ajuste anulado» |
| `caja_virtual_conteo_detalle.*` | el mismo | historial: detalle de billetes |

## Fases y tests

1. **Central: migración, entidades, servicio y API.** Unitarios en `AjusteDeSaldoServiceTest`: sin diferencia guarda y no
   postea; con diferencia sin ajustar no postea; ajustar enlaza el movimiento; saldo cambiado rechaza; billete ajeno,
   repetido, inactivo o cantidad inválida rechaza; `contado` distinto de la suma rechaza; reenvío de un ajuste anulado rechaza; lista vacía; mutation vieja guarda sin detalle. IT contra la base local (no corre en CI):
   falla al insertar el conteo → sin `AJUSTE` ni cambio de saldo; reenvío y guardados simultáneos con la misma clave → un
   solo registro. Dry-run de la migración. `RolTesoreriaCajaMatrizTest`: los dos resolvers nuevos rechazan al rol acotado.
2. **Desktop: guardar.** Spec del diálogo: habilitación de botones, borrador que se borra solo con éxito, respuesta
   perdida → reenvío idéntico, borrador con billete desactivado → no se envía.
3. **Desktop: historial.** Spec del diálogo: paginado y estado del ajuste.

Por pantalla: los cinco criterios del issue, más rechazo por saldo cambiado, corte de red, y un usuario con solo
`TESORERIA VER`.

## Despliegue y reversa

- **Central primero, por canal**, y no publicar el desktop en un canal hasta ver la mutation en los centrales de ese canal
  (en stable, bodega **y** farmacia). Un desktop nuevo contra un central viejo no puede guardar ni ajustar por conteo; el
  borrador no se pierde. Un desktop viejo contra el central nuevo sigue ajustando igual.
- Volver atrás el central no exige tocar la base: el código viejo ignora las tablas. Los desktop nuevos quedan sin «Crear
  ajuste» por conteo; la salida mientras tanto es el ajuste de saldo manual de la caja.
- PWA, app Android y filial: N/A, no usan estas operaciones.

## Fuera de alcance

Recuperar conteos anteriores (están solo en cada PC), conteo a ciegas, conteos del PDV y el detalle por billete en la
verificación de retiros.

## Riesgo aceptado

Si se cierra el diálogo o la app sin haber recibido la respuesta, el pedido congelado se pierde y volver a guardar puede dejar
dos conteos. No mueve plata dos veces: el ajuste deja el saldo en lo contado y repetido se rechaza por «ya coincide».

## Sin verificar

- Si hay denominaciones activas con el mismo valor en una moneda (la base no lo impide): por eso se agrupan por valor.
- Que ningún central de producción publique todas las tablas del esquema (`FOR ALL TABLES`): mirar `pg_publication`.
