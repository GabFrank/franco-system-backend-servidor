# Plan — #165: `financiero.movimiento_caja` deja de subir de la filial al central

Issue: GabFrank/franco-system-backend-servidor#165. Rama `fix/replicacion-movimiento-caja-no-sube`
en central y filial. Plan vivo: se borra en el PR final.

## Qué cambia

`movimiento_caja` sale de la replicación **filial → central** (`BRANCH_TO_MAIN`). La tabla, la
entidad y las filas que ya tiene el central quedan como están; no se hace DROP de nada.

Por qué hoy es seguro (verificado en `develop` el 2026-12-04):

- **El filial ya casi no la escribe.** Filial #245 (v5.7.0 en `master`, v5.6.0-beta.2 en beta) dejó
  de escribirla en ventas, gastos y retiros. Solo quedan las filas de respaldo `CAJA_INICIAL` /
  `CAJA_FINAL` de un conteo sin billetes (`ConteoGraphQL.crearMovimientosDeConteo`) y su baja al
  editar un conteo o reabrir una caja. Las lee **solo el filial**
  (`PdvCajaService.aplicarTotales*DesdeMovimientos`) en su propia base, que no cambia.
- **El central no la lee para nada vivo.** Ninguno de estos caminos lo alcanza un cliente:
  - `PdvCajaService.generarBalance` usa `conteo_moneda`; los usos de `movimientoCajaService` ahí
    están comentados.
  - `GastoDetalleService.save` (valida `totalEnCaja` y escribe una fila) solo lo alcanza
    `saveGastoDetalle`, que no llaman ni el desktop, ni la PWA, ni la APK.
  - `CobroGraphQL.saveCobro` escribe filas `VENTA`, pero solo desde `VentaGraphQL.saveVenta`, que
    exige superusuario y ningún cliente llama al central (`VentaGraphQL.java:185`).
  - Las queries `movimientoCaja` / `movimientoCajas` no las usa ningún cliente.
  - No hay `.jrxml`, `@Scheduled` ni vistas sobre la tabla.
  - `VentaService.cancelarVenta` cambia `activo` a las filas `VENTA` (ver «Qué no se toca»).
- Lo que escriba el central en esos caminos muertos queda en el central, igual que hoy.

## Cómo se replica hoy, y por qué hacen falta dos repos

- `configuraciones.replication_table` la tiene como `BRANCH_TO_MAIN`, `enabled = true` (V112).
- `LogicalReplicationService.syncPublicationsWithReplicationTable` **solo agrega**: mete en la
  publication de subida de cada filial las `BRANCH_TO_MAIN` habilitadas que falten y nunca saca
  ninguna. Lo disparan tres cosas:
  - el scheduler (`replication.sync.enabled`: prendido en alpha, apagado en farmacia según
    `gotchas.md`; bodega sin verificar);
  - el botón «Sincronizar publicaciones»;
  - el alta de una filial (`setupFullReplication`).
- El sync solo conoce la publication llamada `<base del central>_filial<N>_pub`
  (`generateBranchPublicationName`). Hay filiales con otros nombres (`filial1_pub`,
  `filial_farmacia_5_pub`), y a esas el sync no las toca.
- La publication de subida vive en la **base de cada filial**. Una migración del central no llega
  ahí.

Entonces:

1. **Central:** `enabled = false`. Así el sync no la vuelve a agregar y una filial nueva no la
   publica. Es el patrón de V224.3 y V294.1.
2. **Filial:** sacarla de su propia publication de subida. Se reconoce igual que en V115.3, por lo
   que publica y no por el nombre: es la que publica `operaciones.venta` y no empieza con
   `central_`.

## Fases

| Fase | Repo | Qué | Commit |
|---|---|---|---|
| 0 | central | este plan, al aprobarse | `docs(replicacion): plan de #165` |
| 1 | central | `V296.1__movimiento_caja_deja_de_subir.sql` | `fix(replicacion): movimiento_caja deja de subir de las filiales (#165)` |
| 2 | filial | `V121.1__sacar_movimiento_caja_de_la_publicacion.sql` | `fix(replicacion): sacar movimiento_caja de la publicacion de subida` |

### Fase 1 — central `V296.1`

- `SET LOCAL lock_timeout = '10s'`.
- Un bloque `DO` con este `UPDATE`:

  ```sql
  UPDATE configuraciones.replication_table
     SET enabled = false,
         description = left(concat_ws(' -- ', description, 'no sube: el central no la lee (#165)'), 500)
   WHERE table_name = 'financiero.movimiento_caja'
     AND direction = 'BRANCH_TO_MAIN'
     AND enabled;
  ```

  - `GET DIAGNOSTICS` y `RAISE NOTICE` con las filas tocadas. Con 0, el `NOTICE` dice por qué
    (no existe, otra dirección o ya deshabilitada), para que quede en el log del deploy.
  - `table_name` es `UNIQUE`, así que toca a lo sumo una fila.
- No toca ninguna publication del central: la subida no pasa por ellas.
- Encabezado con el porqué, el orden de despliegue y el rollback.

### Fase 2 — filial `V121.1`

- Un bloque `DO` que recorre cada publication que cumpla todo esto:
  - publica `operaciones.venta` y `financiero.movimiento_caja`;
  - no empieza con `central\_`;
  - no es `FOR ALL TABLES`.

  En cada una corre `ALTER PUBLICATION %I DROP TABLE financiero.movimiento_caja`. Es idempotente.
  Sin publication, un `NOTICE` y nada más.
- `SET LOCAL lock_timeout = '10s'`. El `ALTER PUBLICATION` toma `ShareUpdateExclusiveLock` sobre la
  tabla: no choca con las ventas (INSERT/UPDATE), sí con un VACUUM/ANALYZE manual, el autovacuum
  antiwraparound o un `ALTER TABLE` (el autovacuum común se cancela solo).
- Solo saca la tabla si la publication la nombra (`pg_publication_rel`). Si le llega por `FOR TABLES
  IN SCHEMA`, `DROP TABLE` no aplica (aborta con «no es parte de la publicación», reproducido):
  `WARNING` y sigue.
- **Errores, distinto de V294.1:** cualquier error al sacarla (lock vencido, permiso, otro) →
  `WARNING` y la migración sigue.
  - Por qué: en el filial, un arranque que falla no es un rollback limpio. `check-update.sh` vuelve
    al JAR anterior y reintenta cada 15 min, y la caja queda caída unos 4 min de cada 15 hasta que
    alguien intervenga.
  - Una tabla que quedó publicada no rompe nada: es como hoy. La detecta el chequeo posterior al
    despliegue y se saca a mano (SQL abajo).
- REFRESH de la `filialN_sub` del central: no se puede dentro de la transacción de Flyway. No hace
  falta: el publisher deja de mandar la tabla y la sub no da error. El `rel` que queda en el central
  lo limpia un REFRESH futuro (`ReplicationRefreshScheduler` donde esté prendido), o queda ahí,
  inocuo.

## Tabla de datos nuevos

No nace ningún campo, columna ni clave. Cambian dos datos que ya existían:

| Dato | Lo escribe | Lo lee |
|---|---|---|
| `replication_table.enabled` de `financiero.movimiento_caja` = false | V296.1 | `ReplicationTableService.getBranchToMainTableNames` / `updateReplicationServiceTables` (sync, botón y alta de filial) y la pantalla «Tablas de replicación» |
| `movimiento_caja` fuera de la publication de subida | V121.1 | el walsender de la filial; la `filialN_sub` del central al refrescar |

## Orden de despliegue (§3) — bloqueante

**Por canal: el central con V296.1 antes de que cualquier filial de ese canal reciba V121.1.**

Si no se respeta, cualquiera de las tres cosas que disparan el sync vuelve a publicar la tabla en
cuanto encuentra `enabled = true`. V121.1 no se vuelve a correr, y la tabla queda publicada **sin
ningún aviso**. Que el scheduler esté apagado no protege: el botón y el alta la agregan igual.

1. **Precondición, antes de mergear el filial:** Franco mira el estado real en una filial por canal
   y confirma qué publication tiene la tabla y con qué dueño:

   ```sql
   SELECT p.pubname, pg_get_userbyid(p.pubowner), p.puballtables
     FROM pg_publication p
     JOIN pg_publication_tables t ON t.pubname = p.pubname
    WHERE t.schemaname = 'financiero' AND t.tablename = 'movimiento_caja';
   ```

2. Mergear el central → deploy manual del central alpha (`gh workflow run Deploy`) → confirmar
   V296.1 en su `flyway_schema_history` y la fila en `false`.
3. Recién ahí mergear el filial a `develop`. Llega solo, en ≤15 min, a las filiales alpha.
4. Farmacia y bodega, lo mismo: el central de ese canal con V296.1 **antes** de promover el filial a
   `release/beta` / `master`.
5. Mientras un central no tenga V296.1: no tocar «Sincronizar publicaciones» ni dar de alta una
   filial en ese canal. Tampoco levantar un central local de otra rama contra la `bodega` local
   (tiene las IP reales).

**Chequeo después de cada despliegue del filial**, en una filial del canal, al rato y al día
siguiente:

```sql
SELECT pubname FROM pg_publication_tables
 WHERE schemaname = 'financiero' AND tablename = 'movimiento_caja' AND pubname NOT LIKE 'central\_%';
```

Tiene que volver vacío. Si no, se saca a mano:

```sql
ALTER PUBLICATION <pubname> DROP TABLE financiero.movimiento_caja;
```

Y se mira en `/opt/frc-filial/logs/` el `WARNING` de V121.1 que explica por qué no se sacó.

Sobre las versiones de las filiales: no hace falta controlarlas aparte. V121.1 solo corre en una
filial que ya tiene un JAR posterior a #245. Una filial con JAR viejo sigue subiendo la tabla, y
eso es inocuo.

## Qué no se toca, y por qué

- **La bajada central → filial:**
  - Solo existe en las publications viejas `central_filial1_pub` … `central_filial4_pub` de V0
    (`WHERE sucursal_id = N`).
  - El sync no la arma, porque `replicate_central_to_branch_with_filter = false` para esta tabla, así
    que una filial nueva no la recibe.
  - No se verificó si esas cuatro siguen vivas en producción. La issue no la pide y queda como está.
- **`VentaService.cancelarVenta`:**
  - Sigue cambiando `activo` a las filas `VENTA` en el central, y solo llegaría a una filial por esas
    cuatro publications viejas.
  - Sin subida, las filas nuevas no llegan al central y el bloque no encuentra nada.
  - Sacarlo es otra limpieza, y la decide el usuario.
- **Las ~2,6M filas del central:**
  - Quedan, igual que su divergencia con las filiales, que desde acá crece: filas nuevas que no
    llegan y bajas de conteo que no llegan.
  - No hay backfill del hueco.
  - **Ningún reporte ni lector nuevo del central debe usar esta tabla**: esa es la regla que deja
    esta issue. Va en el comentario de la tabla (`COMMENT ON TABLE` en V296.1).

## Rollback

- **Central:** `UPDATE configuraciones.replication_table SET enabled = true WHERE table_name =
  'financiero.movimiento_caja'`. Revertir el JAR no lo revierte: es dato.
- **Filial:**
  - El sync la vuelve a agregar solo donde la publication se llama `<base del central>_filial<N>_pub`
    y solo cuando corre (scheduler prendido o botón). Pone el filtro `WHERE (sucursal_id = N)` si la
    tabla no tiene filas de otra sucursal, y refresca.
  - En el resto, a mano en cada filial:

    ```sql
    ALTER PUBLICATION <pub> ADD TABLE financiero.movimiento_caja WHERE (sucursal_id = N);
    ```

    Y en el central:

    ```sql
    ALTER SUBSCRIPTION <filialN_sub> REFRESH PUBLICATION WITH (copy_data = false);
    ```

- Las filas escritas entre la baja y el rollback no suben nunca: el hueco es permanente. Si
  hicieran falta, `runbook-backfill-replica-bidireccional.md`.

## Tests y verificación

No hay código Java. La batería corre igual: central `./mvnw clean verify -B -DskipFlyway=true`,
filial `./mvnw clean verify -B`. Ningún test corre Flyway, así que lo que prueba las migraciones es
el dry-run (paso 10).

- **Central V296.1:** en una copia `zz` de la `bodega` local:
  - la fila queda en `false`, con la descripción y el `NOTICE`;
  - una segunda corrida no hace nada y el `NOTICE` dice por qué;
  - una base sin la fila, también.
- **Filial V121.1:** en una base `zz` con el esquema de `general` (`pg_dump -s --no-subscriptions`),
  con estas publications:
  - (a) de subida con nombre estándar y de nombre raro (`filial1_pub`), con `venta` +
    `movimiento_caja`: pierden la tabla;
  - (b) `central_…` con `movimiento_caja`: no se toca;
  - (c) una sin `venta`: no se toca;
  - (d) una `FOR ALL TABLES`: no se toca ni falla;
  - (e) una de otro dueño: `WARNING` y las demás se procesan;
  - (f) un `ShareUpdateExclusiveLock` tomado en otra sesión sobre la tabla (`BEGIN; ANALYZE
    financiero.movimiento_caja;` sin cerrar): vence el `lock_timeout`, `WARNING`, la migración
    termina y el arranque sigue;
  - (g) una base sin ninguna publication: solo `NOTICE`;
  - (h) segunda corrida: nada que hacer.
- **Arranque real del filial (8082, `dev`, SIFEN apagado):**
  - En una base local con su publication de subida, Flyway aplica V121.1 y el log lo muestra.
  - **Rollback:** sobre la copia `zz`, volver a agregar la tabla con el SQL de rollback y
    confirmar el filtro.
- **Por pantalla:**
  - Central (8081, `dev`, `replication.sync` y `replication.refresh` apagados) y desktop web →
    módulo de replicación → «Tablas de replicación»: `financiero.movimiento_caja` aparece
    deshabilitada.
  - Publications remotas de la sucursal 24 solo si la 24 apunta al filial local. Se verifica antes;
    si apunta a una filial real, no se consulta.

## Qué queda sin verificar

- El estado real de producción (sin acceso a la VM desde esta sesión): es la precondición 1, la
  corre Franco.
- Si `replication.sync.enabled` está prendido en el central de bodega. No cambia el plan: el orden es
  bloqueante igual.
- Si las `central_filial1..4_pub` viejas siguen vivas.
