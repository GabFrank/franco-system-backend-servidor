-- =====================================================================
-- movimiento_stock_lote.origen_asignacion: quien decidio el lote de una venta (#798)
-- =====================================================================
-- ELEGIDO | SUGERIDO | UNICO | AUTOMATICO | COMPLETADO (ver OrigenAsignacionLote).
-- NULL = fila anterior a la columna, desktop viejo o movimiento que no es venta. Sin backfill: no se
-- sabe como se asigno lo viejo. Sin CHECK: en las ventas el central es SUBSCRIBER (la escribe la filial).
--
-- ORDEN DE DESPLIEGUE --- ⚠️ ESTE CENTRAL VA ANTES QUE LA FILIAL (V126.3)
--
-- La venta sube por filial<N>_pub, que no tiene lista de columnas: la filial que tenga la columna la
-- publica, y un central sin ella deja la suscripcion en crash-loop ("missing replicated column").
--
-- LA BAJADA
--
-- Esta tabla tambien BAJA (compras, transferencias y ajustes). Agregar la columna sin mas cortaria
-- la bajada de toda filial que todavia no tenga V126.3. Por eso, antes de agregarla, cada publicacion
-- de bajada queda con la lista de columnas de hoy: origen_asignacion solo sube y las filiales se
-- pueden actualizar cuando sea.
--
-- PostgreSQL rechaza UPDATE y DELETE si hay lista de columnas y REPLICA IDENTITY FULL. La tabla pasa a
-- identidad por clave primaria (id, sucursal_id), que incluye la columna del filtro. ⚠️ No volver a
-- ponerla en FULL: se trabarian las compras. LogicalReplicationService ya lo tiene en cuenta.
--
-- No hace falta REFRESH PUBLICATION: las tablas publicadas son las mismas.
-- Una columna futura que deba BAJAR a las filiales hay que sumarla a estas listas.
--
-- Plan: docs/manuales-implementacion/operaciones/ORIGEN-ASIGNACION-LOTE-PLAN.md
-- =====================================================================
DO $$
DECLARE
    v_tabla    CONSTANT REGCLASS := 'operaciones.movimiento_stock_lote'::regclass;
    v_columnas TEXT;
    r          RECORD;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_publication_rel WHERE prrelid = v_tabla AND prattrs IS NULL) THEN
        RAISE NOTICE 'movimiento_stock_lote: sin publicaciones por ajustar';
        RETURN;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM pg_index WHERE indrelid = v_tabla AND indisprimary) THEN
        RAISE EXCEPTION 'operaciones.movimiento_stock_lote no tiene clave primaria: no se puede limitar lo que baja a las filiales';
    END IF;

    SELECT string_agg(quote_ident(attname), ', ' ORDER BY attnum) INTO v_columnas
    FROM pg_attribute
    WHERE attrelid = v_tabla AND attnum > 0 AND NOT attisdropped AND attgenerated = ''
      AND attname <> 'origen_asignacion';

    ALTER TABLE operaciones.movimiento_stock_lote REPLICA IDENTITY DEFAULT;

    -- DROP + ADD porque no hay ALTER para la lista de una sola tabla. Va en la misma transaccion: los
    -- suscriptores nunca ven la publicacion sin la tabla.
    FOR r IN
        SELECT p.pubname, pg_get_expr(pr.prqual, pr.prrelid) AS filtro
        FROM pg_publication_rel pr
        JOIN pg_publication p ON p.oid = pr.prpubid
        WHERE pr.prrelid = v_tabla AND pr.prattrs IS NULL
        ORDER BY p.pubname
    LOOP
        EXECUTE format('ALTER PUBLICATION %I DROP TABLE operaciones.movimiento_stock_lote', r.pubname);
        EXECUTE format('ALTER PUBLICATION %I ADD TABLE operaciones.movimiento_stock_lote (%s)%s',
                       r.pubname, v_columnas,
                       CASE WHEN r.filtro IS NULL THEN '' ELSE ' WHERE (' || r.filtro || ')' END);
        RAISE NOTICE 'movimiento_stock_lote: % publica solo las columnas de hoy', r.pubname;
    END LOOP;
END $$;

ALTER TABLE operaciones.movimiento_stock_lote ADD COLUMN IF NOT EXISTS origen_asignacion VARCHAR(20);

COMMENT ON COLUMN operaciones.movimiento_stock_lote.origen_asignacion IS
    'Quien decidio el lote de la venta: ELEGIDO, SUGERIDO, UNICO, AUTOMATICO o COMPLETADO. NULL = sin dato. La escribe la filial; no baja.';

-- Listado por cajero y dia. Parcial: solo las ventas con dato.
CREATE INDEX IF NOT EXISTS idx_msl_origen_asignacion
    ON operaciones.movimiento_stock_lote (creado_en DESC, origen_asignacion)
    WHERE origen_asignacion IS NOT NULL;
