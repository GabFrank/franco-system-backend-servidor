-- Notificaciones push por cargo (con rol opcional).
--
-- Cada fila dice: a quien tenga este cargo en su legajo (y, si role_id no es
-- nulo, ademas ese rol) le llega este tipo de aviso. Un tipo con al menos una
-- fila sale solo a esa gente y se envia aunque este suspendido en
-- notificacion_tipo_estado.
--
-- Central-only: el envio de notificaciones lo hace el central, asi que la
-- tabla no se registra en replication_table ni en ninguna publicacion.

CREATE TABLE IF NOT EXISTS configuraciones.notificacion_cargo (
    id bigserial NOT NULL,
    cargo_id int8 NOT NULL,
    tipo_notificacion varchar(100) NOT NULL,
    role_id int8 NULL,
    creado_en timestamp DEFAULT now(),
    usuario_id int8 NULL,
    CONSTRAINT notificacion_cargo_pk PRIMARY KEY (id),
    CONSTRAINT fk_notificacion_cargo_cargo FOREIGN KEY (cargo_id)
        REFERENCES empresarial.cargo(id) ON DELETE CASCADE,
    CONSTRAINT fk_notificacion_cargo_role FOREIGN KEY (role_id)
        REFERENCES personas.role(id),
    CONSTRAINT fk_notificacion_cargo_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario(id)
);

-- El rol nulo cuenta como un valor: (cargo, tipo, sin rol) no se repite.
CREATE UNIQUE INDEX IF NOT EXISTS uk_notificacion_cargo
    ON configuraciones.notificacion_cargo (cargo_id, tipo_notificacion, COALESCE(role_id, 0));

CREATE INDEX IF NOT EXISTS idx_notificacion_cargo_tipo
    ON configuraciones.notificacion_cargo (tipo_notificacion);
