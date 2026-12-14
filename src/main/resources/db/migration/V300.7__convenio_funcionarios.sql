-- Red de convenios entre empresas (#746), entrega F3 «Alta y baja automática de funcionarios».
-- Solo agrega tablas y columnas en el esquema `convenio`: no toca tablas existentes de otros esquemas.
-- Todo inactivo con convenio.red.enabled=false. Vuelta atrás: docs/convenios/rollback-V300.7.sql
-- (exige correr antes convenioVinculosRestaurarTodos en cada empresa par).

-- EMPLEADORA: qué funcionarios pueden viajar a qué empresa par.
--   COMPLETA  = formulario de adhesión firmado por el funcionario (altas y bajas).
--   SOLO_BAJA = vínculo ya existente confirmado por las dos administraciones en la fase 0 (solo bajas y estado).
CREATE TABLE IF NOT EXISTS convenio.adhesion (
    id                bigserial PRIMARY KEY,
    funcionario_id    bigint NOT NULL REFERENCES personas.funcionario (id),
    empresa_par_id    bigint NOT NULL REFERENCES convenio.empresa_par (id),
    tipo              varchar(10) NOT NULL CHECK (tipo IN ('COMPLETA', 'SOLO_BAJA')),
    activo            boolean NOT NULL DEFAULT true,
    constancia        varchar(120) NOT NULL,
    consentimiento_en timestamp NOT NULL DEFAULT now(),
    registrado_por    bigint NULL,
    baja_en           timestamp NULL,
    CONSTRAINT uq_adhesion UNIQUE (funcionario_id, empresa_par_id)
);

-- EMPLEADORA: versión monotónica por funcionario; cada evento (y cada reenvío) lleva una versión mayor.
CREATE TABLE IF NOT EXISTS convenio.funcionario_version (
    funcionario_id  bigint PRIMARY KEY,
    version         bigint NOT NULL DEFAULT 0
);

-- ACREEDORA: dónde cuelga a los conveniados de cada empleadora y con qué límite inicial.
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS grupo_convenio_id bigint NULL REFERENCES personas.grupo_convenio (id);
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS limite_credito_alta numeric(18,2) NULL;

-- ACREEDORA: el vínculo (version ya existe desde V300.3: última versión aplicada).
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS fecha_baja timestamp NULL;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS nombre_remoto varchar(160) NULL;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS limite_convenio numeric(18,2) NULL;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS creado_por_f3 boolean NOT NULL DEFAULT false;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS requiere_revision boolean NOT NULL DEFAULT false;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS motivo_revision varchar(200) NULL;
CREATE UNIQUE INDEX IF NOT EXISTS ux_vinculo_doc_vigente ON convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico)
    WHERE estado IN ('ACTIVO', 'SUSPENDIDO');

-- ACREEDORA: estado del cliente antes de que la red lo tocara (uno por cliente, aunque tenga varios vínculos).
--   credito_propio = la parte del crédito que no viene de ningún convenio de la red.
--   snapshot       = tipo, crédito, activo y grupos de convenio previos, para restaurar.
CREATE TABLE IF NOT EXISTS convenio.cliente_previo (
    cliente_id      bigint PRIMARY KEY REFERENCES personas.cliente (id),
    credito_propio  numeric(18,2) NOT NULL DEFAULT 0,
    snapshot        jsonb NULL,
    creado_por_f3   boolean NOT NULL DEFAULT false,
    tomado_en       timestamp NOT NULL DEFAULT now(),
    restaurado_en   timestamp NULL
);
