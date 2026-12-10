-- #155: financiero.evento_inutilizacion_de y evento_inutilizacion_de_documento_electronico son solo
-- del central (el filial no las tiene). V118 las saco de central_pub, pero:
--   - quedaron en las publications por filial (en farmacia, central_filial1_pub y central_filial3_pub);
--   - V112 las dejo en replication_table como MAIN_TO_ALL habilitadas, y el sync de publicaciones
--     (ReplicationPublicationSyncScheduler / boton "Sincronizar publicaciones") las volvio a agregar
--     a central_pub: en farmacia estaban otra vez ahi el 2026-12-04.
-- Publicar una tabla que la filial no tiene corta su REFRESH PUBLICATION y, si llega un cambio, su
-- suscripcion ("relation ... does not exist").
--
-- Mismo patron que V224.3 (enabled = false) y V282.3 (recorrer pg_publication_tables).
-- Reversible: enabled = true y ALTER PUBLICATION ... ADD TABLE, aunque el filial no tiene las tablas.

SET LOCAL lock_timeout = '10s';

-- enabled = false: getMainToAllTableNames solo mira las habilitadas, asi el sync no las vuelve a agregar.
UPDATE configuraciones.replication_table
   SET enabled = false,
       description = left(concat_ws(' -- ', description, 'solo central, no replicar (#155)'), 500)
 WHERE table_name IN ('financiero.evento_inutilizacion_de',
                      'financiero.evento_inutilizacion_de_documento_electronico')
   AND enabled;

-- Sacarlas de toda publication, sea cual sea el nombre: central_pub, central_filialN_pub (nombre viejo,
-- que el sync no recorre) y central_<db>_filialN_pub.
DO $$
DECLARE
    r record;
BEGIN
    FOR r IN
        SELECT pt.pubname, pt.schemaname, pt.tablename
          FROM pg_publication_tables pt
          JOIN pg_publication p ON p.pubname = pt.pubname
         WHERE pt.schemaname = 'financiero'
           AND pt.tablename IN ('evento_inutilizacion_de', 'evento_inutilizacion_de_documento_electronico')
           AND NOT p.puballtables
    LOOP
        BEGIN
            EXECUTE format('ALTER PUBLICATION %I DROP TABLE %I.%I', r.pubname, r.schemaname, r.tablename);
            RAISE NOTICE '%.% sacada de %', r.schemaname, r.tablename, r.pubname;
        EXCEPTION WHEN insufficient_privilege THEN
            -- Una publication de otro duenio no traba el arranque del central; se saca a mano.
            -- Cualquier otro error (lock_timeout incluido) aborta la migracion y se reintenta en el
            -- proximo deploy: si se lo tragara, quedaria aplicada con la tabla todavia publicada.
            RAISE WARNING 'No se pudo sacar %.% de % (#155): %', r.schemaname, r.tablename, r.pubname, SQLERRM;
        END;
    END LOOP;
END $$;
