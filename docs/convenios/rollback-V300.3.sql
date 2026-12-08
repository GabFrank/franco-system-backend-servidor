-- Vuelta atrás de V300.3 (red de convenios #746, F1). Antes: pg_dump -Fc de la base.
-- Borra el esquema convenio entero (empresas par, claves, bandeja, auditoría) y la fila de Flyway.
-- Revocar primero las claves en las empresas par que nos llaman (o apagar convenio.red.enabled).
BEGIN;
DROP SCHEMA IF EXISTS convenio CASCADE;
DELETE FROM public.flyway_schema_history WHERE version = '300.3';
COMMIT;
