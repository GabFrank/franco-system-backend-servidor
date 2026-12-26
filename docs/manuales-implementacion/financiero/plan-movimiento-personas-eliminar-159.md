# Plan — eliminar `financiero.movimiento_personas` (#159)

Rama: `fix/financiero-movimiento-personas-159` en **central** y **filial**, las dos desde `develop`
(05/12/2026: central `ef41b978`, filial al día).

## Decisión

Issue central #159. La tabla es *write-only*: desde que RRHH se desvinculó (d3e502cc), la única
escritora es la venta a crédito **del central** (`VentaCreditoGraphQL.java:177-184`,
`movimientoPersonasService.save`). La del filial (`VentaCreditoGraphQL.java:166-173`) arma el
objeto pero **nunca lo guarda**: es código muerto, y lo mismo pasa en `master` y en `release/beta`
(auditoría eje A, verificado). Nadie la lee: el saldo del cliente sale de `venta_credito`
(`ClienteResolver.saldo`), y ni el desktop, ni la PWA, ni el mobile la consultan (`master` y
`develop`, verificado el 05/12).

Franco eligió (05/12): **eliminarla**, y **archivar el historial antes del `DROP`**.

Como `DROP TABLE` está prohibido sin la estrategia de 2 versiones, el trabajo se divide así:

- **Versión N (esta rama):** el central deja de escribirla, se saca la API, la tabla sale de la
  publicación de subida de las filiales (no suben filas, pero el `DROP` de N+1 necesita que no
  esté publicada).
  La tabla y sus filas quedan intactas.
- **Versión N+1 (otra rama, después):** archivo + `DROP`, solo cuando N esté estable en producción.

Mismo patrón que #165 (`movimiento_caja`): central `V296.1` + filial `V121.1`.

## Versión N

### Fase 1 — central

| Qué | Dónde |
|---|---|
| `replication_table.enabled = false` para `financiero.movimiento_personas` (`BRANCH_TO_MAIN`), y `COMMENT ON TABLE` que diga que no se escribe ni sube desde #159. Copia textual del patrón de V296.1: `SET LOCAL lock_timeout`, el UPDATE con `GET DIAGNOSTICS` y NOTICE, y el COMMENT en su propio bloque con `EXCEPTION WHEN lock_not_available` → WARNING. Es idempotente; si falla, Flyway la reintenta en el próximo arranque (una sola transacción) | `V297.1__movimiento_personas_deja_de_subir.sql` |
| La venta a crédito deja de escribir `MovimientoPersonas` (bloque, inyección, imports) | `graphql/financiero/VentaCreditoGraphQL.java` |
| Se saca la inyección que no se usa y la línea comentada | `graphql/personas/resolver/ClienteResolver.java` |
| Se borran la API y la capa Java: `MovimientoPersonasGraphQL`, `MovimientoPersonasInput`, `movimiento-personas.graphqls` (tipo, input, 3 queries, 2 mutations y el enum `TipoMovimientoPersonas`), `MovimientoPersonasService`, `MovimientoPersonasRepository`, la entidad `MovimientoPersonas` y el enum Java | `graphql/`, `service/`, `repository/`, `domain/financiero/` |
| Se sacan las 2 entradas de `MovimientoPersonasGraphQL` | `MediaRestoControlRolMatrizTest.java:54-55` |

**Lo que no se toca en N:** `AlineacionIdsFilialService.TABLAS` sigue incluyendo la tabla. Como
ninguna filial la escribe, la alineación ya no protege nada, pero tampoco hace daño mientras la
tabla exista. Se saca en N+1, **en el mismo release que el `DROP`**: si se sacara después,
`alinear` fallaría por regclass inexistente; si se sacara antes, no cambia nada.

Los comentarios «Hasta 2026-07 aca se escribia un MovimientoPersonas» de RRHH (`ValeService`,
`PrestamoService`, `LiquidacionSueldoService`, `LiquidacionFinalService`) quedan como historia.

`ddl-auto=none`: borrar la entidad no toca la base.

### Fase 2 — filial

| Qué | Dónde |
|---|---|
| Sacar la tabla de la publicación de subida (se reconoce igual que en V121.1: publica `operaciones.venta` y no empieza con `central_`). Ante un error deja un WARNING y sigue, no aborta (check-update reintentaría cada 15 min) | `V122.1__sacar_movimiento_personas_de_la_publicacion.sql` |
| Se borra el bloque muerto que arma `MovimientoPersonas` sin guardarlo, junto con la inyección y los imports | `graphql/financiero/VentaCreditoGraphQL.java` |
| Se borran `MovimientoPersonasService`, `MovimientoPersonasRepository`, la entidad y el enum (el filial no tiene `.graphqls` para la tabla) | `service/`, `repository/`, `domain/financiero/` |

### Orden de despliegue (por dirección de replicación, `BRANCH_TO_MAIN`)

1. **Central N** en cada canal: aplica V297.1 (`enabled = false`). Si la filial sacara la tabla de su
   publicación antes, el sync de publicaciones del central la volvería a agregar sin aviso.
2. **Filial N**: aplica V122.1 y deja de escribir.

Mezclas intermedias (ninguna toca datos):

- **Central N con una filial vieja:** la tabla sigue en la publicación de la filial, que no le
  escribe filas. El sync del central solo agrega tablas y nunca las saca
  (`findByDirectionAndEnabledTrue`), así que no rompe nada.
- **Central viejo con una filial N:** puede pasar. Las filiales se actualizan solas cada 15 minutos
  y el central se despliega a mano, por canal. En ese caso el sync del central vuelve a agregar la
  tabla a la publicación de la filial y la V122.1 no se vuelve a correr. Queda publicada y sin
  filas: no hace daño, pero hay que sacarla a mano antes de N+1.
  - **Cómo se detecta:** con `pg_publication_tables` en cada filial.
  - **Cómo se arregla:** `ALTER PUBLICATION <pub> DROP TABLE financiero.movimiento_personas`.
  - **Para evitarlo:** el PR del filial hacia `release/beta` o `master` no se mergea hasta que el
    central N de ese canal esté desplegado y `SELECT enabled` dé `false` (va en la descripción del
    PR).

Commits `fix(financiero): …` en los dos repos. Sin cambios de API que use algún cliente: no es
breaking.

### Datos nuevos

Ninguno en N: solo se cambia `replication_table.enabled` y se agrega un comentario a la tabla. Cada
uno tiene sus dos puntas:

| Dato | Escribe | Lee |
|---|---|---|
| `replication_table.enabled=false` (fila movimiento_personas) | V297.1 | `getBranchToMainTableNames` (sync de publicaciones: scheduler, botón, alta de filial) |
| `COMMENT ON TABLE` | V297.1 | quien abra la tabla a mano (documentación) |

### Tests (paso 9)

- `./mvnw clean verify -B -DskipFlyway=true` en el central: incluye `SchemaEnumsSincronizadosTest`
  (el enum se borra en Java y en `.graphqls` en el mismo commit) y `MediaRestoControlRolMatrizTest`.
- Filial: `mvn clean verify` con el comando del CI del filial.
- **No se agrega un test que falle con el código viejo:** la clase que escribía se borra, así que
  el compilador es el que garantiza que nada la vuelva a escribir. El único test que podría
  distinguir el código viejo del nuevo es de integración con base, y el CI del central no corre
  esos tests (`@EnabledIfSystemProperty`). Esa diferencia queda cubierta por la prueba de runtime 3,
  **obligatoria y con la salida guardada** (auditoría eje B, hallazgo 5).

### Pruebas de runtime (por la pantalla)

1. **Central local (worktree, 8081, perfil dev, réplica sync/refresh apagada):** en el log se ve que
   aplica V297.1 (avisarle a Franco que su base local cambió). Por SQL: la fila de `replication_table`
   queda con `enabled=false` y la tabla tiene el comentario. Introspección GraphQL: no existe
   `movimientoPersonas`.
2. **Filial local (8082, sucursal 24, `sifen.enabled=false`) + desktop:** se hace una venta a crédito
   desde el PDV, con un cliente que tenga crédito. El objetivo es la regresión: que se sigan creando
   `venta_credito` y sus cuotas después de borrar el bloque. En el log se ve la V122.1; `pg_publication_tables` de la base local ya no lista la tabla en la publicación de
   subida (si la local no tiene publicación, la migración avisa que la omite: se crea una de prueba
   para ejercitar la rama).
3. **Venta a crédito por el central** (`saveVentaCredito`): se llama **por API**, porque ninguna
   pantalla la usa. El desktop dejó de llamarla en `3810e37e` (2022-12), y la PWA y el mobile solo
   tienen la constante, sin ningún uso. Se guardan `count(*)` y `max(id)` de `movimiento_personas`
   antes y después, primero con `develop` y después con la rama.

   **Resultado con develop (05/12):** la mutation **no puede completarse** si lleva cuotas.
   `saveVentaCreditoCuota` busca la venta con `(ventaCreditoId, sucursalId)`, y `sucursalId` no está
   en el `.graphqls` de `VentaCreditoCuotaInput`, así que siempre llega `null`. El resultado es
   `venta_credito_id` nulo, `ConstraintViolation` y rollback de toda la transacción (0
   `venta_credito` nuevas). Sin cuotas, el bucle que escribía la tabla no corre. **Ningún camino
   escribe la tabla hoy**, lo que coincide con la última fila local, del 2024-10-01. Por eso la
   prueba no puede distinguir «suma / no suma». Lo que verifica es que **la rama se comporta igual**:
   el mismo error, sin filas nuevas en ninguna tabla. Arreglar la mutation queda fuera de alcance:
   nadie la llama.

   Salidas guardadas en el scratchpad: `prueba3-develop.txt` y `prueba3-rama.txt`.
4. **Saldo del cliente** (`ClienteResolver.saldo`): en la pantalla de clientes del desktop, el saldo
   da lo mismo antes y después.

## Versión N+1 — otra rama, cuando N esté estable

Condición para arrancarla: **central N en bodega y farmacia, y todas las filiales en N**.

Antes de escribirla, verificar:

- En bodega y farmacia, que `replication_table.enabled` sea `false` para la tabla (cierre de N, por
  canal).

- En cada filial, que la tabla ya no esté en ninguna publicación de subida
  (`pg_publication_tables`), incluidas las publicaciones con nombres no estándar (filial 25).
- En bodega y farmacia, que la tabla no tenga filas nuevas desde el deploy de N
  (`max(creado_en)`).
- En bodega y farmacia, que `pg_stat_user_tables` no muestre lecturas
  (`seq_scan` / `idx_scan`). Comparar dos tomas separadas por una semana: así se descarta un
  consumidor externo, que la issue no podía descartar con análisis estático.

Contenido:

- **Central:** archivo con **columnas explícitas y `tipo::text`**: `CREATE TABLE
  financiero.movimiento_personas_archivo AS SELECT id, observacion, persona_id, tipo::text AS tipo,
  referencia_id, valor_total, activo, vencimiento, usuario_id, creado_en FROM …`. Con `SELECT *`,
  la columna conservaría el enum y el `DROP TYPE` fallaría (auditoría eje B, hallazgo 1). Va sin
  fila en `replication_table` y sin publicar.
  - Guardas: `SET LOCAL lock_timeout`, `IF to_regclass(...) IS NULL THEN RETURN` (idempotente) y
    `RAISE EXCEPTION` si el `count(*)` del archivo difiere del de la tabla original.
  - Después: sacar la tabla de cualquier publicación (patrón V282.3), borrar su fila de
    `replication_table` y hacer `DROP` de la tabla, la secuencia y el tipo
    `tipo_movimiento_personas`.
  - En el código, sacarla de `AlineacionIdsFilialService.TABLAS` y de su test, en el mismo release.
  - Rollback: el `DROP` no se deshace con un JAR viejo, pero el JAR viejo ya no la usa (N). Los
    datos se recuperan del archivo.
- **Filial:** `DROP` de la tabla, la secuencia y el tipo, **después** del central de ese canal. Sin
  archivo propio: la filial no la escribe, así que sus filas (si las hay) son las que bajaron o
  quedaron de versiones viejas.
  - La tabla no tiene `sucursal_id` y su PK es `(id)` simple, así que no se puede comparar por
    filial. Se compara el total y la paridad de ids contra el central, y se espera que haya
    diferencias. El archivo documenta en su `COMMENT` que el historial puede estar incompleto.
- **El archivo tiene escritor y no tiene lector, a propósito:** es un registro contable que se
  consulta a mano si se pide (decisión de Franco del 05/12).

La issue #159 queda abierta hasta que se haga N+1. Al cerrar N se comenta en qué rama y qué PRs quedó
el trabajo.

### Implementación de N+1 (26/12/2026)

Rama `fix/financiero-movimiento-personas-drop-159` en central (`V312.1`) y filial (`V127.1`). Los
PRs van con el central primero en cada canal. La segunda toma de lecturas se descartó: Franco confirmó
el 26/12 que nadie usa la tabla.

**Condiciones verificadas en producción (solo lectura, 26/12):**

| Condición | Resultado |
|---|---|
| `V297.1` y `enabled = false` | Bodega y farmacia, desde el 10/12 |
| Filas nuevas desde N | Ninguna: bodega 30.656 (última 2024-10-01), farmacia 4.079 (última 2024-09-30) |
| Publicaciones y suscripciones del central | La tabla no figura en ninguna, en las dos instancias |
| Filiales con `V122.1` y 0 filas | 22 de 23 (18 de bodega y 4 de farmacia). **Falta la 9 de bodega**, que no respondió |
| Publicaciones de las filiales | Sigue en `filial<N>pub` de 12 filiales de bodega (1, 3, 8, 10, 11, 12, 14, 18, 20, 21, 22 y 23): son `FOR ALL TABLES` viejas, sin slot ni suscriptor. El `DROP` la saca solo |
| Lecturas (`pg_stat_user_tables`), primera toma 14:16 | Bodega seq 45 / idx 40; farmacia seq 11 / idx 2. Incluye las consultas de esta revisión |

**Cambios respecto del diseño de arriba:**

- No se saca la tabla de las publicaciones a mano: `DROP TABLE` ya lo hace, y con las
  `FOR ALL TABLES` un `ALTER PUBLICATION ... DROP TABLE` fallaría.
- Si un lock no llega en 10 s, o hay un deadlock con la réplica, la migración deja un WARNING, deshace todo y el servidor arranca. Las
  FK bloquean también `personas.persona` y `personas.usuario`. Queda como aplicada: se termina a mano
  con el mismo bloque.
- La filial no borra la tabla si tiene filas: WARNING y sigue.
- Las bases locales no tienen las dos FK que sí hay en producción: para probar el lock hay que agregarlas.

**Cierre por canal después del deploy:** `to_regclass('financiero.movimiento_personas')` tiene que dar
NULL en el central y en cada filial, y el archivo del central tiene que tener las filas de la tabla
de arriba. Si no, el lock no llegó o había filas: mirar el WARNING del log.

**Auditoría del diff (paso 8, 26/12):** esquema y réplica, sin nada bloqueante. Se agregó
`deadlock_detected` a las dos migraciones y el cierre por canal. Autorización y contrato con los
clientes: N/A, el diff no toca resolvers ni `.graphqls`, y hay 0 referencias en desktop, PWA y mobile.
Una filial sembrada con datos del central podría tener filas; las 22 revisadas (incluida la 26) no.

## Qué queda sin verificar

- Que no haya un consumidor externo que lea la tabla (scripts, SQL manual). Se verifica en N+1 con
  `pg_stat_user_tables`; en N no hace daño porque la tabla y sus filas quedan.
- Que las publicaciones de subida de producción con nombres no estándar se detecten (la filial 25
  no tiene suscripción y usa otros nombres). La V122.1 usa el mismo criterio que la V121.1, que ya
  corrió en producción. Se revisa en N+1 con `pg_publication_tables` en cada filial.
- De dónde salieron las ~30.600 filas `VENTA_CREDITO`, si el filial nunca las guardó (¿el central,
  o versiones viejas del filial?). No cambia N; se mira en N+1 junto con los conteos.

## Auditoría del plan (paso 5, 05/12)

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| A, alta | El filial no guarda `MovimientoPersonas` (bloque muerto); el plan decía que sí | Verificado en develop, beta y master. Se reescribieron la decisión, la fase 2, las mezclas, la justificación de `TABLAS` y las pruebas 2 y 3 |
| A, media | «Central viejo con filial N no puede pasar» es falso: filiales automáticas, central manual por canal | Se reescribió como mezcla tolerada, con cómo se detecta, cómo se arregla y el gate en el PR del filial |
| A, baja | El sync solo agrega y no saca; los comentarios de RRHH | Anotado; los comentarios quedan como historia |
| A, baja | No hace falta ninguna variable ni carpeta; un desktop viejo no usa la API | Sin cambios |
| B, alta | `SELECT *` en el archivo arrastra el enum y traba el `DROP TYPE` | N+1 con columnas explícitas y `tipo::text` |
| B, media | No se puede comparar por filial (sin `sucursal_id`, PK simple) | N+1 compara total y paridad de ids; el historial se documenta como posiblemente incompleto |
| B, media | CTAS + DROP sin guardas | N+1 con `lock_timeout`, idempotencia y `RAISE` si difieren los conteos |
| B, media | El patrón del COMMENT con `lock_not_available` | Explícito en la fase 1 |
| B, media | No hay un test que falle con el código viejo | Justificado: la clase se borra; la prueba de runtime 3 corre primero con develop y después con la rama, con la salida guardada |
| B, baja | V122.1 no cubre nombres no estándar; la mezcla «no puede pasar» | Chequeo por filial en N+1; mezcla reescrita |
| B, gap | Falta verificar después del deploy de N | Cierre de N por canal: `enabled=false` en el central y `pg_publication_tables` en las filiales |

## Auditoría del diff (paso 8, 05/12)

Cuatro lentes, porque el diff dispara los 3 fijos y el condicional B (las migraciones tocan publicaciones). Ninguno encontró algo bloqueante.

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| Fijo 1 (autorización) | Sin regresión: no se agrega ningún resolver; `saveVentaCredito` conserva `requireSuperusuario` (central) y `auditorUsuarioId` (filial); con `MovimientoPersonasGraphQL` desaparecen sus queries, que no tenían control | Sin cambios |
| Fijo 2 (esquema) | Numeración libre y mayor; nada de DROP ni DELETE; la tabla, el tipo y la secuencia quedan huérfanos, pero el `ddl-auto=none` los tolera; `TABLAS` de la alineación se saca con el DROP | Ya estaba en el plan (N+1) |
| Fijo 3 (contrato) | 0 consumidores en desktop, PWA y mobile (master, develop, beta) y ningún commit del desktop usó nunca la API; `fix:` está bien. El auditor marcó un riesgo «medio»: una filial subiría «una tabla que ya no existe» | **Descartado tras verificarlo:** en N no hay DROP (grep del diff de los dos repos), así que la tabla existe en todas las bases |
| Condicional B (réplica) | Si la V122.1 falla, solo deja un WARNING, queda aplicada y no se reintenta; el orden central → filial no está forzado; queda una fila huérfana en `pg_subscription_rel` hasta el próximo REFRESH, sin efecto | La verificación por filial antes de N+1 y el control en el PR del filial ya estaban en el plan |
| Docs | `frc-cicd/.claude/skills/frc-central/replication.md:49` lista la tabla como publicada | No se toca: `frc-cicd` es de solo lectura en esta máquina. Hay que avisarle a quien mantiene la skill |
