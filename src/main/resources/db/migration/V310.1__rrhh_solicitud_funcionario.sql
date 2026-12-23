-- #794 F3: lo que el funcionario pide desde la app y no es vale ni vacacion. No mueve plata.
-- Esquema rrhh: solo del central, no se publica a las filiales. Aditivo.
CREATE TABLE IF NOT EXISTS rrhh.solicitud_funcionario (
    id              BIGSERIAL PRIMARY KEY,
    funcionario_id  BIGINT NOT NULL REFERENCES personas.funcionario(id),
    -- UNIFORME, CONSTANCIA_TRABAJO, PERMISO, CAMBIO_HORARIO, RECLAMO_MARCACION, OTRO
    tipo            VARCHAR(30) NOT NULL,
    detalle         VARCHAR(500) NOT NULL,
    fecha_desde     DATE,
    fecha_hasta     DATE,
    -- PENDIENTE, APROBADA, RECHAZADA
    estado          VARCHAR(20) NOT NULL DEFAULT 'PENDIENTE',
    respuesta       VARCHAR(500),
    resuelto_por_id BIGINT REFERENCES personas.usuario(id),
    resuelto_en     TIMESTAMP,
    creado_en       TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_solicitud_funcionario_funcionario ON rrhh.solicitud_funcionario (funcionario_id, id);
CREATE INDEX IF NOT EXISTS idx_solicitud_funcionario_estado ON rrhh.solicitud_funcionario (estado, id);
