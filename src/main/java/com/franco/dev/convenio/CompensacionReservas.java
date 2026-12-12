package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Lo que las demás operaciones de convenio necesitan saber de las compensaciones (#746 F2c), sin depender de
 * CompensacionService (que a su vez usa DeudaMovimientoService): si una deuda está reservada por una compensación en
 * curso y cuánto le bajó una compensación ya aplicada en esta base.
 */
@Component
public class CompensacionReservas {

    private final JdbcTemplate jdbc;

    public CompensacionReservas(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean reservada(Long deudaId) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.compensacion_item where deuda_id = ? and reserva_activa",
                Integer.class, deudaId);
        return n != null && n > 0;
    }

    /** Rechaza la operación si la deuda está en una compensación en curso. */
    public void exigirLibre(Long deudaId) {
        if (deudaId != null && reservada(deudaId))
            throw new IllegalArgumentException("La deuda está en una compensación en curso con la otra empresa:"
                    + " esperá a que se resuelva (o retirala/anulala) antes de operar");
    }

    /** Compensado en esta base y no revertido, en la moneda de la deuda: baja el saldo abierto. */
    public BigDecimal compensado(Long deudaId) {
        return jdbc.queryForObject("select coalesce(sum(monto), 0) from convenio.compensacion_item where deuda_id = ?"
                + " and aplicado_en is not null and revertido_en is null", BigDecimal.class, deudaId);
    }

    /** Tiene una compensación aplicada sin anular (no se pasa a manual ni se revierte la deuda por descuadre). */
    public boolean conCompensacionAplicada(Long deudaId) {
        Integer n = jdbc.queryForObject("select count(*) from convenio.compensacion_item where deuda_id = ?"
                + " and aplicado_en is not null and revertido_en is null", Integer.class, deudaId);
        return n != null && n > 0;
    }
}
