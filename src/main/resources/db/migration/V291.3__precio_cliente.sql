-- =====================================================================
-- precio_cliente: precios reservados para clientes
-- =====================================================================
-- QUE PROBLEMA RESUELVE
--
-- Vender una presentacion (o un precio de ella) mas barato a uno o mas clientes concretos sin
-- que ese precio sirva para todos. Una fila activa aca dice "este precio_por_sucursal es solo para
-- este cliente". Un precio sin filas activas es global: todo lo que existia antes sigue igual.
-- El POS lo carga como cualquier otro; la filial (PrecioReservadoValidador) solo guarda la venta si
-- es por convenio o con factura a un cliente habilitado. Ver
-- docs/manuales-implementacion/productos/SPEC-PRECIO-RESERVADO-CLIENTE.md
--
-- ORDEN DE DESPLIEGUE --- ⚠️ EL ESPEJO DEL FILIAL (V119.3) VA ANTES, EN CADA FILIAL
--
-- Es MAIN_TO_ALL. Apenas entra a central_pub, una filial SIN la tabla corta TODA su replicacion
-- entrante a la primera reserva (apply worker en bucle: "logical replication target relation does
-- not exist"). En alpha el alta a la publicacion es AUTOMATICA ~2 min despues del arranque
-- (ReplicationPublicationSyncScheduler, REPLICATION_SYNC_ENABLED=true): el checklist de filiales
-- va ANTES del deploy. En farmacia/bodega el alta es manual, igual que precio_especial_sucursal.
--
-- copy_data=false: una reserva cargada antes de que una filial refresque su suscripcion NO le llega
-- nunca. Ninguna reserva se carga hasta verificar srsubstate='r' en todas.
--
-- ESTE ES EL LADO PUBLISHER: las restricciones viven aca. Quitar un cliente es activo=false (nunca
-- DELETE): el UNIQUE (precio_id, cliente_id) hace que volver a reservarlo reactive la misma fila.
-- ON DELETE CASCADE desde precio_por_sucursal: borrar un precio borra sus reservas y replica el DELETE.
-- =====================================================================
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS productos.precio_cliente (
    id          BIGSERIAL PRIMARY KEY,
    precio_id   BIGINT    NOT NULL,
    cliente_id  BIGINT    NOT NULL,
    activo      BOOLEAN   NOT NULL DEFAULT TRUE,
    usuario_id  BIGINT,
    creado_en   TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_precio_cliente_precio FOREIGN KEY (precio_id)
        REFERENCES productos.precio_por_sucursal (id) ON DELETE CASCADE,
    CONSTRAINT fk_precio_cliente_cliente FOREIGN KEY (cliente_id)
        REFERENCES personas.cliente (id),
    CONSTRAINT fk_precio_cliente_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario (id) ON DELETE SET NULL,
    CONSTRAINT uq_precio_cliente UNIQUE (precio_id, cliente_id),
    CONSTRAINT ck_precio_cliente_no_consumidor_final CHECK (cliente_id <> 0)
);

CREATE INDEX IF NOT EXISTS idx_precio_cliente_precio
    ON productos.precio_cliente (precio_id);

COMMENT ON TABLE productos.precio_cliente IS
    'Clientes habilitados para un precio_por_sucursal reservado. Sin filas activas = precio para todos. MAIN_TO_ALL: la filial valida al guardar la venta. Corte de emergencia: UPDATE ... SET activo=false WHERE activo, o precio.reservado.habilitado=false en la filial.';

INSERT INTO configuraciones.replication_table
    (table_name, direction, description, enabled, replicate_central_to_branch_with_filter, creado_en)
VALUES
    ('productos.precio_cliente', 'MAIN_TO_ALL', 'Precio reservado para clientes', true, false, NOW())
ON CONFLICT (table_name) DO NOTHING;
