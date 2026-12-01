# Plan: ingresar a caja mayor una caja del PDV que cerró sin retiros

Pedido de Franco (2026-12-01). Caso: la sucursal se queda sin energía, el cajero no puede hacer el
retiro y guarda el efectivo. La caja se cierra después y queda **sin ningún retiro**. La plata llega a
tesorería, pero en «Ingresar retiro de PDV» la caja no aparece porque la tabla lista solo retiros
flotantes: no hay nada que procesar.

Lo que se quiere: al buscar por **N° Caja** una caja **cerrada y sin retiros**, que aparezca igual, con un
botón para cargar los montos que llegaron.

Decisiones de Franco (2026-12-01):

- Aparece la caja **cerrada** (`fecha_cierre` no nula) **sin retiros**. Los retiros cancelados no
  cuentan. Con o sin conteo de cierre. Una caja abierta no aparece: el cajero todavía puede hacer el retiro.
- Un error de carga se corrige **anulando desde la caja mayor**, como un ingreso de maletín. La caja del
  PDV vuelve a quedar disponible para cargarla de nuevo.
- La **observación es opcional**.

Ramas `feature/financiero-caja-sin-retiro` en central y desktop, desde `origin/develop`.

## Por qué no se crea un `Retiro`

Crear un retiro desde el central reusaría todo el circuito (verificación, aviso, casos), pero:

- `financiero.retiro` tiene PK `(id, sucursal_id)` y la numera la filial. Además se publica
  central → filial (`central_bodega_filialN_pub`, filtro `sucursal_id = N`) y **no** está en la
  partición de ids pares/impares de V94.1. Un retiro insertado en el central llega a la filial con un id
  que la secuencia de la filial va a volver a dar: `duplicate key` y suscripción caída.
- Va a contramano de la regla del módulo: el retiro es la declaración del PDV, inmutable. Acá no hubo
  declaración.

Va un **ingreso propio del central**: movimientos de caja mayor con origen nuevo `CAJA_SIN_RETIRO`. No lleva
tabla nueva ni migración.

## Modelo

- Cada moneda cargada es un `MovimientoCajaVirtual` INGRESO, posteado por `TesoreriaService.registrar`
  (lock de saldo, ACL de escritura y CN4 incluidos). Campos: `origenTipo = CAJA_SIN_RETIRO`,
  `origenId = referenciaId = id de la caja del PDV`, `origenSucursalId = sucursal`.
  Descripción: `Caja #N de <sucursal> sin retiro` y, si hay observación, ` — <observación>`.
- **La marca de «ya ingresada» son los movimientos activos** con ese origen
  (`findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue`, que ya existe). Al anularlos, la caja
  vuelve a quedar libre sin tocar nada más.
- **Serialización.** `BloqueoTransaccionalService.tomar("caja-sin-retiro:<suc>:<id>", "15s")`, un advisory
  lock con espera máxima. No se toma `FOR UPDATE` sobre `pdv_caja`: la fila llega por replicación y
  frenaría al apply worker, el mismo motivo que en el maletín. Toman el mismo lock el ingreso sin retiro y
  los tres caminos que ingresan un retiro de esa caja, así que nunca entran los dos.
  - Orden en los caminos del retiro: lock de la fila del retiro (ya existe), después el advisory de su caja
    de salida, y recién entonces se mira el ingreso.
  - El ingreso sin retiro toma solo el advisory: no hay ciclo.
  - Orden de saldos: tanto `ingresar` como `anular` recorren las monedas por `moneda_id` ascendente.

## Datos nuevos

| Dato | Lo escribe | Lo lee |
|---|---|---|
| `OrigenMovimientoTipo.CAJA_SIN_RETIRO` (Java + `.graphqls`, columna varchar: sin migración) | `CajaSinRetiroService.ingresar` | `CajaSinRetiroService` (marca y aviso), `TesoreriaService.anular` (anulable), guardas de retiro, desktop `caja-virtual-dashboard` (Anular) y la etiqueta de origen (`caja-virtual.model.ts`, `ReporteMovimientosCajaService`) |
| Query `cajasSinRetiro` → `CajaSinRetiro` | `CajaSinRetiroService.buscar` | desktop `IngresarRetiroCajaMayorDialogComponent` (bloque nuevo sobre la tabla) |
| Mutation `ingresarCajaSinRetiro` | desktop `IngresarCajaSinRetiroDialogComponent` | `CajaSinRetiroService.ingresar` |

Grep de `OrigenMovimientoTipo` y `origenTipo` en mobile-pwa y frc-mobile: no leen movimientos de caja mayor.
El filial no tiene caja mayor.

## Fase 1: central — `feat(financiero): ingresar a caja mayor una caja del pdv sin retiros`

1. `OrigenMovimientoTipo.CAJA_SIN_RETIRO` en Java y en `movimiento-caja-virtual.graphqls`, en el mismo
   commit. `SchemaEnumsSincronizadosTest` lo controla.
2. `RetiroRepository`: `existsNoCanceladoDeCaja(cajaId, sucId)`, que dice si la caja tiene algún retiro con
   `estado` distinto de `CANCELADO` (null cuenta como vigente). `PdvCajaRepository`: buscar las cajas cerradas
   por `id` en una sucursal o en una lista de sucursales.
3. `CajaSinRetiroService` (nuevo, `service/financiero`):
   - `buscar(cajaId, sucId, destinoId)`: con rol acotado, solo en las sucursales que cubre la caja destino.
     Usa el mismo `sucursalesDelAcotado` de `RetiroService`, que se extrae a un helper compartido o se reusa
     el de `TesoreriaSecurityService.sucursalesDeCajaIds`. Devuelve dos tipos de caja con ese id:
     - las **cerradas sin retiros vigentes**;
     - **cualquier caja con un ingreso sin retiro activo**, aunque esté abierta, marcada como `reabierta`.
       El filial deja reabrir el mismo día una caja cerrada con conteo (`PdvCajaService.motivoNoSePuedeReabrir`).
       Sin esto, el ingreso queda invisible y el retiro que haga el cajero queda trabado sin explicación. Cada una lleva `id`, `sucursalId`, `sucursalNombre`, `fechaCierre`, cajero
     (`usuario` de la caja) y, si ya se ingresó, `ingresoCajaMayor`, `ingresoUsuario`, `ingresoFecha` y
     `montoGs/Rs/Ds` de los movimientos activos. Mismo recorte de nombres de caja mayor que el aviso de
     #650, aceptado en `notas-seguridad/2026-11-15-…`. Tope: 50.
   - `ingresar(cajaId, sucId, cajaVirtualId, montos, observacion, usuario)`, `@Transactional`, en este
     orden:
     1. `requireEscrituraCaja(cajaVirtualId)`. Va antes de leer nada. El rol acotado no llega: lo frena
        `requireGestionar` en el resolver (decisión de Franco, ver abajo).
     2. Toma el advisory lock.
     3. Rechaza: caja inexistente; caja abierta (`fechaCierre == null`); caja con un retiro vigente
        («tiene el retiro #…: procesalo desde la lista»); ingreso activo previo («ya se ingresó en X por Y»).
        También rechaza: sin montos, todos en cero, moneda repetida, negativos y decimales de más
        (`RetiroVerificacionService.decimalesDe`, mismo criterio que `contadoValido`). Una moneda en 0 se
        saltea.
     4. Un `registrar` por moneda con monto > 0, en orden de `moneda_id` ascendente.
   - Observación: `trim` y vacía = null. Tope de 200 caracteres: la columna `descripcion` es `TEXT`
     (V112.1), así que el tope es solo para que la línea se lea en la tabla.
4. Guardas en los caminos del retiro. Si la caja de salida del retiro tiene un ingreso sin retiro activo:
   - `RetiroVerificacionService.verificar` y `RetiroIngresoService.ingresarACajaMayor` rechazan con «La caja
     #N ya se ingresó sin retiro (X, por Y): anulá ese ingreso antes de procesar este retiro».
   - `RetiroTesoreriaProcesador.procesar` devuelve `false` (lo saltea, no corta el lote).

   Los tres toman el advisory lock de la caja después del lock del retiro (ver Modelo). Cubre tres casos: un
   retiro que llega tarde por replicación, un retiro cancelado que se vuelve a habilitar y una caja
   reabierta.

   Límite aceptado: `findPendientesIngresoCajaMayor` no excluye los retiros salteados. Con 50 o más trabados,
   el poller deja de ver a los demás. El poller está apagado por defecto en todas las instancias y la
   situación requiere 50 cajas con ingreso sin retiro y retiro asignado a la vez.
5. `TesoreriaService.anular`: `CAJA_SIN_RETIRO` pasa a ser anulable desde la caja mayor, igual que
   `MALETIN`. Anula **todos** los movimientos activos del mismo ingreso (`origenTipo`, `origenId`,
   `origenSucursalId`). Anular solo una moneda dejaría la caja marcada y con el ingreso a medias. Pasos:
   1. Los hermanos se buscan **por consulta, antes de tomar locks**, igual que `anularTransferencia`.
   2. Se lockean por id ascendente.
   3. Se revierten por `moneda_id` ascendente.

   Si `revertir` falla por CN4 (antigüedad) o por saldo insuficiente, no se anula ninguno: es todo o nada.
   La caja queda ingresada y se corrige con un ajuste manual.
6. `ReporteMovimientosCajaService`: etiqueta `CAJA_SIN_RETIRO` → «Caja sin retiro».
7. GraphQL (`retiro.graphqls` o archivo nuevo `caja-sin-retiro.graphqls`). El resolver es
   `CajaSinRetiroGraphQL`:
   - `cajasSinRetiro(cajaId: ID!, sucId: ID, cajaVirtualDestinoId: ID): [CajaSinRetiro]!`, con
     `seg.requireVerCaja()`.
   - `ingresarCajaSinRetiro(cajaId: ID!, sucId: ID!, cajaVirtualId: ID!, montos: [MontoMonedaCajaInput!]!,
     observacion: String): Boolean`, con `seg.requireGestionar()`: solo TESORERIA GESTIONAR o ADMIN
     (decisión de Franco, 2026-12-01).
   - `input MontoMonedaCajaInput { monedaId: ID!, monto: Float! }`, nuevo.

**Tests (unitarios, Mockito, estilo `RetiroIngresoServiceTest`/`TesoreriaServiceTest`):**
`CajaSinRetiroServiceTest`:

- postea un movimiento por moneda > 0, con origen, sucursal y descripción;
- rechaza una caja abierta, una caja con retiro vigente y una ya ingresada;
- acepta una caja cuyo único retiro está cancelado;
- rechaza sin montos, con negativos y con decimales de más en Gs;
- el rol acotado no puede cargar otra sucursal;
- toma el lock antes de leer.

Además:

- `TesoreriaServiceTest`: anular un movimiento `CAJA_SIN_RETIRO` revierte también los demás del mismo
  ingreso.
- `RetiroVerificacionService`, `RetiroIngresoService` y el procesador rechazan o saltean con un ingreso
  activo: un test por camino, en sus tests existentes.

Batería: `./mvnw clean verify -B -DskipFlyway=true`, en una copia fuera de `dev-frc` (jdtls).

## Fase 2: desktop — `feat(financiero): ingresar una caja del pdv sin retiros desde caja mayor`

1. `retiro.service.ts` y `graphql/`: `onGetCajasSinRetiro(cajaId, sucId, destinoId)` y
   `onIngresarCajaSinRetiro(...)`. Los errores de negocio van al snackbar con el texto del central (patrón
   de `onSaveCustom`).
2. `IngresarRetiroCajaMayorDialogComponent`, con el mismo patrón que `cargarProcesados`:
   - misma clave, contador anti respuesta vieja y vaciado antes de pedir;
   - si la consulta falla, no aparece el bloque. Es lo que pasa con un central viejo y se acepta.

   Bloque nuevo arriba de la tabla, por caja:
   - **Sin ingresar:** «Caja #N (Sucursal) cerró el dd/MM/yy HH:mm sin retiros», con el botón **Ingresar
     montos**. No aparece para quien no puede gestionar: lo decide el mismo criterio que hoy muestra
     «Procesar».
   - **Ya ingresada:** una línea más en el aviso de procesados: «Caja #N (Sucursal): ingresada sin retiro
     (montos) en X por Y el …».
   - **Si además fue reabierta**, se agrega: «la caja se reabrió: si el cajero hizo el retiro, anulá este
     ingreso desde la caja mayor antes de procesarlo».

   El texto «No hay retiros flotantes para ingresar» se queda como está.
3. `IngresarCajaSinRetiroDialogComponent` (nuevo, `caja-virtual/`):
   - encabezado con la caja, la sucursal y el cierre;
   - un monto por moneda: Gs, R$ y US$, las mismas tres monedas fijas que el retiro. Usa `currencyMask` con
     los decimales de la moneda, como el de maletín;
   - observación opcional;
   - **Ingresar**, que se desactiva mientras guarda y con todo en cero;
   - antes de confirmar, la pregunta «Se ingresan X a <caja mayor>». Recuerda además que, si la sucursal
     estuvo sin luz o sin red, el retiro puede no haber llegado todavía, y que eso se confirma con la
     sucursal.

   Al volver, el diálogo de retiros recarga el bloque, `huboIngresos = true`.
4. `caja-virtual-dashboard`:
   - `CAJA_SIN_RETIRO` entra en `ORIGENES_ANULABLES_EN_CAJA`;
   - `claveAnulacion` agrupa por `CAJA_SIN_RETIRO:<origenId>:<origenSucursalId>`, así las filas de las
     otras monedas quedan bloqueadas juntas, como en `RETIRO:`;
   - rama en `onAnular`: llama a `anularMovimientoCajaVirtual` con el id de la fila, y la confirmación dice
     que se anulan todas las monedas de ese ingreso;
   - etiqueta en `caja-virtual.model.ts`: «Caja sin retiro».
5. Rol acotado (`TESORERIA CAJA`): **no carga** (decisión de Franco, 2026-12-01). Es plata que entra sin
   declaración del PDV. Ve la caja en el bloque, pero sin el botón (`operaAcotado`). Tampoco la anula: en
   `esAnulable`, `CAJA_SIN_RETIRO` se bloquea para el acotado, igual que `RETIRO_CAJA`. Además, en el
   central, `TesoreriaService.anular` exige `requireGestionar` cuando el origen es `CAJA_SIN_RETIRO`.

**Tests (Karma):**

- `ingresar-caja-sin-retiro-dialog.component.spec.ts`:
  - sin montos no envía;
  - manda solo las monedas > 0, con su `monedaId`;
  - un error del central deja el diálogo abierto.
- `ingresar-retiro-caja-mayor-dialog`: la respuesta de una caja anterior no pisa el bloque de la caja
  nueva.

Batería: `verificar:arranque` y Karma con tsconfig acotado (`DISPLAY=:0`). Build de producción.

## Orden de despliegue y rollback

Central primero. No hay replicación ni filial involucradas: `movimiento_caja_virtual` no se publica.

- **Desktop nuevo contra central viejo:** el bloque no aparece. La consulta falla y el error se calla.
- **Desktop viejo contra central nuevo:** un usuario con desktop viejo ve los movimientos `CAJA_SIN_RETIRO`
  como «Ingreso» y sin «Anular» (`motivoNoAnulable` cae al texto genérico). No se rompe.

**Rollback del JAR del central.** `origen_tipo` se mapea `@Enumerated(EnumType.STRING)`. Un JAR anterior que
no conoce `CAJA_SIN_RETIRO` revienta al cargar cualquier movimiento con ese valor: la lista de la caja mayor y
los locks de saldo de esa caja. Es el mismo riesgo que ya se aceptó con `MALETIN` y `VUELTO`. Antes de bajar
el JAR, si ya hay movimientos con ese origen:

```sql
-- guardar la marca y pasarla a MANUAL (el JAR viejo la carga y deja anular)
CREATE TABLE financiero.zz_rollback_caja_sin_retiro AS
  SELECT id FROM financiero.movimiento_caja_virtual WHERE origen_tipo = 'CAJA_SIN_RETIRO';
UPDATE financiero.movimiento_caja_virtual SET origen_tipo = 'MANUAL' WHERE origen_tipo = 'CAJA_SIN_RETIRO';
```

Al volver a subir el JAR nuevo, se hace el `UPDATE` inverso con esos ids.

## Auditoría del plan (paso 5, 2026-12-01)

Dos auditores, cada uno sin ver al otro. Hallazgos y qué se hizo con cada uno:

| # | Eje | Hallazgo | Qué se hizo |
|---|---|---|---|
| A1 | A | `claveAnulacion` del desktop no agrupa las monedas: tras anular, las otras filas siguen con «Anular» | Clave `CAJA_SIN_RETIRO:` + confirmación «se anulan todas las monedas» (fase 2, punto 4) |
| A2 | A | Rezago de replicación: el central ve la caja sin retiros mientras el retiro no llegó | Aviso en la confirmación. La guarda frena el doble ingreso |
| A3 | A | El poller con 50 o más salteados deja de ver a los demás | Aceptado y documentado: el poller está apagado por defecto |
| A4 | A | El desktop viejo no anula ni etiqueta | Corregido el texto de despliegue |
| A5 | A | Hay dos mapas de etiquetas a mano | Se tocan los dos. El test de paridad queda fuera de alcance |
| A7 / B4 | A / B | Orden de locks | Queda fijado: fila del retiro → advisory → saldo por `moneda_id` ascendente; anular busca los hermanos antes de lockear |
| B1 | B | El filial reabre la caja el mismo día y el ingreso queda invisible | `buscar` también devuelve las cajas con ingreso activo, marcadas como «reabierta» |
| B2 | B | El rollback del JAR rompe la carga por `EnumType.STRING` | Runbook de rollback arriba |
| B3 / A6 | B / A | El plan se contradice: `requireGestionar` rechaza al acotado | Franco: solo GESTIONAR. El acotado no carga ni anula |
| B5 | B | Si anular falla (CN4 o saldo), no hay salida desde la UI | Documentado: se corrige con un ajuste manual |
| B-idx | B | `retiro` no tiene índice por `caja_salida_id` | Aceptado, igual que en el aviso de #650: es una consulta por búsqueda. Se mira con EXPLAIN en la prueba |
| B-tope | B | `descripcion` es TEXT y el tope de 200 es arbitrario | Queda como tope de UI, aclarado |

## Pruebas por pantalla (paso 9)

Base local, sucursal 24, usuario MR, caja mayor 20:

1. Elegir o crear por SQL una caja cerrada sin retiros, con otra que tenga solo un retiro cancelado. Buscarla
   por N° Caja → aparece el bloque. Ingresar Gs + R$ → dos movimientos en la caja mayor y el saldo sube.
   Volver a buscar → aparece como ingresada.
2. Doble clic e «Ingresar» dos veces seguidas → entra una sola vez.
3. Una caja abierta y otra con un retiro vigente → no aparecen en el bloque.
4. Anular desde el dashboard una de las dos líneas → se anulan las dos y la caja vuelve a ofrecer
   «Ingresar montos».
5. Con el ingreso activo, habilitar o crear por SQL un retiro de esa caja → «Procesar» lo rechaza con el
   texto nuevo.
6. Rol acotado: usuario con TESORERIA CAJA sobre una caja que no cubre la sucursal → no aparece, y la
   mutation por API rechaza.
7. Central viejo (develop) con desktop nuevo → no aparece el bloque, sin errores en pantalla.

Los datos de prueba se restauran al final: anular los movimientos y borrar las filas creadas por SQL.

## Qué queda sin verificar

- El reporte de cierre y el balance de la caja del PDV **no cambian**: la caja sigue figurando sin
  retiros. El ingreso vive solo en la caja mayor. Si se quiere que el balance del PDV lo refleje, es otro
  pedido.
- El poller `RetiroTesoreriaScheduler` está apagado por defecto. La guarda se prueba con su test unitario,
  no por pantalla.

## Auditoría del diff (paso 8, 2026-12-01)

Tres ejes fijos de §2.2; los condicionales no aplican (el diff no toca release ni escribe tablas replicadas). Sin
hallazgos bloqueantes.

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| Fijo 1 | Ninguna vía para que TESORERIA CAJA cargue o anule: `ingresarCajaSinRetiro` y `anularCajaSinRetiro` exigen GESTIONAR; ningún input acepta `origenTipo` del cliente | — |
| Fijo 1 | El texto de la guarda le muestra al acotado la caja mayor y el usuario del ingreso | Aceptado: es lo mismo que ya ve en `cajasSinRetiro` y en el aviso de `retirosIngresadosDeCaja` |
| Fijo 2 | `montosValidos` aceptaba cualquier moneda y el aviso solo suma 1/2/3 | Solo Gs, R$ y US$ (test) |
| Fijo 2 | Un monto no numérico daba `NumberFormatException` | `GraphQLException` con texto claro |
| Fijo 2 | El poller logueaba un `warn` cada minuto por un retiro salteado | Baja a `debug` |
| Fijo 3 | Contrato desktop/central coincide; central viejo sin aviso; desktop viejo sin roturas | — |
| Fijo 3 | Un error de `cajasSinRetiro` soltaba la clave del aviso y repetía consultas al paginar | El error no toca la clave |
| Fijo 3 | Doble clic en «Ingresar» abría dos confirmaciones; monedas que no cargan dejaban el diálogo vacío y mudo | Guarda `confirmando` (spec) y aviso |
| CLAUDE.md desktop | El template llamaba una función y un getter | Campos precalculados (`_nombre`, `hayMontos`) |

## Pruebas por pantalla (paso 9, 2026-12-01)

Central de la rama en `:8081` (base local, réplica apagada) y desktop `ng serve -c web` en `127.0.0.1:4200`, usuario MR,
caja mayor 20.

1. Caja 1184 → aparecen tres cajas #1184 (sucursales distintas) sin retiros; se ingresó la de KM2 con 500.000 Gs +
   150,50 R$ y observación: dos INGRESO `CAJA_SIN_RETIRO` (1129, 1130), saldo correcto, aviso verde con montos.
2. Dos `ingresarCajaSinRetiro` simultáneos de la 1183 → entra uno, el otro se rechaza con el motivo; repetir la 1184
   se rechaza. Doble clic en «Ingresar» abre una sola confirmación.
3. Caja abierta (1187) y caja con retiro vigente (1166) → no aparecen y la mutation las rechaza. Caja con un único
   retiro cancelado (1167, retiro 1006 pasado a CANCELADO por SQL) → aparece.
4. Anular desde el dashboard solo la línea en R$ → se revierten las dos monedas; la caja vuelve a ofrecer «Ingresar
   montos». Anular la 1183 (una moneda) también.
5. Retiro 1006 rehabilitado con la 1167 ingresada → «Confirmar e ingresar» de la verificación y
   `ingresarRetiroACajaMayor` lo rechazan con «…anulá ese ingreso desde la caja mayor antes de procesar este retiro»;
   el retiro queda intacto.
6. Rol acotado (GERENTE12, caja 19 de la suc 12): ve la caja 4400/12, no ve la 24; `ingresarCajaSinRetiro` y anular
   rechazan por rol. En pantalla (rol simulado) el bloque se ve sin el botón, con «La carga tesorería».
7. Caja reabierta (fecha de cierre a null por SQL con ingreso activo) → el aviso agrega «La caja se reabrió…».
8. Central viejo (`cajasSinRetiro` redirigida al alpha, que responde `FieldUndefined`) → sin bloque ni avisos de error;
   la lista de retiros sigue igual.

Restaurado al terminar: retiro 1006 en CONCLUIDO, fecha de cierre de la 1167, `localStorage` del navegador. Los saldos de
la caja 20 volvieron a los originales; quedan como historial los cuatro movimientos anulados y sus contra-movimientos.
