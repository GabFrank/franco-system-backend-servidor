-- Red de convenios entre empresas (#746), entrega F1 «Base».
-- Solo crea el esquema nuevo `convenio`: no toca tablas existentes. Todo queda inactivo con
-- convenio.red.enabled=false (por defecto). Vuelta atrás: docs/convenios/rollback-V300.3.sql.
CREATE SCHEMA IF NOT EXISTS convenio;

-- Otra empresa de la red (Bodega, Farmacia, Don Franco). url_api siempre https.
CREATE TABLE IF NOT EXISTS convenio.empresa_par (
    id              bigserial PRIMARY KEY,
    nombre          varchar(120) NOT NULL,
    ruc             varchar(20)  NOT NULL UNIQUE,
    url_api         varchar(300) NOT NULL,
    rol             varchar(20)  NOT NULL CHECK (rol IN ('EMPLEADORA', 'ACREEDORA', 'AMBAS')),
    cliente_id      bigint NULL,
    proveedor_id    bigint NULL,
    activo          boolean NOT NULL DEFAULT true,
    creado_en       timestamp NOT NULL DEFAULT now()
);

-- Cómo figura una persona de la otra empresa acá (funcionario de allá, cliente de acá).
CREATE TABLE IF NOT EXISTS convenio.vinculo (
    id                  bigserial PRIMARY KEY,
    empresa_par_id      bigint NOT NULL REFERENCES convenio.empresa_par (id),
    tipo_doc            varchar(10)  NOT NULL CHECK (tipo_doc IN ('CI', 'RUC', 'OTRO')),
    documento_canonico  varchar(30)  NOT NULL,
    id_remoto           varchar(60)  NOT NULL,
    cliente_id          bigint NULL,
    estado              varchar(15)  NOT NULL DEFAULT 'A_REVISAR'
                        CHECK (estado IN ('ACTIVO', 'SUSPENDIDO', 'BAJA', 'A_REVISAR')),
    version             bigint NOT NULL DEFAULT 0,
    actualizado_en      timestamp NOT NULL DEFAULT now(),
    CONSTRAINT uq_vinculo_remoto UNIQUE (empresa_par_id, id_remoto)
);
CREATE INDEX IF NOT EXISTS ix_vinculo_documento ON convenio.vinculo (empresa_par_id, tipo_doc, documento_canonico);

-- Claves técnicas que ESTA instancia emitió para que una empresa par la llame. Solo el hash.
CREATE TABLE IF NOT EXISTS convenio.token_tecnico (
    id              bigserial PRIMARY KEY,
    empresa_par_id  bigint NOT NULL REFERENCES convenio.empresa_par (id),
    hash_sha256     char(64) NOT NULL UNIQUE,
    prefijo         varchar(8) NOT NULL,
    creado_en       timestamp NOT NULL DEFAULT now(),
    creado_por      varchar(80) NULL,
    revocado_en     timestamp NULL,
    ultimo_uso      timestamp NULL
);

CREATE TABLE IF NOT EXISTS convenio.auditoria_llamada (
    id              bigserial PRIMARY KEY,
    empresa_par_id  bigint NULL,
    token_id        bigint NULL,
    operacion       varchar(120) NOT NULL,
    ok              boolean NOT NULL,
    error           varchar(300) NULL,
    ip              varchar(60) NULL,
    creado_en       timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_auditoria_llamada_fecha ON convenio.auditoria_llamada (creado_en);

-- Cola de salida hacia las empresas par: se escribe en la misma transacción que el cambio.
CREATE TABLE IF NOT EXISTS convenio.bandeja_salida (
    id               bigserial PRIMARY KEY,
    uuid             uuid NOT NULL UNIQUE,
    empresa_par_id   bigint NOT NULL REFERENCES convenio.empresa_par (id),
    tipo             varchar(60) NOT NULL,
    payload          jsonb NOT NULL,
    estado           varchar(12) NOT NULL DEFAULT 'PENDIENTE'
                     CHECK (estado IN ('PENDIENTE', 'ENVIANDO', 'ENVIADO', 'ERROR', 'DESCARTADO')),
    intentos         int NOT NULL DEFAULT 0,
    proximo_intento  timestamp NOT NULL DEFAULT now(),
    reclamado_hasta  timestamp NULL,
    ultimo_error     varchar(500) NULL,
    creado_en        timestamp NOT NULL DEFAULT now(),
    enviado_en       timestamp NULL
);
CREATE INDEX IF NOT EXISTS ix_bandeja_salida_pendiente ON convenio.bandeja_salida (estado, proximo_intento);

-- Lo que esta instancia recibió de una empresa par, por uuid: un reenvío no se aplica dos veces.
CREATE TABLE IF NOT EXISTS convenio.recibido (
    uuid            uuid PRIMARY KEY,
    empresa_par_id  bigint NOT NULL REFERENCES convenio.empresa_par (id),
    tipo            varchar(60) NOT NULL,
    recibido_en     timestamp NOT NULL DEFAULT now()
);
