# Plan — filtro «Verificado: No» en la lista de cajas devuelve vacío

Rama: `fix/caja-filtro-verificado-nulo` (central, desde `develop`). Un solo repo, una fase.

## Causa

- El desktop (`list-caja`) manda `verificado: false` cuando el checkbox queda en «No».
- `PdvCajaRepository.findAllWithFilters` compara `c.verificado = :verificado`. En SQL `NULL = false`
  no es verdadero, así que las cajas con `verificado` NULL nunca salen.
- Las cajas nacen en el filial por JPA con el campo nulo: Hibernate inserta NULL explícito y saltea el
  `DEFAULT false` de la columna. La réplica las trae así al central. En la base local (copia de
  bodega) todas las cajas creadas desde 2026-05 tienen `verificado` NULL y ninguna `false`: con el
  rango de fechas por defecto (últimos 5 días) la lista queda vacía.
- «Sí» (`true`) y «Todos» (`null`) no dependen de eso y andan.
- Ya hubo un backfill NULL→false en el filial (`V17`/`V22`) y los NULL volvieron: el desktop arma
  el input de la caja con `verificado` undefined (`caja.model.ts:48`). Corregir ese origen queda
  fuera de este fix (clientes viejos seguirían mandando null); el filtro lo absorbe.

## Cambio (fase 1)

Tratar NULL como «no verificada» en los tres filtros por `verificado` del central:

| Archivo | Lugar | Antes | Después |
|---|---|---|---|
| `repository/financiero/PdvCajaRepository.java` | `findAllWithFilters` (JPQL, lista de cajas) | `c.verificado = :verificado` | `coalesce(c.verificado, false) = :verificado` |
| idem | `findAnalisisDiferencias` (SQL nativo) | `c.verificado = CAST(...)` | `COALESCE(c.verificado, false) = CAST(...)` |
| `service/financiero/PdvCajaService.java` | `findAllForAnalisisDiferencias` (Specification) | `cb.equal(root.get("verificado"), v)` | `cb.equal(cb.coalesce(root.get("verificado"), false), v)` |

Hoy solo la lista de cajas manda `verificado`; el análisis de diferencias, el diálogo de caja y
«Últimas cajas» mandan `null`. Los dos del análisis se corrigen igual para que el mismo filtro no
tenga dos significados.

Sin migración, sin cambio de esquema GraphQL, sin tocar desktop ni filial. No se hace backfill de
`verificado = false`: `pdv_caja` replica entre filial y central y un UPDATE masivo en el central es
más riesgoso que leer el NULL como «no». Además el filial distingue NULL de `false` en
`PdvCajaGraphQL.cambiaLaVerificacion` (`Objects.equals`): con `false` en la base, un guardado que
mande `verificado: null` contaría como cambio de verificación y exigiría ANALISIS_DE_CAJA al cerrar
la caja (auditoría eje B). Tampoco se fija default en la entidad del filial por el mismo motivo.

`false` con `verificadoPor` = «revisada y desmarcada» (`verificarCaja`); NULL = «nunca revisada».
El filtro las junta en «No»; si algún día hace falta separarlas, sale de `verificado_por_id`. No hay
índice sobre `verificado`, así que el coalesce no cambia el plan de ejecución.

**Fuera de alcance** (anterior al fix): con solo `cajaAnteriorId`, `findCajasByAnteriorIdOptimized`
ignora `verificado`.

**Fuera de alcance**: el filial tiene la misma comparación en su `findAllWithFilters`, pero ningún
llamador del desktop le manda `verificado` (solo «Últimas cajas», con `null`). No se toca.

## Datos nuevos

Ninguno.

## Tests

- Unitario: N/A — es una expresión JPQL/SQL; el central no tiene tests con contexto ni base en CI.
  `./mvnw clean verify -B -DskipFlyway=true` como batería.
- Runtime (local, central en 8081 contra bodega@5551):
  1. Lista de cajas, sucursal con cajas recientes, «Verificado: No» → aparecen las cajas con NULL y
     con `false`; ninguna con `true`.
  2. «Sí» → solo `true`. «Todos» → todas. Totales coherentes (No + Sí = Todos).
  3. Análisis de diferencias por API con `verificado:false` → no vacío.

## Rollback

Revertir el commit. Sin estado.

## Sin verificar

- La distribución de NULL en producción (el acceso a la base de prod está bloqueado desde esta
  sesión); se infiere de la copia local y del código del filial.

## Resultado (2026-12-01)

- `./mvnw clean verify -B -DskipFlyway=true`: 4227 tests, 0 fallos, BUILD SUCCESS.
- API (central local 8081, sucursal 24, 01/07–31/12): lista No 14 (12 NULL + 2 false; antes 2),
  Todos 14, Sí 0; con la caja 1185 marcada verificada: No 13, Sí 1, Todos 14. Análisis de
  diferencias, rama Specification: No 14 / Sí 0 / Todos 14; rama nativa (`difEstado`):
  CON_DIFERENCIA 6/1/7, SIN_DIFERENCIA 7/0/7.
- Pantalla (desktop develop `ng serve -c web`, MR): checkbox No 13, Todos 14, Sí 1. Caja 1185
  restaurada a NULL.
