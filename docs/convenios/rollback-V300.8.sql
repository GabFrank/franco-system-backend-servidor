-- Vuelta atrás de V300.8 (convenio F4: cierre mensual por lote).
-- ORDEN BILATERAL: 1) apagar el flag del par en las DOS empresas (convenio.red.enabled=false o empresa_par.activo=false);
-- 2) verificar en las dos que no queda ningún lote vigente (estado <> 'ANULADO'): los aplicados se anulan de común
-- acuerdo (convenioLotePedirAnulacion) antes; 3) recién entonces correr este script en cada base.
-- La guarda aborta si hay un lote no ANULADO o un ítem de lote en una liquidación (mensual o final) no anulada.
-- Las tablas no se borran: se renombran con sufijo _rb_YYYYMMDDHH24MISS (con sus índices y secuencias) y se les quitan
-- las FK. Las columnas nuevas de empresa_par solo se quitan si están todas en NULL. Se puede correr dos veces.
DO $$
DECLARE
    sufijo text := to_char(clock_timestamp(), 'YYYYMMDDHH24MISS');
    t text;
    hay boolean;
BEGIN
    IF to_regclass('convenio.lote') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.lote WHERE estado <> 'ANULADO') THEN
            RAISE EXCEPTION 'Hay lotes de convenio sin anular: anularlos de común acuerdo (y apagar el par en las dos empresas) antes.';
        END IF;
        IF EXISTS (SELECT 1 FROM rrhh.liquidacion_item li JOIN rrhh.liquidacion_sueldo ls ON ls.id = li.liquidacion_id
                   WHERE li.referencia_tipo = 'CONVENIO_RED_ITEM' AND ls.estado <> 'ANULADA')
           OR EXISTS (SELECT 1 FROM rrhh.liquidacion_final_item fi JOIN rrhh.liquidacion_final lf ON lf.id = fi.liquidacion_final_id
                   WHERE fi.referencia_tipo = 'CONVENIO_RED_ITEM' AND lf.estado <> 'ANULADA') THEN
            RAISE EXCEPTION 'Hay liquidaciones no anuladas con descuentos de lotes de convenio: rearmarlas o anularlas antes.';
        END IF;
        ALTER TABLE convenio.lote_evento DROP CONSTRAINT IF EXISTS lote_evento_lote_id_fkey;
        ALTER TABLE convenio.lote_item DROP CONSTRAINT IF EXISTS lote_item_lote_id_fkey;
        ALTER TABLE convenio.lote DROP CONSTRAINT IF EXISTS lote_empresa_par_id_fkey;
        FOREACH t IN ARRAY ARRAY['ux_lote_mensual_vigente', 'ux_lote_egreso_vigente', 'ix_lote_par_estado', 'lote_pkey', 'lote_uuid_key',
                                 'ix_lote_item_lote', 'ix_lote_item_funcionario', 'ux_lote_item_cuota_vigente', 'lote_item_pkey',
                                 'uq_lote_item', 'ix_lote_evento_lote', 'lote_evento_pkey'] LOOP
            IF to_regclass('convenio.' || t) IS NOT NULL THEN
                EXECUTE format('ALTER INDEX convenio.%I RENAME TO %I', t, t || '_rb_' || sufijo);
            END IF;
        END LOOP;
        FOREACH t IN ARRAY ARRAY['lote_id_seq', 'lote_item_id_seq', 'lote_evento_id_seq'] LOOP
            IF to_regclass('convenio.' || t) IS NOT NULL THEN
                EXECUTE format('ALTER SEQUENCE convenio.%I RENAME TO %I', t, t || '_rb_' || sufijo);
            END IF;
        END LOOP;
        EXECUTE format('ALTER TABLE convenio.lote_evento RENAME TO lote_evento_rb_%s', sufijo);
        EXECUTE format('ALTER TABLE convenio.lote_item RENAME TO lote_item_rb_%s', sufijo);
        EXECUTE format('ALTER TABLE convenio.lote RENAME TO lote_rb_%s', sufijo);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema = 'convenio' AND table_name = 'empresa_par'
               AND column_name = 'inicio_red') THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM convenio.empresa_par WHERE dia_corte IS NOT NULL OR liquida_en_sistema IS NOT NULL'
                || ' OR inicio_red IS NOT NULL)' INTO hay;
        IF NOT hay THEN
            ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS dia_corte;
            ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS liquida_en_sistema;
            ALTER TABLE convenio.empresa_par DROP COLUMN IF EXISTS inicio_red;
        ELSE
            RAISE NOTICE 'empresa_par tiene configuración de cierre cargada: las columnas quedan (no molestan a la versión anterior).';
        END IF;
    END IF;
    DELETE FROM public.flyway_schema_history WHERE version = '300.8';
END $$;
