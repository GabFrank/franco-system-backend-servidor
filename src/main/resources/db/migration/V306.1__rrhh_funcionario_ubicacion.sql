-- #794 E1: datos completos para pedir vales desde la app.
-- Esquema rrhh: solo del central, no se publica a las filiales. Todo aditivo.

-- Ubicacion del domicilio. No va en personas.persona ni personas.funcionario porque esas tablas se replican.
CREATE TABLE IF NOT EXISTS rrhh.funcionario_ubicacion (
    id             BIGSERIAL PRIMARY KEY,
    funcionario_id BIGINT NOT NULL UNIQUE REFERENCES personas.funcionario(id),
    url            VARCHAR(2000) NOT NULL,
    -- GPS (en la casa) o MAPA (marcada a mano en la app). La precision solo la trae el GPS.
    origen         VARCHAR(10),
    precision_m    NUMERIC(8,1),
    usuario_id     BIGINT REFERENCES personas.usuario(id),
    actualizado_en TIMESTAMP NOT NULL DEFAULT now()
);

-- Lo que pidio el funcionario. Nulo = el vale no se pidio desde la app.
ALTER TABLE rrhh.vale ADD COLUMN IF NOT EXISTS monto_solicitado NUMERIC(18,2);

-- Apagado al desplegar: ese dia nadie tiene la ubicacion cargada.
INSERT INTO rrhh.configuracion_rrhh (clave, valor, tipo, descripcion) VALUES
    ('VALE_EXIGIR_DATOS', 'false', 'BOOLEAN', 'Pedir un vale por la app exige que el funcionario tenga sus datos completos')
ON CONFLICT (clave) DO NOTHING;
