-- #165: financiero.movimiento_caja deja de subir de las filiales al central (BRANCH_TO_MAIN, V112).
--
-- En el central nadie la lee: generarBalance usa conteo_moneda, y los unicos caminos que la tocan
-- (saveGastoDetalle, saveVenta/saveCobro, las queries movimientoCaja) no los llama ningun cliente.
-- Y desde el filial #245 la filial ya casi no la escribe: solo las filas de respaldo de un conteo
-- sin billetes, que lee ella misma en su base.
--
-- enabled = false: getBranchToMainTableNames solo mira las habilitadas, asi el sync de publicaciones
-- (scheduler, boton "Sincronizar publicaciones" y alta de filial) no la vuelve a agregar a la
-- publicacion de subida de ninguna filial. Sacarla de esa publicacion lo hace la V121.1 del filial:
-- vive en la base de cada filial, no aca. Mismo patron que V224.3 y V294.1.
--
-- ORDEN: esta migracion va antes que la V121.1 del filial en cada canal. Si una filial saca la
-- tabla mientras su central todavia la tiene habilitada, el sync la vuelve a publicar sin aviso.
--
-- No toca datos de movimiento_caja ni ninguna publicacion del central.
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
           description = left(concat_ws(' -- ', description, 'no sube: el central no la lee (#165)'), 500)
     WHERE table_name = 'financiero.movimiento_caja'
       AND direction = 'BRANCH_TO_MAIN'
       AND enabled;
    GET DIAGNOSTICS v_filas = ROW_COUNT;

    IF v_filas > 0 THEN
        RAISE NOTICE 'financiero.movimiento_caja deshabilitada en replication_table (#165)';
    ELSE
        SELECT CASE WHEN NOT enabled THEN 'ya estaba deshabilitada'
                    ELSE 'tiene direccion ' || direction END
          INTO v_estado
          FROM configuraciones.replication_table
         WHERE table_name = 'financiero.movimiento_caja';
        RAISE NOTICE 'financiero.movimiento_caja sin cambios en replication_table (#165): %',
            coalesce(v_estado, 'no esta registrada');
    END IF;
END $$;

-- El comentario es documentacion: si su lock (ShareUpdateExclusive, choca con un VACUUM manual)
-- no llega en 10 s, se avisa y la migracion sigue en vez de impedir que el central arranque.
DO $$
BEGIN
    COMMENT ON TABLE financiero.movimiento_caja IS
        'No sube de las filiales al central desde #165 (V296.1): en el central quedan solo las filas viejas, que divergen de las filiales. No usarla para reportes ni lectores nuevos del central.';
EXCEPTION WHEN lock_not_available THEN
    RAISE WARNING 'No se pudo comentar financiero.movimiento_caja (#165): %', SQLERRM;
END $$;
