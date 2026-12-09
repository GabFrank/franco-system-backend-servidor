-- Red de convenios entre empresas (#746), entrega F4 «Cierre mensual por lote».
-- Solo agrega tablas y columnas en el esquema `convenio`: no toca tablas existentes de otros esquemas.
-- Todo inactivo con convenio.red.enabled=false. Vuelta atrás: docs/convenios/rollback-V300.8.sql
-- (apagar el flag del par en las dos empresas y dejar 0 lotes vigentes en las dos antes de correrlo).

-- Configuración del cierre por empresa par (NULL = valor por defecto).
--   dia_corte          1..31; NULL = último día del mes. El corte es exclusivo: 00:00 del día siguiente (Asunción).
--   liquida_en_sistema la empleadora genera los descuentos en su liquidación de FRC (false: solo recibe el reporte).
--   inicio_red         primera fecha cuyas ventas entran en un lote; las anteriores siguen en el circuito manual.
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS dia_corte smallint NULL CHECK (dia_corte IS NULL OR dia_corte BETWEEN 1 AND 31);
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS liquida_en_sistema boolean NULL;
ALTER TABLE convenio.empresa_par ADD COLUMN IF NOT EXISTS inicio_red date NULL;

-- Un lote de consumos de funcionarios de la EMPLEADORA en la ACREEDORA, hasta un corte. Cada empresa guarda su copia
-- con el mismo uuid (rol_propio dice de qué lado está esta copia).
CREATE TABLE IF NOT EXISTS convenio.lote (
    id                     bigserial PRIMARY KEY,
    uuid                   uuid NOT NULL UNIQUE,
    empresa_par_id         bigint NOT NULL REFERENCES convenio.empresa_par (id),
    rol_propio             varchar(10) NOT NULL CHECK (rol_propio IN ('ACREEDORA', 'EMPLEADORA')),
    tipo                   varchar(8)  NOT NULL CHECK (tipo IN ('MENSUAL', 'EGRESO')),
    periodo                varchar(7)  NOT NULL,
    id_remoto_funcionario  varchar(60) NULL,
    inicio                 timestamp NOT NULL,
    corte                  timestamp NOT NULL,
    version                int NOT NULL DEFAULT 1,
    estado                 varchar(20) NOT NULL CHECK (estado IN ('PROPUESTO', 'OBSERVADO', 'CONFIRMADO', 'APLICADO',
                               'ANULACION_PEDIDA', 'ANULADO')),
    total                  numeric(18,0) NOT NULL,
    moneda_iso             varchar(3) NOT NULL DEFAULT 'PYG',
    hash_sha256            char(64) NOT NULL,
    deuda_uuid             uuid NULL,
    arrastre               numeric(18,0) NOT NULL DEFAULT 0,
    forzado_motivo         varchar(300) NULL,
    error_aplicacion       varchar(500) NULL,
    motivo                 varchar(300) NULL,
    usuario_id             bigint NULL,
    creado_en              timestamp NOT NULL DEFAULT now(),
    actualizado_en         timestamp NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_lote_mensual_vigente ON convenio.lote (empresa_par_id, rol_propio, periodo)
    WHERE tipo = 'MENSUAL' AND estado <> 'ANULADO';
CREATE UNIQUE INDEX IF NOT EXISTS ux_lote_egreso_vigente ON convenio.lote (empresa_par_id, rol_propio, id_remoto_funcionario, corte)
    WHERE tipo = 'EGRESO' AND estado <> 'ANULADO';
CREATE INDEX IF NOT EXISTS ix_lote_par_estado ON convenio.lote (empresa_par_id, estado);

-- Renglones del lote. En la acreedora cuota_id/cuota_sucursal_id son cuotas propias; en la empleadora, referencia opaca.
--   CONSUMO   remanente de una cuota a crédito del funcionario.
--   AJUSTE    negativo sobre un ítem de un lote APLICADO anterior (venta cancelada, cobro en POS posterior).
--   ARRASTRE  saldo negativo de un lote anterior que quedó en ≤ 0.
CREATE TABLE IF NOT EXISTS convenio.lote_item (
    id                 bigserial PRIMARY KEY,
    lote_id            bigint NOT NULL REFERENCES convenio.lote (id),
    item_uuid          uuid NOT NULL,
    tipo               varchar(8) NOT NULL CHECK (tipo IN ('CONSUMO', 'AJUSTE', 'ARRASTRE')),
    vinculo_id         bigint NULL,
    id_remoto          varchar(60) NULL,
    funcionario_id     bigint NULL,
    documento          varchar(30) NULL,
    nombre             varchar(160) NULL,
    venta_credito_id   bigint NULL,
    sucursal_id        bigint NULL,
    cuota_id           bigint NULL,
    cuota_sucursal_id  bigint NULL,
    cuota_remota_id    bigint NULL,
    cuota_remota_sucursal_id bigint NULL,
    fecha_venta        timestamp NULL,
    monto              numeric(18,0) NOT NULL,
    ajuste_de_item_uuid uuid NULL,
    estado_previo_venta varchar(20) NULL,
    estado_empleadora  varchar(10) NOT NULL DEFAULT 'PENDIENTE' CHECK (estado_empleadora IN ('PENDIENTE', 'ACEPTADO', 'OBSERVADO')),
    motivo_observacion varchar(300) NULL,
    vigente            boolean NOT NULL DEFAULT true,
    CONSTRAINT uq_lote_item UNIQUE (lote_id, item_uuid)
);
CREATE INDEX IF NOT EXISTS ix_lote_item_lote ON convenio.lote_item (lote_id);
CREATE INDEX IF NOT EXISTS ix_lote_item_funcionario ON convenio.lote_item (funcionario_id) WHERE funcionario_id IS NOT NULL;
-- Una cuota propia entra en un solo lote vigente (solo copias ACREEDORA: la empleadora guarda cuota_id NULL).
CREATE UNIQUE INDEX IF NOT EXISTS ux_lote_item_cuota_vigente ON convenio.lote_item (cuota_id, cuota_sucursal_id)
    WHERE vigente AND tipo = 'CONSUMO' AND cuota_id IS NOT NULL;

-- EMPLEADORA: lo descontado de cada ítem en una liquidación (mensual o final). El remanente del ítem = monto − Σ de
-- liquidaciones no anuladas.
CREATE TABLE IF NOT EXISTS convenio.lote_descuento (
    id                  bigserial PRIMARY KEY,
    lote_item_id        bigint NOT NULL REFERENCES convenio.lote_item (id),
    liquidacion_tipo    varchar(7) NOT NULL CHECK (liquidacion_tipo IN ('MENSUAL', 'FINAL')),
    liquidacion_id      bigint NOT NULL,
    liquidacion_item_id bigint NULL,
    monto               numeric(18,0) NOT NULL,
    anulado             boolean NOT NULL DEFAULT false,
    creado_en           timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_lote_descuento_item ON convenio.lote_descuento (lote_item_id) WHERE NOT anulado;

-- Historial de estados del lote.
CREATE TABLE IF NOT EXISTS convenio.lote_evento (
    id            bigserial PRIMARY KEY,
    lote_id       bigint NOT NULL REFERENCES convenio.lote (id),
    estado_desde  varchar(20) NULL,
    estado_hasta  varchar(20) NOT NULL,
    version       int NOT NULL,
    origen        varchar(5) NOT NULL CHECK (origen IN ('LOCAL', 'PAR')),
    detalle       varchar(500) NULL,
    mensaje_uuid  uuid NULL,
    usuario_id    bigint NULL,
    fecha         timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_lote_evento_lote ON convenio.lote_evento (lote_id);
