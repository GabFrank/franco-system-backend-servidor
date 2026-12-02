-- =====================================================================
-- precio reservado para clientes: alta de productos.precio_cliente en central_pub
-- =====================================================================
-- QUE PROBLEMA RESUELVE
--
-- V291.3 creo la tabla y la registro en replication_table (MAIN_TO_ALL), pero el ALTER PUBLICATION
-- quedaba a cargo del ReplicationPublicationSyncScheduler (cada hora, y apagado en dev). Mientras
-- tanto la reserva se carga en el central y nunca llega a la filial: el punto de venta cobra el
-- precio reservado a cualquiera. Mismo caso que los sorteos (V285.3): la publicacion se arma en
-- la migracion, sin configurar nada a mano en cada instancia.
--
-- ORDEN DE DESPLIEGUE --- ⚠️ EL FILIAL (V119.3) VA ANTES, EN CADA FILIAL
--
-- Una filial sin productos.precio_cliente corta TODA su replicacion entrante apenas la tabla entra
-- a central_pub ("logical replication target relation does not exist").
--
-- REFRESH DE LAS SUSCRIPCIONES (no va aca)
--
-- ALTER SUBSCRIPTION ... REFRESH PUBLICATION no se puede ejecutar dentro de una transaccion, y
-- Flyway corre cada migracion en una. Lo hace el central con replication.sync
-- (LogicalReplicationService.syncPublicationsWithReplicationTable, paso 4). copy_data=false: la
-- tabla es nueva, asi que no hay reservas viejas que copiar si se despliega antes de cargarlas.
--
-- IDEMPOTENTE: ADD TABLE sobre una tabla ya publicada es error, asi que se pregunta antes. Si la
-- base no tiene central_pub (replicacion sin configurar, CI) no hace nada.
-- =====================================================================
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'central_pub') THEN
        RAISE NOTICE 'No existe central_pub - se omite (replicacion no configurada en esta base)';
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1 FROM pg_publication_tables
        WHERE pubname = 'central_pub' AND schemaname = 'productos' AND tablename = 'precio_cliente'
    ) THEN
        RAISE NOTICE 'productos.precio_cliente ya esta en central_pub';
    ELSE
        ALTER PUBLICATION central_pub ADD TABLE productos.precio_cliente;
        RAISE NOTICE 'Agregada productos.precio_cliente a central_pub';
    END IF;
END $$;
