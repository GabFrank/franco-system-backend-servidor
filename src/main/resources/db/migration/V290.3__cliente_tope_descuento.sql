-- =====================================================================
-- personas.cliente: tope de descuento propio del cliente
-- =====================================================================
-- Un cliente puede tener su propio tope de descuento (porcentaje del total del cobro) que
-- reemplaza al de configuracion_cobro. NULL = sin tope propio: se usa el general.
--
-- ORDEN DE DESPLIEGUE --- ⚠️ ESTA VA DESPUES DEL ESPEJO DEL FILIAL (V118.3)
--
-- La tabla cliente ya se replica. Una filial sin esta columna falla al aplicar el proximo UPDATE
-- ("missing replicated columns") y se traba la suscripcion. Antes de desplegar este JAR, cada
-- filial tiene que tener 118.3 en flyway_schema_history. Agregar una columna no cambia la lista
-- de tablas publicadas: no hace falta REFRESH ni ALTER PUBLICATION.
-- =====================================================================
ALTER TABLE personas.cliente
    ADD COLUMN IF NOT EXISTS descuento_tope_porcentaje NUMERIC(6, 2) NULL;

ALTER TABLE personas.cliente DROP CONSTRAINT IF EXISTS cliente_descuento_tope_porcentaje_chk;
ALTER TABLE personas.cliente ADD CONSTRAINT cliente_descuento_tope_porcentaje_chk
    CHECK (descuento_tope_porcentaje IS NULL OR (descuento_tope_porcentaje > 0 AND descuento_tope_porcentaje <= 100));

COMMENT ON COLUMN personas.cliente.descuento_tope_porcentaje IS
    'Tope propio del descuento del cobro, en porcentaje del total. NULL = usa el de configuracion_cobro.';
