# Plan #155 — sacar `evento_inutilizacion_de*` de todas las publications

Issue central #155. Rama `fix/replicacion-sacar-inutilizacion-de-pubs` desde `develop`.

## Problema (verificado en producción el 2026-12-04)

`financiero.evento_inutilizacion_de` y `financiero.evento_inutilizacion_de_documento_electronico` son
tablas solo del central: el filial no las tiene. `V118` las sacó de `central_pub`, pero:

- en **farmacia** siguen en `central_filial1_pub` y `central_filial3_pub`, y **volvieron a `central_pub`**;
- en `configuraciones.replication_table` siguen como `MAIN_TO_ALL`, `enabled = true` (desde `V112`). La
  sincronización de publications (`syncPublicationsWithReplicationTable`, paso 1) agrega a `central_pub`
  toda `MAIN_TO_ALL` habilitada que falte, así que **deshace V118 cada vez que se corre**. `setupFullReplication`
  arma `central_pub` desde la misma lista.
- **bodega**: limpia (no están en ninguna publication ni en `replication_table`).

Farmacia todavía no emite por SIFEN: las tablas no tienen uso ahí, así que sacarlas no pierde datos.

## Fase única — migración `V294.1__sacar_inutilizacion_de_publications.sql`

Sigue los dos antecedentes del repo: `V224.3` (`enabled = false` + DROP de `central_pub`) y `V282.3`
(recorrer `pg_publication_tables` con `NOT puballtables`).

1. `UPDATE configuraciones.replication_table SET enabled = false` para las dos tablas, con la
   descripción explicando por qué (central-only, #155). Sin `DELETE`: la fila queda y la UI la muestra
   deshabilitada. Verificado en el paso 5: las tres lecturas que arman publications filtran
   `enabled = true` (`getMainToAllTableNames`, `updateReplicationServiceTables` → `createCentralPublication`,
   y `findTablesForCentralToBranchPublication`, que además nunca incluyó `MAIN_TO_ALL`). La vía que
   deshizo V118 es el sync (`ReplicationPublicationSyncScheduler` o el botón «Sincronizar publicaciones»).
2. `SET LOCAL lock_timeout = '10s'` al principio, fuera del `DO`.
3. Recorrer `pg_publication_tables` unida a `pg_publication` con `NOT p.puballtables`, donde
   `schemaname = 'financiero'` y la tabla sea una de las dos, y `ALTER PUBLICATION %I DROP TABLE` en
   cada una, sea cual sea el nombre (`central_pub`, `central_filialN_pub` viejo, `central_<db>_filialN_pub`;
   el paso 2 del sync no recorre los nombres viejos).
   - Idempotente: sin filas no hace nada (bodega, local, CI).
   - **Solo se atrapa `insufficient_privilege` (42501)**, con `RAISE WARNING`: una publication de otro
     dueño no traba el arranque. Cualquier otro error (p. ej. `lock_timeout`) **aborta la migración**:
     Flyway la deshace entera, el deploy hace rollback del JAR y se reintenta en el próximo deploy, en
     vez de quedar marcada como aplicada con las tablas todavía publicadas (hallazgo B).

Sin código Java, sin `.graphqls`, sin espejo en el filial (el filial no tiene las tablas).

### Tabla de datos nuevos

N/A: no nace ninguna columna ni clave; solo cambia `enabled` de dos filas existentes, que ya leen
`ReplicationTableService` (escritor: esta migración y la UI de replicación).

## Pruebas (paso 9 / runtime)

- `./mvnw clean verify -B -DskipFlyway=true` (no corre la migración; gate de compilación) y `gh pr checks`.
- Migración contra una base de copia local `zz` (no la bodega local compartida):
  - escenario farmacia: crear `central_pub` + `central_filial1_pub` con las dos tablas (y otra tabla de
    control), `replication_table` con `MAIN_TO_ALL` habilitado → correr la migración → las dos tablas
    fuera de todas las pubs, la de control intacta, `enabled = false`.
  - segunda corrida (idempotencia) sin errores.
  - escenario bodega (sin pubs ni filas) → no hace nada.
  - publication de otro dueño → WARNING y la migración termina.
- Arrancar el central local de la rama contra esa copia y correr «Sincronizar publicaciones»: no las
  vuelve a agregar.

## Despliegue y rollback

- Central solo. Se aplica en el deploy de cada instancia (alpha, beta, farmacia, bodega); cada central
  es una base aparte, el orden no importa.
- **Verificación obligatoria después del deploy en farmacia** (y alpha/beta): tiene que dar 0 filas.
  ```sql
  SELECT pubname, tablename FROM pg_publication_tables WHERE tablename LIKE 'evento_inutilizacion_de%';
  ```
  Si quedó alguna (WARNING de dueño), sacarla a mano con `ALTER PUBLICATION … DROP TABLE` como dueño.
- **Suscripciones de las filiales de farmacia** (hallazgos A1/A2, confianza media, sin verificar):
  - En farmacia los schedulers de sync y refresh están apagados (gotcha «Schedulers de replicación OFF
    en todos los hosts farmacia»): nadie corre un REFRESH solo.
  - **Antes de cualquier REFRESH**, comparar por filial la publication que consume contra su
    `pg_subscription_rel`. Si el REFRESH venía fallando por estas tablas, pueden faltar tablas publicadas
    después (p. ej. V285.3, V292.3); el REFRESH las sumaría con `copy_data = false` y sin sus filas
    previas. Esas se refrescan con `copy_data = true` si el espejo está vacío, o se cargan aparte
    (gotcha de `copy_data = false`).
  - Si una suscripción está trabada por un cambio a estas tablas escrito antes del DROP, el DROP no la
    destraba: `ALTER SUBSCRIPTION … SKIP (lsn = …)` con el LSN del log (gotcha de SKIP). Farmacia no usa
    SIFEN, así que no se espera ninguna.
  - Esto lo corre Franco o se le pasa un script de solo lectura (el clasificador rechaza el psql directo
    a producción).
- Rollback: re-agregar a mano (`ALTER PUBLICATION … ADD TABLE`, `enabled = true`); no hay motivo para
  hacerlo porque el filial no tiene las tablas.

## Qué queda sin verificar

- Si hoy alguna suscripción de farmacia está trabada o con tablas fuera de `pg_subscription_rel`
  (define si A1 es real): se mira con el script de solo lectura antes y después del deploy.
- Quién volvió a meter las tablas en `central_pub` de farmacia con los schedulers apagados: alguien con
  el botón «Sincronizar publicaciones». No cambia el arreglo.
- Alpha y beta no se consultaron; la migración es genérica, así que los cubre igual.

## Auditoría del plan (paso 5, 2026-12-04)

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| B | `EXCEPTION WHEN OTHERS` deja la migración aplicada con las tablas aún publicadas; el sync solo agrega, nunca saca | se atrapa solo 42501; el resto aborta. Verificación post-deploy obligatoria |
| B | `SET LOCAL` dentro de un bloque con EXCEPTION se pierde si el bloque falla | va arriba, fuera del `DO` |
| A | falta `NOT puballtables` (antecedente V282.3) | agregado |
| A | `findTablesForCentralToBranchPublication` «a verificar» | verificado: filtra `enabled` y no incluye `MAIN_TO_ALL` |
| A/B | REFRESH destrabado puede sumar tablas con `copy_data = false`; schedulers apagados en farmacia | paso de despliegue: comparar publication vs `pg_subscription_rel` antes del REFRESH |
| A/B | una sub ya trabada no se destraba con el DROP | remedio `SKIP (lsn)` en el despliegue |
| B (menor) | el CLAUDE.md del central dice Flyway 5.2.3; Boot 2.7.18 trae 8.5.13 | se avisa, no se toca en esta rama |

## Auditoría del diff (paso 8, 2026-12-04)

Fijo 1 y Fijo 3: N/A para central porque el diff es una sola migración SQL (sin resolver, `.graphqls` ni Java).
Fijo 2 + Condicional B: aceptado con reservas.

| Hallazgo | Qué se hizo |
|---|---|
| `description` es `varchar(500)`: una descripción editada a >465 chars abortaría la migración | `left(…, 500)` |
| una sub ya trabada por WAL previo al DROP no se destraba | ya cubierto en «Despliegue»: monitor + `SKIP (lsn)` |
| una pub `FOR TABLES IN SCHEMA financiero` daría `undefined_object` y abortaría | teórico: todas las pubs del repo son `FOR TABLE`; no se cambia |

## Pruebas hechas

- Base descartable (PG16, rol no superusuario, `--single-transaction`): farmacia, idempotencia, otro dueño
  (WARNING), `FOR ALL TABLES` intacta, `lock_timeout` (aborta sin cambios), bodega vacía. OK.
- Copia `zz` de bodega local con el estado de farmacia: el central de la rama (Flyway 8.5.13) aplicó V294.1
  al arrancar y `syncPublicationsWithReplicationTable` no volvió a agregar las tablas. OK.
- `./mvnw clean verify -B -DskipFlyway=true`: 4375 tests, 0 fallas.
