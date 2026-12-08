-- Red de convenios (#746), entrega F2a «Cuenta entre empresas»: documento de deuda acordado entre dos empresas.
-- Solo agrega tablas en el esquema convenio. Inactivo con convenio.red.enabled=false.
-- Vuelta atrás: docs/convenios/rollback-V300.4.sql (solo si no hay deudas CONFIRMADO ni APLICADO).

-- Una deuda entre ESTA empresa y una empresa par. Cada empresa guarda su copia con el mismo uuid.
CREATE TABLE IF NOT EXISTS convenio.deuda_empresa (
    id                    bigserial PRIMARY KEY,
    uuid                  uuid NOT NULL UNIQUE,
    empresa_par_id        bigint NOT NULL REFERENCES convenio.empresa_par (id),
    rol_propio            varchar(10) NOT NULL CHECK (rol_propio IN ('ACREEDORA', 'DEUDORA')),
    ruc_acreedora         varchar(20) NOT NULL,
    ruc_deudora           varchar(20) NOT NULL,
    tipo                  varchar(15) NOT NULL CHECK (tipo IN ('SALDO_INICIAL', 'PRESTAMO', 'CONVENIO')),
    moneda_iso            varchar(3)  NOT NULL,
    monto                 numeric(18,2) NOT NULL CHECK (monto > 0),
    fecha_documento       date NOT NULL,
    fecha_vencimiento     date NULL,
    cuotas                integer NULL CHECK (cuotas IS NULL OR cuotas > 0),
    interes               numeric(9,4) NULL,
    concepto              varchar(300) NOT NULL,
    estado                varchar(20) NOT NULL CHECK (estado IN ('PROPUESTO', 'ANULACION_PENDIENTE', 'CONFIRMADO',
                              'APLICADO', 'RECHAZADO', 'ANULADO', 'DESCUADRE')),
    propuesto_por         varchar(6) NOT NULL CHECK (propuesto_por IN ('PROPIO', 'PAR')),
    hash_sha256           char(64) NOT NULL,
    version               bigint NOT NULL DEFAULT 0,
    error_aplicacion      varchar(500) NULL,
    movimiento_cliente_id bigint NULL,
    solicitud_pago_id     bigint NULL,
    cotizacion_aplicada   numeric(18,4) NULL,
    usuario_id            bigint NULL,
    creado_en             timestamp NOT NULL DEFAULT now(),
    actualizado_en        timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_deuda_empresa_par_estado ON convenio.deuda_empresa (empresa_par_id, estado);

-- Historial de cada cambio de estado (local o pedido por la empresa par).
CREATE TABLE IF NOT EXISTS convenio.deuda_evento (
    id            bigserial PRIMARY KEY,
    deuda_id      bigint NOT NULL REFERENCES convenio.deuda_empresa (id),
    estado_desde  varchar(20) NULL,
    estado_hasta  varchar(20) NOT NULL,
    origen        varchar(5)  NOT NULL CHECK (origen IN ('LOCAL', 'PAR')),
    detalle       varchar(500) NULL,
    mensaje_uuid  uuid NULL,
    usuario_id    bigint NULL,
    fecha         timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_deuda_evento_deuda ON convenio.deuda_evento (deuda_id);
