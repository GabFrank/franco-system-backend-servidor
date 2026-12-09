-- Red de convenios (#746), entrega F2b: plata de las deudas entre empresas (desembolso del préstamo, pago y
-- devolución). Solo agrega tablas en el esquema convenio. Inactivo con convenio.red.enabled=false.
-- Vuelta atrás: docs/convenios/rollback-V300.5.sql (solo con la tabla vacía).

-- Un movimiento de plata de una deuda. Cada empresa guarda su copia con el mismo uuid. Lo propone la que manda la
-- plata (emisora) y lo concilia la que la recibe (árbitra): la deudora en el desembolso, la acreedora en el pago.
CREATE TABLE IF NOT EXISTS convenio.deuda_movimiento (
    id                    bigserial PRIMARY KEY,
    uuid                  uuid NOT NULL UNIQUE,
    deuda_id              bigint NOT NULL REFERENCES convenio.deuda_empresa (id),
    tipo                  varchar(12) NOT NULL CHECK (tipo IN ('DESEMBOLSO', 'PAGO', 'DEVOLUCION')),
    -- Para una DEVOLUCION: qué movimiento conciliado devuelve.
    devuelve_id           bigint NULL REFERENCES convenio.deuda_movimiento (id),
    lado                  varchar(7)  NOT NULL CHECK (lado IN ('EMISOR', 'ARBITRO')),
    -- Monto en la moneda de la deuda: es lo que suma o resta del saldo de la deuda.
    monto                 numeric(18,2) NOT NULL CHECK (monto > 0),
    -- Lo que efectivamente salió (emisora) y entró (árbitra), en su moneda.
    moneda_salida_iso     varchar(3)  NULL,
    monto_salida          numeric(18,2) NULL,
    cotizacion_salida     numeric(18,4) NULL,
    moneda_entrada_iso    varchar(3)  NULL,
    monto_entrada         numeric(18,2) NULL,
    cotizacion_entrada    numeric(18,4) NULL,
    fuente                varchar(16) NULL CHECK (fuente IS NULL OR fuente IN ('CAJA_MAYOR', 'CUENTA_BANCARIA', 'CHEQUE')),
    -- Ids locales de lo que se asentó en ESTA empresa (caja, banco, pago del motor, cuenta del cliente).
    movimiento_caja_id    bigint NULL,
    movimiento_banco_id   bigint NULL,
    pago_id               bigint NULL,
    movimiento_cliente_id bigint NULL,
    estado                varchar(20) NOT NULL CHECK (estado IN ('INFORMADO', 'CONCILIADO', 'ANULACION_PENDIENTE',
                              'ANULADO', 'DIFERENCIA')),
    diferencia            numeric(18,2) NULL,
    motivo_diferencia     varchar(20) NULL CHECK (motivo_diferencia IS NULL
                              OR motivo_diferencia IN ('COMISION_BANCARIA', 'DIFERENCIA_CAMBIO')),
    hash_sha256           char(64) NOT NULL,
    vence_en              timestamp NULL,
    avisado_en            timestamp NULL,
    detalle               varchar(500) NULL,
    usuario_id            bigint NULL,
    version               bigint NOT NULL DEFAULT 0,
    creado_en             timestamp NOT NULL DEFAULT now(),
    actualizado_en        timestamp NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS ix_deuda_movimiento_deuda ON convenio.deuda_movimiento (deuda_id, estado);
CREATE INDEX IF NOT EXISTS ix_deuda_movimiento_vence ON convenio.deuda_movimiento (estado, vence_en);

-- Deuda pasada al flujo manual de forma coordinada (red apagada y sin movimientos sin resolver).
ALTER TABLE convenio.deuda_empresa ADD COLUMN IF NOT EXISTS manual_desde timestamp NULL;
