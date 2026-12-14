-- Red de convenios entre empresas (#746), entrega F4 v2 «venta por venta» (reemplaza al cierre por lote del #759).
-- Solo agrega tablas y columnas en el esquema `convenio`: no toca tablas existentes de otros esquemas.
-- Todo inactivo con convenio.red.enabled=false. Vuelta atrás: docs/convenios/rollback-V300.8.sql.

-- Configuración por empresa par (NULL = valor por defecto).
--   liquida_en_sistema la empleadora genera los descuentos en su liquidación de FRC (false: descuento manual + reporte).
--   inicio_red         primera fecha cuyas ventas viajan por la red; las anteriores siguen en el circuito manual.
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS liquida_en_sistema boolean NULL;
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS inicio_red date NULL;

-- Límite que fija la empleadora para este vínculo (LIMITE_ASIGNADO). NULL: limite_credito_alta del par (F3).
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS limite_asignado numeric(18,0) NULL;
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS limite_vigente_desde date NULL;

-- Una venta a crédito de un funcionario vinculado. Cada empresa guarda su copia con el mismo uuid.
--   VENDEDORA:  venta_credito_id/sucursal_id son propios; el período lo fija esta copia al emitir (único dueño).
--   EMPLEADORA: copia recibida; vinculo_id NULL mientras está PENDIENTE_VINCULO.
CREATE TABLE IF NOT EXISTS convenio.venta_red (
    id                     bigserial PRIMARY KEY,
    uuid                   uuid NOT NULL,
    rol                    varchar(10) NOT NULL CHECK (rol IN ('VENDEDORA', 'EMPLEADORA')),
    empresa_par_id         bigint NOT NULL REFERENCES convenio.empresa_par (id),
    vinculo_id             bigint NULL,
    funcionario_id         bigint NULL,
    venta_credito_id       bigint NULL,
    sucursal_id            bigint NULL,
    id_remoto_funcionario  varchar(60) NULL,
    tipo_doc               varchar(10) NULL,
    documento              varchar(30) NULL,
    nombre                 varchar(160) NULL,
    venta_id_origen        varchar(60) NULL,
    numero_comprobante     varchar(60) NULL,
    fecha                  timestamptz NOT NULL,
    periodo                varchar(7) NOT NULL,
    fuera_termino          boolean NOT NULL DEFAULT false,
    moneda_iso             varchar(3) NOT NULL DEFAULT 'PYG',
    monto_original         numeric(18,0) NOT NULL,
    monto                  numeric(18,0) NOT NULL,
    version                int NOT NULL DEFAULT 1,
    -- Cambios propios de la empleadora (reclamos, no descontar); version es la de la vendedora (monto, anulación, rechazo).
    version_empleadora     int NOT NULL DEFAULT 0,
    estado                 varchar(18) NOT NULL CHECK (estado IN ('VIGENTE', 'EN_RECLAMO', 'NO_DESCONTAR', 'ANULADA',
                               'PENDIENTE_VINCULO')),
    -- Estado al que vuelve si se retira/rechaza un reclamo (VIGENTE o PENDIENTE_VINCULO).
    estado_previo          varchar(18) NULL,
    motivo                 varchar(30) NULL,
    nota                   varchar(500) NULL,
    evidencia              varchar(500) NULL,
    detalle                jsonb NULL,
    hash_sha256            char(64) NOT NULL,
    -- Cierre en que entró (período) y con qué monto: un cambio posterior va como ajuste al cierre siguiente.
    cierre_periodo         varchar(7) NULL,
    monto_cerrado          numeric(18,0) NULL,
    usuario_id             bigint NULL,
    creado_en              timestamp NOT NULL DEFAULT now(),
    actualizado_en         timestamp NOT NULL DEFAULT now(),
    CONSTRAINT uq_venta_red UNIQUE (uuid, rol)
);
CREATE INDEX IF NOT EXISTS ix_venta_red_par_periodo ON convenio.venta_red (empresa_par_id, rol, periodo);
CREATE INDEX IF NOT EXISTS ix_venta_red_funcionario ON convenio.venta_red (funcionario_id) WHERE funcionario_id IS NOT NULL;
-- Una venta a crédito propia se emite una sola vez.
CREATE UNIQUE INDEX IF NOT EXISTS ux_venta_red_venta_credito ON convenio.venta_red (venta_credito_id, sucursal_id)
    WHERE rol = 'VENDEDORA';

-- Historial de cada venta (quién, cuándo, qué).
CREATE TABLE IF NOT EXISTS convenio.venta_red_evento (
    id            bigserial PRIMARY KEY,
    venta_red_id  bigint NOT NULL REFERENCES convenio.venta_red (id),
    estado_desde  varchar(18) NULL,
    estado_hasta  varchar(18) NOT NULL,
    version       int NOT NULL,
    origen        varchar(5) NOT NULL CHECK (origen IN ('LOCAL', 'PAR')),
    detalle       varchar(500) NULL,
    usuario_id    bigint NULL,
    fecha         timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_venta_red_evento ON convenio.venta_red_evento (venta_red_id);

-- Lo descontado de cada venta en una liquidación (el anexo). En la vendedora es la copia recibida por DESCUENTO_APLICADO.
-- vigente=false cuando se revierte (borrador rearmado o liquidación anulada).
CREATE TABLE IF NOT EXISTS convenio.venta_red_descuento (
    id                       bigserial PRIMARY KEY,
    uuid                     uuid NOT NULL,
    rol                      varchar(10) NOT NULL CHECK (rol IN ('VENDEDORA', 'EMPLEADORA')),
    venta_red_id             bigint NOT NULL REFERENCES convenio.venta_red (id),
    periodo                  varchar(7) NOT NULL,
    monto_descontado         numeric(18,0) NOT NULL,
    remanente                numeric(18,0) NOT NULL,
    descontado_al_funcionario boolean NOT NULL DEFAULT true,
    reintegro                boolean NOT NULL DEFAULT false,
    liquidacion_tipo         varchar(7) NULL CHECK (liquidacion_tipo IS NULL OR liquidacion_tipo IN ('MENSUAL', 'FINAL', 'MANUAL')),
    liquidacion_id           bigint NULL,
    liquidacion_item_id      bigint NULL,
    vigente                  boolean NOT NULL DEFAULT true,
    creado_en                timestamp NOT NULL DEFAULT now(),
    revertido_en             timestamp NULL,
    CONSTRAINT uq_venta_red_descuento UNIQUE (uuid, rol)
);
CREATE INDEX IF NOT EXISTS ix_venta_red_descuento_venta ON convenio.venta_red_descuento (venta_red_id) WHERE vigente;
CREATE INDEX IF NOT EXISTS ix_venta_red_descuento_liq ON convenio.venta_red_descuento (liquidacion_tipo, liquidacion_id) WHERE vigente;

-- Ajuste de una venta ya descontada que se anuló o se corrigió a la baja: va al cierre siguiente (negativo) y, en la
-- empleadora, como reintegro HABER en la liquidación siguiente.
CREATE TABLE IF NOT EXISTS convenio.venta_red_ajuste (
    id             bigserial PRIMARY KEY,
    uuid           uuid NOT NULL,
    rol            varchar(10) NOT NULL CHECK (rol IN ('VENDEDORA', 'EMPLEADORA')),
    venta_red_id   bigint NOT NULL REFERENCES convenio.venta_red (id),
    periodo        varchar(7) NULL,
    monto          numeric(18,0) NOT NULL,
    motivo         varchar(300) NULL,
    -- Cierre (vendedora) o liquidación (empleadora, reintegro HABER) que ya lo tomó.
    cierre_periodo varchar(7) NULL,
    liquidacion_tipo varchar(10) NULL,
    liquidacion_id bigint NULL,
    creado_en      timestamp NOT NULL DEFAULT now(),
    CONSTRAINT uq_venta_red_ajuste UNIQUE (uuid, rol)
);

-- Cierre de un período por par: la vendedora lo emite; la empleadora lo compara con su copia.
CREATE TABLE IF NOT EXISTS convenio.cierre_periodo (
    id              bigserial PRIMARY KEY,
    uuid            uuid NOT NULL,
    rol             varchar(10) NOT NULL CHECK (rol IN ('VENDEDORA', 'EMPLEADORA')),
    empresa_par_id  bigint NOT NULL REFERENCES convenio.empresa_par (id),
    periodo         varchar(7) NOT NULL,
    version         int NOT NULL DEFAULT 1,
    total           numeric(18,0) NOT NULL,
    hash_sha256     char(64) NOT NULL,
    estado          varchar(10) NOT NULL CHECK (estado IN ('PROPUESTO', 'CONFIRMADO', 'DESCUADRE')),
    detalle_descuadre text NULL,
    -- Vendedora: cambió una venta del cierre antes de confirmarse; el scheduler lo reemite con version+1.
    reemitir        boolean NOT NULL DEFAULT false,
    deuda_uuid      uuid NULL,
    -- Saldo negativo de un cierre anterior confirmado (a favor de la empleadora) que se descuenta en este.
    saldo_anterior  numeric(18,0) NOT NULL DEFAULT 0,
    cierre_anterior_uuid uuid NULL,
    -- Cierre negativo: período del cierre que lo absorbió, o la deuda con que el responsable lo canceló a mano.
    arrastrado_en   varchar(7) NULL,
    saldo_cancelado_deuda uuid NULL,
    creado_en       timestamp NOT NULL DEFAULT now(),
    actualizado_en  timestamp NOT NULL DEFAULT now(),
    CONSTRAINT uq_cierre_periodo UNIQUE (empresa_par_id, rol, periodo)
);

-- Períodos ya cerrados por la vendedora: ninguna venta nueva cae en ellos (fuera de término → primer mes abierto).
CREATE TABLE IF NOT EXISTS convenio.periodo_cerrado (
    empresa_par_id  bigint NOT NULL REFERENCES convenio.empresa_par (id),
    periodo         varchar(7) NOT NULL,
    cerrado_en      timestamp NOT NULL DEFAULT now(),
    PRIMARY KEY (empresa_par_id, periodo)
);

-- EMPLEADORA: límite que le asignó a cada funcionario propio en cada empresa par (LIMITE_ASIGNADO). La suma por
-- funcionario no pasa de lo descontable del sueldo (se valida al asignar).
CREATE TABLE IF NOT EXISTS convenio.limite_empleadora (
    funcionario_id  bigint NOT NULL REFERENCES personas.funcionario (id),
    empresa_par_id  bigint NOT NULL REFERENCES convenio.empresa_par (id),
    limite          numeric(18,0) NOT NULL CHECK (limite >= 0),
    usuario_id      bigint NULL,
    actualizado_en  timestamp NOT NULL DEFAULT now(),
    PRIMARY KEY (funcionario_id, empresa_par_id)
);
