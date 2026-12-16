-- Aprobada por el sistema el día 1 (no por una persona): es la que exige la marca «Revisado» para pagarse.
-- Las aprobadas a mano siguen como hoy, así desplegar el servidor antes que el desktop no traba ningún pago.
-- rrhh.liquidacion_sueldo no se publica a las filiales (t_central publica 2 tablas, ninguna de rrhh).
ALTER TABLE rrhh.liquidacion_sueldo ADD COLUMN IF NOT EXISTS aprobacion_automatica boolean NOT NULL DEFAULT false;
