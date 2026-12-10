-- =====================================================================
-- venta_item.combo_id: de que combo salio cada item (lista de ventas agrupada)
-- =====================================================================
-- NULL = item suelto. combo_cantidad: cuantos combos de ese tipo tiene la venta (el conteo de
-- canastas vendidas no depende de la receta, que puede cambiar).
-- Lo escribe el filial cuando el PDV carga un combo por su codigo.
-- Ver docs/manuales-implementacion/productos/PLAN-COMBOS.md, «Fase 3».
--
-- ORDEN DE DESPLIEGUE --- ⚠️ ESTE CENTRAL VA ANTES QUE EL ESPEJO DEL FILIAL (V125.1)
--
-- venta_item sube de la filial al central (filial<N>_pub, sin lista de columnas): la filial que
-- tenga la columna la publica, y un central sin ella deja la suscripcion en crash-loop
-- ("missing replicated column"). Mismo caso que V260.5.
--
-- SIN FK: combo baja del central y venta_item sube del filial; una FK frenaria la replica.
-- =====================================================================
ALTER TABLE operaciones.venta_item ADD COLUMN IF NOT EXISTS combo_id BIGINT;
ALTER TABLE operaciones.venta_item ADD COLUMN IF NOT EXISTS combo_cantidad INTEGER;

COMMENT ON COLUMN operaciones.venta_item.combo_id IS
    'Combo (productos.combo) con el que el PDV cargo este item. NULL = item suelto. Sin FK.';
COMMENT ON COLUMN operaciones.venta_item.combo_cantidad IS
    'Cuantos combos cargo el PDV en esta venta (igual en cada linea del combo). Cuenta canastas aunque la receta cambie.';
