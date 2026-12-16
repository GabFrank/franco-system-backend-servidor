-- Liquidaciones aprobadas solas el día 1 (decisión de Gabriel, 16/12/2026): el crédito del funcionario vuelve al
-- aprobar y la revisión de RRHH queda como una marca aparte, obligatoria para pagar.
-- Solo columnas NULL: el código anterior las ignora. rrhh.liquidacion_sueldo no se publica a las filiales.
ALTER TABLE rrhh.liquidacion_sueldo ADD COLUMN IF NOT EXISTS revisado_en timestamp NULL;
ALTER TABLE rrhh.liquidacion_sueldo ADD COLUMN IF NOT EXISTS revisado_por_id bigint NULL
    REFERENCES personas.usuario (id);
