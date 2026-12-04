-- Borra las tablas del modulo legacy Entrada/Salida (operaciones.entrada, entrada_item, salida, salida_item)
-- y sus tipos. El modulo no tenia acceso desde el menu del desktop y el codigo se elimina en esta version:
-- el stock se mueve por compras, devoluciones y transferencias. Issue central #720.
--
-- Solo se borran si estan vacias: en una base con datos se avisa y no se toca nada (las tablas sin
-- codigo que las use no molestan). Ninguna otra tabla, vista ni publicacion depende de ellas, y no
-- estan en configuraciones.replication_table.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM operaciones.entrada_item)
       OR EXISTS (SELECT 1 FROM operaciones.entrada)
       OR EXISTS (SELECT 1 FROM operaciones.salida_item)
       OR EXISTS (SELECT 1 FROM operaciones.salida) THEN
        RAISE NOTICE 'Entrada/Salida tiene datos: las tablas no se borran';
    ELSE
        DROP TABLE operaciones.entrada_item;
        DROP TABLE operaciones.salida_item;
        DROP TABLE operaciones.entrada;
        DROP TABLE operaciones.salida;
        DROP TYPE IF EXISTS operaciones.tipo_entrada;
        DROP TYPE IF EXISTS operaciones.tipo_salida;
    END IF;
END $$;
