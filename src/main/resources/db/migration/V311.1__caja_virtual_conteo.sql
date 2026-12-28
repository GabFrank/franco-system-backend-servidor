-- Conteos de efectivo de la caja mayor (issue #815). Antes vivian solo en el localStorage de la PC donde
-- se conto: al central llegaba, con suerte, el AJUSTE.
--
-- Tablas nuevas y no financiero.conteo: esa es del PDV, tiene PK con sucursal y replica.
--
-- NO se insertan en configuraciones.replication_table, a proposito: son central-only, igual que
-- retiro_verificacion (V214.5).

CREATE TABLE IF NOT EXISTS financiero.caja_virtual_conteo (
    id              bigserial      PRIMARY KEY,
    caja_virtual_id bigint         NOT NULL REFERENCES financiero.caja_virtual (id),
    moneda_id       bigint         NOT NULL REFERENCES financiero.moneda (id),
    usuario_id      bigint         REFERENCES personas.usuario (id),
    creado_en       timestamp      NOT NULL DEFAULT now(),
    -- El saldo del sistema en el momento de guardar, leido con lock.
    saldo_sistema   numeric(18, 4) NOT NULL,
    contado         numeric(18, 4) NOT NULL,
    -- contado - saldo_sistema. Negativo = faltante.
    diferencia      numeric(18, 4) NOT NULL,
    -- El AJUSTE que genero, si se pidio. Null = se conto y no se ajusto.
    movimiento_id   bigint         REFERENCES financiero.movimiento_caja_virtual (id),
    CONSTRAINT ux_caja_virtual_conteo_movimiento UNIQUE (movimiento_id)
);

CREATE INDEX IF NOT EXISTS ix_caja_virtual_conteo_caja
    ON financiero.caja_virtual_conteo (caja_virtual_id, moneda_id, id DESC);

-- Se guarda el valor y no el id del billete: si la denominacion se recrea, el conteo se lee igual.
-- Un conteo sin detalle es de una caja vacia o de un desktop anterior a este cambio.
CREATE TABLE IF NOT EXISTS financiero.caja_virtual_conteo_detalle (
    id        bigserial      PRIMARY KEY,
    conteo_id bigint         NOT NULL REFERENCES financiero.caja_virtual_conteo (id),
    valor     numeric(18, 4) NOT NULL,
    cantidad  integer        NOT NULL CHECK (cantidad > 0),
    CONSTRAINT ux_caja_virtual_conteo_detalle_valor UNIQUE (conteo_id, valor)
);
