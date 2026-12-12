-- Vuelta atrás de V300.6 (#746 F2c). Correr en LAS DOS bases, coordinado, y en este orden:
--   1) anular las compensaciones con la red encendida (o el procedimiento manual de apagar-red.md, que marca revertido_en);
--   2) revertir el PR de F2c (código);
--   3) este script.
-- No borra la auditoría: renombra las tablas con la fecha.

-- Lo que la compensación tocó en esta base (para revisar antes):
--   select i.*, c.uuid, c.estado from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id
--    where i.aplicado_en is not null order by c.id;

DO $$
DECLARE
    sufijo text;
    tabla text;
    r record;
BEGIN
    IF to_regclass('convenio.compensacion_item') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.compensacion_item WHERE aplicado_en IS NOT NULL AND revertido_en IS NULL) THEN
            RAISE EXCEPTION 'Hay compensaciones aplicadas sin revertir: anularlas (o revertirlas a mano) antes del rollback';
        END IF;
        IF EXISTS (SELECT 1 FROM convenio.compensacion WHERE estado IN
                   ('PROPUESTO','RETIRO_PENDIENTE','CONFIRMADO','DESCUADRE','ANULACION_PENDIENTE')) THEN
            RAISE EXCEPTION 'Hay compensaciones sin estado final: resolverlas antes del rollback';
        END IF;
        -- Se renombra todo lo que ocupa nombre en el esquema (tablas, índices —incluidos los de PK/UNIQUE— y secuencias)
        -- para que V300.6 se pueda volver a aplicar sin choques, y se quitan las FK de las tablas guardadas
        -- (no deben trabar borrados en deuda_empresa ni empresa_par). Los datos quedan intactos.
        sufijo := '_rb_' || to_char(now(), 'YYYYMMDDHH24MI');
        FOREACH tabla IN ARRAY ARRAY['compensacion_evento', 'compensacion_item', 'compensacion'] LOOP
            FOR r IN SELECT conname FROM pg_constraint
                      WHERE conrelid = format('convenio.%I', tabla)::regclass AND contype = 'f' LOOP
                EXECUTE format('ALTER TABLE convenio.%I DROP CONSTRAINT %I', tabla, r.conname);
            END LOOP;
            FOR r IN SELECT i.relname FROM pg_index x JOIN pg_class i ON i.oid = x.indexrelid
                      WHERE x.indrelid = format('convenio.%I', tabla)::regclass LOOP
                EXECUTE format('ALTER INDEX convenio.%I RENAME TO %I', r.relname, left(r.relname, 63 - length(sufijo)) || sufijo);
            END LOOP;
            FOR r IN SELECT s.relname FROM pg_depend d JOIN pg_class s ON s.oid = d.objid AND s.relkind = 'S'
                      WHERE d.refobjid = format('convenio.%I', tabla)::regclass AND d.deptype = 'a' LOOP
                EXECUTE format('ALTER SEQUENCE convenio.%I RENAME TO %I', r.relname, left(r.relname, 63 - length(sufijo)) || sufijo);
            END LOOP;
            EXECUTE format('ALTER TABLE convenio.%I RENAME TO %I', tabla, tabla || sufijo);
        END LOOP;
    END IF;
    DELETE FROM flyway_schema_history WHERE version = '300.6';
END $$;
