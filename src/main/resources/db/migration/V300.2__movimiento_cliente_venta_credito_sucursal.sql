-- Red de convenios (#746), entrega F1-pre.
-- venta_credito y venta_credito_cuota tienen PK compuesta (id, sucursal_id): el id solo no identifica
-- la venta. Se agrega la sucursal al libro del cliente para poder referenciarla sin ambigüedad.
-- Solo agrega una columna NULL: el código anterior la ignora.
ALTER TABLE financiero.movimiento_cliente ADD COLUMN IF NOT EXISTS venta_credito_sucursal_id bigint NULL;

-- Completa los movimientos existentes solo cuando la cuota (o la venta) es única por id.
UPDATE financiero.movimiento_cliente mc
SET venta_credito_sucursal_id = x.sucursal_id
FROM (
    SELECT vcc.id, vcc.venta_credito_id, min(vcc.sucursal_id) AS sucursal_id
    FROM financiero.venta_credito_cuota vcc
    GROUP BY vcc.id, vcc.venta_credito_id
    HAVING count(*) = 1
) x
WHERE mc.venta_credito_sucursal_id IS NULL
  AND mc.venta_credito_cuota_id = x.id
  AND mc.venta_credito_id = x.venta_credito_id;

UPDATE financiero.movimiento_cliente mc
SET venta_credito_sucursal_id = x.sucursal_id
FROM (
    SELECT vc.id, min(vc.sucursal_id) AS sucursal_id
    FROM financiero.venta_credito vc
    GROUP BY vc.id
    HAVING count(*) = 1
) x
WHERE mc.venta_credito_sucursal_id IS NULL
  AND mc.venta_credito_cuota_id IS NULL
  AND mc.venta_credito_id = x.id;

CREATE INDEX IF NOT EXISTS ix_movimiento_cliente_venta_credito
    ON financiero.movimiento_cliente (venta_credito_id, venta_credito_sucursal_id);
