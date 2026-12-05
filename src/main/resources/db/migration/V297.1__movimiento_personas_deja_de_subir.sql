-- #159: financiero.movimiento_personas deja de subir de las filiales al central (BRANCH_TO_MAIN, V112).
--
-- Nadie la lee y desde este release nadie la escribe: RRHH se desvinculo en 2026-07 (d3e502cc), la
-- venta a credito del central dejo de escribirla y la del filial nunca la guardaba. La ultima fila
-- en la copia local de bodega es del 2024-10-01. Primer paso de la estrategia de 2 versiones: la
-- tabla y sus filas quedan; el archivo y el DROP van en un release posterior (plan en
-- docs/manuales-implementacion/financiero/plan-movimiento-personas-eliminar-159.md).
--
-- enabled = false: getBranchToMainTableNames solo mira las habilitadas, asi el sync de publicaciones
-- (scheduler, boton "Sincronizar publicaciones" y alta de filial) no la vuelve a agregar a la
-- publicacion de subida de ninguna filial. Sacarla de esa publicacion lo hace la V122.1 del filial:
-- vive en la base de cada filial, no aca. Mismo patron que V296.1 (#165).
--
-- ORDEN: esta migracion va antes que la V122.1 del filial en cada canal. Si una filial saca la
-- tabla mientras su central todavia la tiene habilitada, el sync la vuelve a publicar sin aviso.
--
-- No toca datos de movimiento_personas ni ninguna publicacion del central.
-- Reversible: enabled = true. El sync la vuelve a agregar solo en las publicaciones con nombre
-- estandar (<db>_filialN_pub); en las demas, ALTER PUBLICATION ... ADD TABLE a mano.

SET LOCAL lock_timeout = '10s';

DO $$
DECLARE
    v_filas integer;
    v_estado text;
BEGIN
    UPDATE configuraciones.replication_table
       SET enabled = false,
           description = left(concat_ws(' -- ', description, 'no sube: nadie la escribe ni la lee (#159)'), 500)
     WHERE table_name = 'financiero.movimiento_personas'
       AND direction = 'BRANCH_TO_MAIN'
       AND enabled;
    GET DIAGNOSTICS v_filas = ROW_COUNT;

    IF v_filas > 0 THEN
        RAISE NOTICE 'financiero.movimiento_personas deshabilitada en replication_table (#159)';
    ELSE
        SELECT CASE WHEN NOT enabled THEN 'ya estaba deshabilitada'
                    ELSE 'tiene direccion ' || direction END
          INTO v_estado
          FROM configuraciones.replication_table
         WHERE table_name = 'financiero.movimiento_personas';
        RAISE NOTICE 'financiero.movimiento_personas sin cambios en replication_table (#159): %',
            coalesce(v_estado, 'no esta registrada');
    END IF;
END $$;

-- El comentario es documentacion: si su lock (ShareUpdateExclusive, choca con un VACUUM manual)
-- no llega en 10 s, se avisa y la migracion sigue en vez de impedir que el central arranque.
DO $$
BEGIN
    IF to_regclass('financiero.movimiento_personas') IS NULL THEN
        RETURN;
    END IF;
    COMMENT ON TABLE financiero.movimiento_personas IS
        'Sin escritores ni lectores desde #159 (V297.1): no sube de las filiales. Se archiva y se borra en un release posterior. No usarla para reportes ni lectores nuevos.';
EXCEPTION WHEN lock_not_available THEN
    RAISE WARNING 'No se pudo comentar financiero.movimiento_personas (#159): %', SQLERRM;
END $$;
