-- #159, segunda y ultima version: archiva financiero.movimiento_personas y la borra.
--
-- Desde V297.1 (en produccion el 10/12/2026) nadie la escribe, nadie la lee y no sube de las
-- filiales. El historial (ventas a credito de 2023 a 2024-10) queda en
-- financiero.movimiento_personas_archivo, que no tiene lector a proposito: es un registro contable
-- que se consulta a mano. No se registra en replication_table, asi que no se publica.
--
-- tipo pasa a text: si el archivo conservara el enum, el DROP TYPE fallaria.
--
-- ORDEN: antes que la V127.1 del filial en cada canal. AlineacionIdsFilialService deja de nombrar
-- la tabla en este mismo release; un central anterior fallaria al alinear una filial sin la tabla.
--
-- ERRORES: borrar las FK bloquea tambien personas.persona y personas.usuario. Si un lock no llega en
-- 10 s, o hay un deadlock con la replica, se deshace todo el bloque, queda un WARNING y el central
-- arranca igual, con la tabla como estaba; se termina a mano corriendo este mismo bloque. Es una
-- limpieza: no justifica tumbar el arranque. Cualquier otro error si aborta.
--
-- ROLLBACK: un JAR anterior arranca y funciona (ya no tiene la entidad), salvo la mutation manual
-- alinearSecuenciasFiliales, que da error en esta tabla. Los datos se recuperan del archivo.

DO $$
DECLARE
    v_origen  bigint;
    v_archivo bigint;
BEGIN
    IF to_regclass('financiero.movimiento_personas') IS NULL THEN
        RAISE NOTICE 'financiero.movimiento_personas no existe, nada que archivar (#159)';
        RETURN;
    END IF;

    SET LOCAL lock_timeout = '10s';
    LOCK TABLE financiero.movimiento_personas IN ACCESS EXCLUSIVE MODE;

    CREATE TABLE financiero.movimiento_personas_archivo AS
    SELECT id, observacion, persona_id, tipo::text AS tipo, referencia_id, valor_total, activo,
           vencimiento, usuario_id, creado_en
      FROM financiero.movimiento_personas;
    ALTER TABLE financiero.movimiento_personas_archivo ADD PRIMARY KEY (id);

    COMMENT ON TABLE financiero.movimiento_personas_archivo IS
        'Copia de financiero.movimiento_personas antes de borrarla (#159, V312.1). Solo consulta manual: sin lectores ni escritores en el codigo, no se replica. VENTA_CREDITO guarda valor_total en negativo. El historial puede estar incompleto.';

    SELECT count(*) INTO v_origen FROM financiero.movimiento_personas;
    SELECT count(*) INTO v_archivo FROM financiero.movimiento_personas_archivo;
    IF v_origen <> v_archivo THEN
        RAISE EXCEPTION 'El archivo de movimiento_personas tiene % filas y la tabla %: no se borra (#159)',
            v_archivo, v_origen;
    END IF;

    -- Si la fila quedara, el sync de publicaciones intentaria publicar una tabla que no existe en
    -- cuanto alguien la habilitara.
    DELETE FROM configuraciones.replication_table WHERE table_name = 'financiero.movimiento_personas';

    -- Se llevan consigo la secuencia (OWNED BY), el trigger rechazar_id_de_filial y su lugar en
    -- cualquier publicacion. El IF EXISTS cubre bases donde la secuencia no fuera OWNED BY.
    DROP TABLE financiero.movimiento_personas;
    DROP SEQUENCE IF EXISTS financiero.movimiento_personas_id_seq;
    DROP TYPE IF EXISTS financiero.tipo_movimiento_personas;

    RAISE NOTICE 'financiero.movimiento_personas archivada (% filas) y borrada (#159)', v_archivo;
EXCEPTION WHEN lock_not_available OR deadlock_detected THEN
    RAISE WARNING 'No se pudo archivar financiero.movimiento_personas (#159): %. Correr a mano el bloque de V312.1.', SQLERRM;
END $$;
