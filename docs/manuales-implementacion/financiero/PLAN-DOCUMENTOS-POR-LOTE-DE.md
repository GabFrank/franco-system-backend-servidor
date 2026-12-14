# Plan: documentos de un lote DE

Rama `fix/lote-de-documentos-por-lote` (central, desde `develop` 3523810f9). Va antes que el PR del desktop
`fix/lote-de-lista-legible`, que despliega los documentos de cada lote en la lista de Lotes DE.

## Problema

`documentoElectronicosPorLote(loteId, sucursalId)` falla siempre con «no se pudo determinar el tipo del
parámetro $5» (visto el 13/12 con el central de `develop` contra la `bodega` local). La JPQL de
`DocumentoElectronicoRepository.findByLoteDeIdAndSucursalIdAndEstado` usa `(:estado IS NULL OR …)` sin
`cast`, y los dos llamadores pasan `estado = null`. Ningún cliente la había usado nunca. El mismo método
sostiene:

- `LoteDE.documentosElectronicos` (`LoteDEResolver`, vía `findByLoteDeIdList`), con la misma falla y además
  sin sucursal: arreglado solo el `cast`, devolvería documentos de lotes de otras sucursales con el mismo id
  (la PK de `lote_de` es `(id, sucursal_id)`);
- `SifenIntegrationService.findLoteAbierto`, método privado que nadie llama.

## Cambio

- `DocumentoElectronicoRepository`: reemplazar la `@Query` por el método derivado
  `findByLoteDeIdAndSucursalId(Long loteDeId, Long sucursalId)`, sobre las columnas `lote_de_id` y
  `sucursal_id` (la FK al lote es esa pareja). Sin parámetros opcionales, no queda ningún nulo sin tipo.
- `DocumentoElectronicoService`: `findByLoteDeIdAndSucursalId(loteId, sucursalId)` en lugar de
  `findByLoteDeIdAndSucursalIdAndEstado` y `findByLoteDeIdList`.
- `DocumentoElectronicoGraphQL.documentoElectronicosPorLote` y `LoteDEResolver.documentosElectronicos`
  (con `lote.getSucursalId()`), y `SifenIntegrationService.findLoteAbierto` (para que compile).

Sin cambios en el `.graphqls`: misma firma y mismo tipo de retorno. Sin migración. El filial no expone estas
queries.

## Datos nuevos

Ninguno.

## Fases

- **Fase 1** (un commit): el cambio +
  - `DocumentosPorLoteTest` (Mockito, corre en CI): el resolver GraphQL y `LoteDEResolver` piden por lote
    **y** sucursal;
  - `DocumentosPorLoteQueriesIT` (opt-in `-Dit.loteDe=true`, patrón de `FacturaLegalActivoQueriesIT`):
    contra Postgres real, dos lotes con el mismo id en sucursales distintas; el método devuelve solo los
    de la sucursal pedida. Es el que cubre el SQL (el bug real): se corre a mano contra la `bodega` local.

## Tests y verificación

- `./mvnw clean verify -B -DskipFlyway=true` (lo mismo que el CI), leído del log.
- Por pantalla, con este central en el 8081 contra la `bodega` local y el desktop de
  `fix/lote-de-lista-legible`: desplegar lotes PROCESADO, PROCESADO_CON_ERRORES, RECHAZADO y EN_PROCESO y
  ver sus documentos; dos lotes con el mismo id en sucursales distintas.
- `loteDe { documentosElectronicos { id sucursalId } }` a mano por GraphQL: solo los de esa sucursal.

## Orden de despliegue

Este PR primero en cada canal (develop → alpha, release/beta, master); el desktop
`fix/lote-de-lista-legible` no sube a un canal antes. El cambio no tiene migración y el contrato GraphQL
no cambia: un desktop viejo no lo nota.

## Sin verificar

- La FK compuesta `documento_electronico_lote_de_fk` de `V0` **no existe** en la `bodega` local, y hay 2
  documentos (de 534.769 con lote) cuyo par `(lote_de_id, sucursal_id)` no está en `lote_de` (el scheduler
  arma lotes con la sucursal del primer documento). Esos 2 tampoco los ve `findByLoteDe`, que es el que usa
  SIFEN: el cambio muestra lo mismo que SIFEN ve. No se revisó si la FK existe en producción.
- Rendimiento en producción: el índice `idx_documento_electronico_lote_de_id` cubre `lote_de_id`; un lote
  tiene a lo sumo 50 documentos.

## Auditoría del plan (paso 5)

- **Eje A:** el método derivado resuelve sobre `loteDeId` sin chocar con nada; nadie fuera del central usa
  lo que se quita y el `.graphqls` no cambia. Hallazgo: faltaba el orden de despliegue por canal (y el plan
  del desktop decía «sin cambios en el central») → sección «Orden de despliegue» en los dos planes.
- **Eje B:** no toca escritura ni el flujo de SIFEN (`findByLoteDe` sigue igual); revertir es un `git
  revert`. Hallazgos: el test con Mockito no prueba el SQL → `DocumentosPorLoteQueriesIT`; la FK compuesta
  falta en la base local → «Sin verificar».
