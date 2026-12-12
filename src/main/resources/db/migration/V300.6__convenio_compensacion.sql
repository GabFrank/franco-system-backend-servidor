-- Red de convenios (#746), entrega F2c: compensación bilateral de saldos cruzados. Cancela lo que dos empresas se
-- deben entre sí sin mover caja ni banco. Solo agrega tablas en el esquema convenio. Inactivo con
-- convenio.red.enabled=false. Vuelta atrás: docs/convenios-f2c/rollback-V300.6.sql (con guarda).

-- Una compensación. Cada empresa guarda su copia con el mismo uuid. La propone una (PROPONENTE) y la decide la otra
-- (ARBITRA); en una anulación cruzada decide siempre la árbitra.
CREATE TABLE IF NOT EXISTS convenio.compensacion (
    id                bigserial PRIMARY KEY,
    uuid              uuid NOT NULL UNIQUE,
    empresa_par_id    bigint NOT NULL REFERENCES convenio.empresa_par (id),
    rol_propio        varchar(10) NOT NULL CHECK (rol_propio IN ('PROPONENTE', 'ARBITRA')),
    moneda_iso        varchar(3)  NULL,
    monto             numeric(18,2) NULL,
    estado            varchar(20) NOT NULL CHECK (estado IN ('PROPUESTO', 'RETIRO_PENDIENTE', 'CONFIRMADO', 'APLICADO',
                          'RECHAZADO', 'RETIRADO', 'DESCUADRE', 'ANULACION_PENDIENTE', 'ANULADO')),
    -- Estado al que vuelve si la otra empresa rechaza la anulación.
    estado_previo     varchar(20) NULL,
    -- Pedido de anulación de la árbitra recibido por la proponente mientras esperaba la respuesta al suyo.
    anulacion_par_pendiente boolean NOT NULL DEFAULT false,
    hash_sha256       char(64) NOT NULL,
    -- Lápida: retiro de una propuesta que esta base nunca guardó (sin ítems ni efectos).
    lapida            boolean NOT NULL DEFAULT false,
    error_aplicacion  varchar(500) NULL,
    aplicado_en       timestamp NULL,
    revertido_en      timestamp NULL,
    motivo            varchar(500) NULL,
    vence_en          timestamp NULL,
    avisado_en        timestamp NULL,
    usuario_id        bigint NULL,
    version           bigint NOT NULL DEFAULT 0,
    creado_en         timestamp NOT NULL DEFAULT now(),
    actualizado_en    timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_compensacion_estado ON convenio.compensacion (estado, vence_en);

-- Una deuda que entra en la compensación, con lo que se asentó en ESTA empresa para poder revertir exactamente eso.
CREATE TABLE IF NOT EXISTS convenio.compensacion_item (
    id                     bigserial PRIMARY KEY,
    compensacion_id        bigint NOT NULL REFERENCES convenio.compensacion (id),
    deuda_id               bigint NOT NULL REFERENCES convenio.deuda_empresa (id),
    monto                  numeric(18,2) NOT NULL CHECK (monto > 0),
    reserva_activa         boolean NOT NULL DEFAULT true,
    -- Acreedora: el PAGO en la cuenta del cliente-empresa y su importe exacto en Gs.
    movimiento_cliente_id  bigint NULL,
    monto_gs_asentado      numeric(18,2) NULL,
    -- Deudora: lo sumado a monto_pagado de la SolicitudPago y su estado anterior.
    solicitud_pago_id      bigint NULL,
    monto_pagado_aplicado  numeric(18,2) NULL,
    estado_sp_previo       varchar(20) NULL,
    aplicado_en            timestamp NULL,
    revertido_en           timestamp NULL,
    UNIQUE (compensacion_id, deuda_id)
);
-- Una deuda reservada por una sola compensación a la vez.
CREATE UNIQUE INDEX IF NOT EXISTS ux_compensacion_item_reserva ON convenio.compensacion_item (deuda_id) WHERE reserva_activa;
CREATE INDEX IF NOT EXISTS ix_compensacion_item_deuda ON convenio.compensacion_item (deuda_id);

CREATE TABLE IF NOT EXISTS convenio.compensacion_evento (
    id               bigserial PRIMARY KEY,
    compensacion_id  bigint NOT NULL REFERENCES convenio.compensacion (id),
    estado_desde     varchar(20) NULL,
    estado_hasta     varchar(20) NULL,
    origen           varchar(10) NOT NULL,
    detalle          varchar(500) NULL,
    mensaje_uuid     uuid NULL,
    usuario_id       bigint NULL,
    creado_en        timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_compensacion_evento ON convenio.compensacion_evento (compensacion_id);
