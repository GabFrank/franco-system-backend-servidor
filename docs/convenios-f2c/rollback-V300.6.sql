-- Vuelta atrás de V300.6 (#746 F2c). Correr en LAS DOS bases, coordinado, y en este orden:
--   1) anular las compensaciones con la red encendida (o el procedimiento manual de apagar-red.md, que marca revertido_en);
--   2) revertir el PR de F2c (código);
--   3) este script.
-- No borra la auditoría: renombra las tablas con la fecha.

-- Lo que la compensación tocó en esta base (para revisar antes):
--   select i.*, c.uuid, c.estado from convenio.compensacion_item i join convenio.compensacion c on c.id = i.compensacion_id
--    where i.aplicado_en is not null order by c.id;

DO $$
BEGIN
    IF to_regclass('convenio.compensacion_item') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.compensacion_item WHERE aplicado_en IS NOT NULL AND revertido_en IS NULL) THEN
            RAISE EXCEPTION 'Hay compensaciones aplicadas sin revertir: anularlas (o revertirlas a mano) antes del rollback';
        END IF;
        IF EXISTS (SELECT 1 FROM convenio.compensacion WHERE estado IN
                   ('PROPUESTO','RETIRO_PENDIENTE','CONFIRMADO','DESCUADRE','ANULACION_PENDIENTE')) THEN
            RAISE EXCEPTION 'Hay compensaciones sin estado final: resolverlas antes del rollback';
        END IF;
        EXECUTE format('ALTER TABLE convenio.compensacion_evento RENAME TO compensacion_evento_rollback_%s', to_char(now(), 'YYYYMMDD'));
        EXECUTE format('ALTER TABLE convenio.compensacion_item RENAME TO compensacion_item_rollback_%s', to_char(now(), 'YYYYMMDD'));
        EXECUTE format('ALTER TABLE convenio.compensacion RENAME TO compensacion_rollback_%s', to_char(now(), 'YYYYMMDD'));
        ALTER INDEX IF EXISTS convenio.ux_compensacion_item_reserva RENAME TO ux_compensacion_item_reserva_rb;
        ALTER INDEX IF EXISTS convenio.ix_compensacion_item_deuda RENAME TO ix_compensacion_item_deuda_rb;
        ALTER INDEX IF EXISTS convenio.ix_compensacion_estado RENAME TO ix_compensacion_estado_rb;
        ALTER INDEX IF EXISTS convenio.ix_compensacion_evento RENAME TO ix_compensacion_evento_rb;
    END IF;
    DELETE FROM flyway_schema_history WHERE version = '300.6';
END $$;
