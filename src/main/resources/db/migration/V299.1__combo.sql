-- =====================================================================
-- combo, combo_item, combo_sucursal: combos por codigo para el PDV
-- =====================================================================
-- QUE PROBLEMA RESUELVE
--
-- Un combo (ej. canasta navidena) es una lista de presentaciones con un codigo. El cajero escribe
-- el codigo en el PDV y la venta se carga con cada item como una linea normal: stock, IVA y
-- factura por item. El precio es la suma de los items a su precio en la sucursal.
-- Ver docs/manuales-implementacion/productos/PLAN-COMBOS.md
--
-- ORDEN DE DESPLIEGUE --- ⚠️ EL ESPEJO DEL FILIAL (V124.1) VA ANTES, EN CADA FILIAL DEL CANAL
--
-- Son MAIN_TO_ALL. Apenas entran a central_pub, una filial SIN las tablas corta TODA su
-- replicacion entrante al primer combo. En alpha el alta a la publicacion es AUTOMATICA ~2 min
-- despues del arranque (ReplicationPublicationSyncScheduler): el checklist de filiales va ANTES
-- del deploy. En farmacia/bodega el alta es manual (ver el plan, seccion Despliegue).
--
-- copy_data=false: un combo cargado antes de que una filial refresque su suscripcion no le llega
-- nunca. Ningun combo se carga hasta verificar srsubstate='r' en todas.
--
-- SIN SEED NI ALTER PUBLICATION: mismo criterio que V231.1/V232.1.
--
-- GUARDA: las entidades Combo/ComboItem existian desde el esquema inicial con otra forma
-- (producto_id, valor_total) aunque ninguna migracion creo las tablas. Si alguna base las tuviera
-- con esa forma, IF NOT EXISTS la taparia y se publicaria la tabla vieja: se aborta.
--
-- Corte de emergencia: UPDATE productos.combo SET activo = false WHERE activo; (se replica).
-- =====================================================================
SET LOCAL lock_timeout = '5s';

DO $$
BEGIN
    IF to_regclass('productos.combo') IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'productos' AND table_name = 'combo' AND column_name = 'codigo') THEN
        RAISE EXCEPTION 'productos.combo ya existe con otra forma (sin codigo): revisar a mano antes de migrar';
    END IF;
    IF to_regclass('productos.combo_item') IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'productos' AND table_name = 'combo_item' AND column_name = 'presentacion_id') THEN
        RAISE EXCEPTION 'productos.combo_item ya existe con otra forma (sin presentacion_id): revisar a mano antes de migrar';
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS productos.combo (
    id               BIGSERIAL PRIMARY KEY,
    codigo           VARCHAR   NOT NULL,
    descripcion      VARCHAR   NOT NULL,
    activo           BOOLEAN   NOT NULL DEFAULT TRUE,
    todas_sucursales BOOLEAN   NOT NULL DEFAULT TRUE,
    usuario_id       BIGINT,
    creado_en        TIMESTAMP DEFAULT NOW(),
    -- Precio del combo en guaranies; NULL = la suma de sus productos. El PDV reparte la rebaja.
    precio           NUMERIC,
    CONSTRAINT ck_combo_precio CHECK (precio IS NULL OR precio > 0),
    CONSTRAINT fk_combo_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario (id) ON DELETE SET NULL
);

-- La tabla pudo crearse antes sin el precio (base de prueba): se agrega si falta.
ALTER TABLE productos.combo ADD COLUMN IF NOT EXISTS precio NUMERIC;

CREATE TABLE IF NOT EXISTS productos.combo_item (
    id              BIGSERIAL PRIMARY KEY,
    combo_id        BIGINT    NOT NULL,
    presentacion_id BIGINT    NOT NULL,
    cantidad        NUMERIC   NOT NULL,
    usuario_id      BIGINT,
    creado_en       TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_combo_item_combo FOREIGN KEY (combo_id)
        REFERENCES productos.combo (id) ON DELETE CASCADE,
    CONSTRAINT fk_combo_item_presentacion FOREIGN KEY (presentacion_id)
        REFERENCES productos.presentacion (id),
    CONSTRAINT fk_combo_item_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario (id) ON DELETE SET NULL,
    CONSTRAINT ck_combo_item_cantidad CHECK (cantidad > 0),
    CONSTRAINT uq_combo_item_presentacion UNIQUE (combo_id, presentacion_id)
);

CREATE TABLE IF NOT EXISTS productos.combo_sucursal (
    id          BIGSERIAL PRIMARY KEY,
    combo_id    BIGINT NOT NULL,
    sucursal_id BIGINT NOT NULL,
    CONSTRAINT fk_combo_sucursal_combo FOREIGN KEY (combo_id)
        REFERENCES productos.combo (id) ON DELETE CASCADE,
    CONSTRAINT fk_combo_sucursal_sucursal FOREIGN KEY (sucursal_id)
        REFERENCES empresarial.sucursal (id),
    CONSTRAINT uq_combo_sucursal UNIQUE (combo_id, sucursal_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_combo_codigo_upper ON productos.combo (upper(codigo));
CREATE INDEX IF NOT EXISTS idx_combo_item_combo ON productos.combo_item (combo_id);

COMMENT ON TABLE productos.combo IS
    'Combo por codigo para el PDV (MAIN_TO_ALL; la filial lo lee con comboPorCodigo). Corte de emergencia: UPDATE productos.combo SET activo=false WHERE activo.';

INSERT INTO configuraciones.replication_table
    (table_name, direction, description, enabled, replicate_central_to_branch_with_filter, creado_en)
VALUES
    ('productos.combo', 'MAIN_TO_ALL', 'Combo por codigo', true, false, NOW()),
    ('productos.combo_item', 'MAIN_TO_ALL', 'Item de combo', true, false, NOW()),
    ('productos.combo_sucursal', 'MAIN_TO_ALL', 'Sucursales de un combo', true, false, NOW())
ON CONFLICT (table_name) DO NOTHING;
