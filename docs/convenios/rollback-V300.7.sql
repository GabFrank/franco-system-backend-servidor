-- Vuelta atrás de V300.7 (convenio F3: alta y baja automática de funcionarios).
-- ANTES: en cada empresa par correr convenioVinculosRestaurarTodos (devuelve los clientes tocados a su estado previo).
-- La guarda aborta si queda algún cliente sin restaurar. Las tablas no se borran: se renombran con sufijo
-- _rb_YYYYMMDDHH24MI (las adhesiones son constancias de consentimiento). Se puede correr dos veces.
DO $$
DECLARE
    sufijo text := to_char(now(), 'YYYYMMDDHH24MI');
BEGIN
    IF to_regclass('convenio.cliente_previo') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.cliente_previo WHERE restaurado_en IS NULL) THEN
            RAISE EXCEPTION 'Hay clientes tocados por la red sin restaurar: correr convenioVinculosRestaurarTodos antes.';
        END IF;
        ALTER TABLE convenio.cliente_previo DROP CONSTRAINT IF EXISTS cliente_previo_cliente_id_fkey;
        EXECUTE format('ALTER TABLE convenio.cliente_previo RENAME TO cliente_previo_rb_%s', sufijo);
        EXECUTE format('ALTER INDEX IF EXISTS convenio.cliente_previo_pkey RENAME TO cliente_previo_pkey_rb_%s', sufijo);
    END IF;
    IF to_regclass('convenio.adhesion') IS NOT NULL THEN
        ALTER TABLE convenio.adhesion DROP CONSTRAINT IF EXISTS adhesion_funcionario_id_fkey;
        ALTER TABLE convenio.adhesion DROP CONSTRAINT IF EXISTS adhesion_empresa_par_id_fkey;
        EXECUTE format('ALTER TABLE convenio.adhesion RENAME CONSTRAINT uq_adhesion TO uq_adhesion_rb_%s', sufijo);
        EXECUTE format('ALTER INDEX IF EXISTS convenio.adhesion_pkey RENAME TO adhesion_pkey_rb_%s', sufijo);
        EXECUTE format('ALTER SEQUENCE IF EXISTS convenio.adhesion_id_seq RENAME TO adhesion_id_seq_rb_%s', sufijo);
        EXECUTE format('ALTER TABLE convenio.adhesion RENAME TO adhesion_rb_%s', sufijo);
    END IF;
    IF to_regclass('convenio.funcionario_version') IS NOT NULL THEN
        EXECUTE format('ALTER INDEX IF EXISTS convenio.funcionario_version_pkey RENAME TO funcionario_version_pkey_rb_%s', sufijo);
        EXECUTE format('ALTER TABLE convenio.funcionario_version RENAME TO funcionario_version_rb_%s', sufijo);
    END IF;
END $$;
-- Vínculos creados por la F3 (los de F1 no tienen estas columnas): se guardan y se sacan de la tabla viva.
DO $$
DECLARE
    sufijo text := to_char(now(), 'YYYYMMDDHH24MI');
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'convenio' AND table_name = 'vinculo'
               AND column_name = 'requiere_revision') THEN
        EXECUTE format('CREATE TABLE convenio.vinculo_rb_%s AS SELECT * FROM convenio.vinculo', sufijo);
    END IF;
END $$;
DROP INDEX IF EXISTS convenio.ux_vinculo_doc_vigente;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS fecha_baja;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS nombre_remoto;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS limite_convenio;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS creado_por_f3;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS requiere_revision;
ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS motivo_revision;
ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS grupo_convenio_id;
ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS limite_credito_alta;
DELETE FROM convenio.bandeja_salida WHERE tipo IN ('FUNC_ALTA', 'FUNC_BAJA') AND estado IN ('PENDIENTE', 'ERROR');
DELETE FROM public.flyway_schema_history WHERE version = '300.7';
