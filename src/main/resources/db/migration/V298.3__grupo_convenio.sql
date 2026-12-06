-- =====================================================================
-- Grupos de convenio para clientes (#735)
-- =====================================================================
-- QUE PROBLEMA RESUELVE
--
-- Registrar a que grupo de convenio pertenece cada cliente (Bodega, Restaurante, Farmacia...), con
-- reglas compartidas (tope de descuento y limite de credito) que rigen cuando el cliente no tiene las
-- suyas, y cobrar las ventas a credito por grupo. Un cliente puede estar en varios grupos y tiene uno
-- solo principal: el que aplica las reglas. Diseno: docs/superpowers/specs/2026-12-05-grupos-convenio-design.md
--
-- ORDEN DE DESPLIEGUE --- ⚠️ EL ESPEJO DE LA FILIAL (V123.3) VA ANTES, EN CADA FILIAL
--
-- Las dos tablas son MAIN_TO_ALL y entran a central_pub en esta misma migracion. Una filial SIN las
-- tablas corta TODA su replicacion entrante apenas llega la primera fila ("logical replication target
-- relation does not exist").
--
-- REFRESH DE LAS SUSCRIPCIONES (no va aca): ALTER SUBSCRIPTION ... REFRESH PUBLICATION no corre dentro
-- de una transaccion; lo hace replication.sync o se hace a mano. copy_data=false: no se carga ningun
-- grupo hasta verificar srsubstate='r' en todas las filiales.
--
-- ESTE ES EL LADO PUBLISHER: las restricciones viven aca; el espejo de la filial no las tiene.
-- =====================================================================
SET LOCAL lock_timeout = '5s';

CREATE TABLE IF NOT EXISTS personas.grupo_convenio (
    id                        BIGSERIAL PRIMARY KEY,
    nombre                    VARCHAR       NOT NULL,
    descripcion               VARCHAR,
    descuento_tope_porcentaje NUMERIC(5, 2),
    limite_credito            NUMERIC(18, 2),
    activo                    BOOLEAN       NOT NULL DEFAULT TRUE,
    usuario_id                BIGINT,
    creado_en                 TIMESTAMP     DEFAULT NOW(),
    CONSTRAINT fk_grupo_convenio_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario (id) ON DELETE SET NULL,
    CONSTRAINT ck_grupo_convenio_tope CHECK (descuento_tope_porcentaje IS NULL
        OR (descuento_tope_porcentaje > 0 AND descuento_tope_porcentaje <= 100)),
    CONSTRAINT ck_grupo_convenio_limite CHECK (limite_credito IS NULL OR limite_credito > 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_grupo_convenio_nombre
    ON personas.grupo_convenio (upper(trim(nombre)));

CREATE TABLE IF NOT EXISTS personas.cliente_grupo_convenio (
    id                BIGSERIAL PRIMARY KEY,
    cliente_id        BIGINT    NOT NULL,
    grupo_convenio_id BIGINT    NOT NULL,
    principal         BOOLEAN   NOT NULL DEFAULT FALSE,
    usuario_id        BIGINT,
    creado_en         TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_cliente_grupo_convenio_cliente FOREIGN KEY (cliente_id)
        REFERENCES personas.cliente (id),
    CONSTRAINT fk_cliente_grupo_convenio_grupo FOREIGN KEY (grupo_convenio_id)
        REFERENCES personas.grupo_convenio (id) ON DELETE CASCADE,
    CONSTRAINT fk_cliente_grupo_convenio_usuario FOREIGN KEY (usuario_id)
        REFERENCES personas.usuario (id) ON DELETE SET NULL,
    CONSTRAINT uq_cliente_grupo_convenio UNIQUE (cliente_id, grupo_convenio_id)
);

-- Un solo principal por cliente.
CREATE UNIQUE INDEX IF NOT EXISTS uq_cliente_grupo_convenio_principal
    ON personas.cliente_grupo_convenio (cliente_id) WHERE principal;

CREATE INDEX IF NOT EXISTS idx_cliente_grupo_convenio_grupo
    ON personas.cliente_grupo_convenio (grupo_convenio_id);

COMMENT ON TABLE personas.grupo_convenio IS
    'Grupos de convenio (#735). Tope y limite NULL = el grupo no tiene esa regla. MAIN_TO_ALL: la filial aplica el tope del grupo principal.';
COMMENT ON TABLE personas.cliente_grupo_convenio IS
    'Pertenencia cliente-grupo de convenio (#735); un solo principal por cliente. MAIN_TO_ALL.';

INSERT INTO configuraciones.replication_table
    (table_name, direction, description, enabled, replicate_central_to_branch_with_filter, creado_en)
VALUES
    ('personas.grupo_convenio', 'MAIN_TO_ALL', 'Grupos de convenio', true, false, NOW()),
    ('personas.cliente_grupo_convenio', 'MAIN_TO_ALL', 'Grupos de convenio de cada cliente', true, false, NOW())
ON CONFLICT (table_name) DO NOTHING;

DO $$
DECLARE
    t TEXT;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'central_pub') THEN
        RAISE NOTICE 'No existe central_pub - se omite (replicacion no configurada en esta base)';
        RETURN;
    END IF;
    FOREACH t IN ARRAY ARRAY['grupo_convenio', 'cliente_grupo_convenio'] LOOP
        IF EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'central_pub' AND schemaname = 'personas' AND tablename = t
        ) THEN
            RAISE NOTICE 'personas.% ya esta en central_pub', t;
        ELSE
            EXECUTE format('ALTER PUBLICATION central_pub ADD TABLE personas.%I', t);
            RAISE NOTICE 'Agregada personas.% a central_pub', t;
        END IF;
    END LOOP;
END $$;

-- Roles (no se otorgan a nadie): gestionar los grupos y cobrar por grupo.
INSERT INTO personas.role (nombre, creado_en)
SELECT 'GRUPOS CONVENIO', now()
WHERE NOT EXISTS (SELECT 1 FROM personas.role pr WHERE upper(trim(pr.nombre)) = 'GRUPOS CONVENIO');

INSERT INTO personas.role (nombre, creado_en)
SELECT 'COBRAR CONVENIO', now()
WHERE NOT EXISTS (SELECT 1 FROM personas.role pr WHERE upper(trim(pr.nombre)) = 'COBRAR CONVENIO');
