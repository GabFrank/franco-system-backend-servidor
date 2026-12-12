-- Vuelta atrás de V300.5 (convenio F2b). Solo con la tabla vacía: un movimiento, aunque esté ANULADO o devuelto,
-- está ligado por id a movimientos de caja, banco, pagos y cuenta del cliente; borrarlo los deja huérfanos. Si ya
-- hubo movimientos, la vuelta atrás es apagar convenio.red.enabled, no borrar. Se puede correr dos veces.
DO $$
DECLARE
    hay_manual boolean := false;
BEGIN
    IF to_regclass('convenio.deuda_movimiento') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.deuda_movimiento) THEN
            RAISE EXCEPTION 'Hay movimientos de plata de deudas entre empresas: no se borra. Apagar convenio.red.enabled.';
        END IF;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'convenio'
               AND table_name = 'deuda_empresa' AND column_name = 'manual_desde') THEN
        -- Dinámico: si la columna ya no está (segunda corrida), la consulta ni se prepara.
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM convenio.deuda_empresa WHERE manual_desde IS NOT NULL)' INTO hay_manual;
        IF hay_manual THEN
            RAISE EXCEPTION 'Hay deudas pasadas a manual: no se borra. Apagar convenio.red.enabled.';
        END IF;
    END IF;
END $$;
DROP TABLE IF EXISTS convenio.deuda_movimiento;
ALTER TABLE IF EXISTS convenio.deuda_empresa DROP COLUMN IF EXISTS manual_desde;
DELETE FROM public.flyway_schema_history WHERE version = '300.5';
