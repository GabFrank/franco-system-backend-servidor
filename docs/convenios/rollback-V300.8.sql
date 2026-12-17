-- Vuelta atrás de V300.8 (convenio F4 v2: red venta por venta).
-- ORDEN BILATERAL (ver docs/convenios/runbook-volver-atras-f4v2.md):
-- 1) apagar la red en las DOS empresas (convenio.red.enabled=false) y rrhh.liquidacion.auto-aprobar.enabled=false;
-- 2) verificar en las dos que no hay descuentos de la red vigentes ni cierres CONFIRMADO: las liquidaciones con
--    renglones «COMPRAS EN ...» se rearman o se anulan antes;
-- 3) recién entonces correr este script en cada base.
-- La guarda aborta si queda algo de eso. Las tablas NO se borran: se renombran con sufijo _rb_YYYYMMDDHH24MISS (con sus
-- índices y secuencias) y se les quitan las FK, así las ventas de la red quedan para recuperarlas (runbook). Las columnas
-- nuevas de empresa_par y vinculo solo se quitan si están todas en NULL. Se puede correr dos veces.
DO $$
DECLARE
    sufijo text := to_char(clock_timestamp(), 'YYYYMMDDHH24MISS');
    t text;
    c record;
    hay boolean;
    tablas text[] := ARRAY['venta_red_evento', 'venta_red_descuento', 'venta_red_ajuste', 'venta_red', 'cierre_periodo',
                           'periodo_cerrado', 'limite_empleadora'];
BEGIN
    IF to_regclass('convenio.venta_red') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.venta_red_descuento WHERE vigente) THEN
            RAISE EXCEPTION 'Hay descuentos de la red vigentes: rearmar o anular esas liquidaciones (o revertir el descuento manual) antes.';
        END IF;
        IF EXISTS (SELECT 1 FROM convenio.cierre_periodo WHERE estado = 'CONFIRMADO') THEN
            RAISE EXCEPTION 'Hay cierres de período confirmados (con deuda entre empresas): anular la deuda de común acuerdo antes.';
        END IF;
        IF EXISTS (SELECT 1 FROM rrhh.liquidacion_item li JOIN rrhh.liquidacion_sueldo ls ON ls.id = li.liquidacion_id
                   WHERE li.referencia_tipo IN ('CONVENIO_RED', 'CONVENIO_RED_REINTEGRO') AND ls.estado <> 'ANULADA')
           OR EXISTS (SELECT 1 FROM rrhh.liquidacion_final_item fi JOIN rrhh.liquidacion_final lf ON lf.id = fi.liquidacion_final_id
                      WHERE fi.referencia_tipo IN ('CONVENIO_RED', 'CONVENIO_RED_REINTEGRO') AND lf.estado <> 'ANULADA') THEN
            RAISE EXCEPTION 'Hay liquidaciones no anuladas con renglones de la red: rearmarlas o anularlas antes.';
        END IF;
        -- Sin FK (para poder renombrar y que no las arrastre una versión vieja).
        FOR c IN SELECT con.conname, rel.relname FROM pg_constraint con JOIN pg_class rel ON rel.oid = con.conrelid
                 JOIN pg_namespace n ON n.oid = rel.relnamespace
                 WHERE n.nspname = 'convenio' AND con.contype = 'f' AND rel.relname = ANY (tablas) LOOP
            EXECUTE format('ALTER TABLE convenio.%I DROP CONSTRAINT %I', c.relname, c.conname);
        END LOOP;
        -- Índices (incluidas PK y UNIQUE) y secuencias: si no, CREATE ... IF NOT EXISTS los saltearía al volver a aplicar.
        FOR c IN SELECT i.relname FROM pg_index x JOIN pg_class i ON i.oid = x.indexrelid JOIN pg_class rel ON rel.oid = x.indrelid
                 JOIN pg_namespace n ON n.oid = rel.relnamespace WHERE n.nspname = 'convenio' AND rel.relname = ANY (tablas) LOOP
            EXECUTE format('ALTER INDEX convenio.%I RENAME TO %I', c.relname, c.relname || '_rb_' || sufijo);
        END LOOP;
        FOREACH t IN ARRAY tablas LOOP
            IF to_regclass('convenio.' || t || '_id_seq') IS NOT NULL THEN
                EXECUTE format('ALTER SEQUENCE convenio.%I RENAME TO %I', t || '_id_seq', t || '_id_seq_rb_' || sufijo);
            END IF;
            IF to_regclass('convenio.' || t) IS NOT NULL THEN
                EXECUTE format('ALTER TABLE convenio.%I RENAME TO %I', t, t || '_rb_' || sufijo);
            END IF;
        END LOOP;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'convenio' AND table_name = 'vinculo'
               AND column_name = 'limite_asignado') THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM convenio.vinculo WHERE limite_asignado IS NOT NULL)' INTO hay;
        IF NOT hay THEN
            ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS limite_asignado;
            ALTER TABLE convenio.vinculo DROP COLUMN IF EXISTS limite_vigente_desde;
        ELSE
            RAISE NOTICE 'vinculo tiene límites asignados: las columnas quedan (no molestan a la versión anterior).';
        END IF;
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'convenio' AND table_name = 'empresa_par'
               AND column_name = 'inicio_red') THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM convenio.empresa_par WHERE liquida_en_sistema IS NOT NULL OR inicio_red IS NOT NULL)' INTO hay;
        IF NOT hay THEN
            ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS liquida_en_sistema;
            ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS inicio_red;
        ELSE
            RAISE NOTICE 'empresa_par tiene configuración de la red cargada: las columnas quedan (no molestan a la versión anterior).';
        END IF;
    END IF;
    DELETE FROM public.flyway_schema_history WHERE version = '300.8';
END $$;
