package com.franco.dev.service.activos.util;

import com.franco.dev.domain.activos.ActivoConSituacionPago;
import com.franco.dev.service.financiero.dto.EnteFinancialSummaryDTO;

import java.math.BigDecimal;

public final class ActivoPagoNormalizer {

    private ActivoPagoNormalizer() {
    }

    public static BigDecimal calcularMontoPendiente(BigDecimal montoTotal, BigDecimal montoYaPagado) {
        BigDecimal total = montoTotal != null ? montoTotal : BigDecimal.ZERO;
        BigDecimal pagado = montoYaPagado != null ? montoYaPagado : BigDecimal.ZERO;
        BigDecimal pendiente = total.subtract(pagado);
        return pendiente.compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : pendiente;
    }

    /**
     * El saldo pendiente que se le informa al cliente, o {@code null} cuando el central no
     * tiene con que calcularlo.
     *
     * Sin monto total no hay deuda conocida. Devolver cero ahi afirma que el activo no debe
     * nada, que es una afirmacion distinta de "no hay datos cargados" — y la lee alguien que
     * esta por decidir cuanta plata pedir. Un activo recien dado de alta, sin financiacion,
     * caia justo en ese caso: la PWA mostraba "Pendiente: 0,00".
     *
     * {@link #calcularMontoPendiente} sigue devolviendo un numero siempre porque
     * {@link #debeMarcarComoPagado} lo compara; esta variante es la que va al DTO.
     */
    public static BigDecimal montoPendienteInformable(BigDecimal montoTotal, BigDecimal montoYaPagado) {
        if (montoTotal == null) {
            return null;
        }
        return calcularMontoPendiente(montoTotal, montoYaPagado);
    }

    /**
     * Un bien en estado PAGANDO sin saldo pendiente debe tratarse como pagado por completo,
     * incluyendo el ajuste de cuotas al 100% cuando existe un plan de cuotas.
     */
    public static boolean debeMarcarComoPagado(String situacionPago, BigDecimal montoTotal,
            BigDecimal montoYaPagado, Integer cuotasTotales) {
        String situacion = situacionPago != null ? situacionPago.toUpperCase() : "";
        if (!"PAGANDO".equals(situacion)) {
            return false;
        }
        if (calcularMontoPendiente(montoTotal, montoYaPagado).compareTo(BigDecimal.ZERO) > 0) {
            return false;
        }
        BigDecimal total = montoTotal != null ? montoTotal : BigDecimal.ZERO;
        BigDecimal pagado = montoYaPagado != null ? montoYaPagado : BigDecimal.ZERO;
        int cuotas = cuotasTotales != null ? cuotasTotales : 0;
        return total.compareTo(BigDecimal.ZERO) > 0
                || pagado.compareTo(BigDecimal.ZERO) > 0
                || cuotas > 0;
    }

    /**
     * Regla del formulario de vehiculo, mueble e inmueble (antes copiada en los tres resolvers,
     * #721). Se aplica sobre los datos recien cargados del input:
     * <ul>
     *   <li>PAGADO: cuotas pagadas = todas (o 0) y ya pagado = el total (o 0).</li>
     *   <li>PAGANDO que ya cubrio el monto y/o las cuotas: pasa a PAGADO. Si hay monto y cuotas,
     *       tienen que estar cubiertos los dos.</li>
     * </ul>
     */
    public static void aplicarSituacionDelFormulario(ActivoConSituacionPago e) {
        String situacion = e.getSituacionPago();
        BigDecimal montoTotal = e.getMontoTotal();
        BigDecimal montoYaPagado = e.getMontoYaPagado();
        Integer cuotas = e.getCantidadCuotas();
        Integer cuotasPagadas = e.getCantidadCuotasPagadas();

        if ("PAGADO".equalsIgnoreCase(situacion)) {
            e.setCantidadCuotasPagadas(cuotas != null ? cuotas : 0);
            e.setMontoYaPagado(montoTotal != null ? montoTotal : BigDecimal.ZERO);
        } else if ("PAGANDO".equalsIgnoreCase(situacion)) {
            boolean hasMonto = montoTotal != null && montoTotal.compareTo(BigDecimal.ZERO) > 0;
            boolean hasCuotas = cuotas != null && cuotas > 0;

            boolean isMontoPagado = hasMonto && montoYaPagado != null && montoYaPagado.compareTo(montoTotal) >= 0;
            boolean isCuotasPagadas = hasCuotas && cuotasPagadas != null && cuotasPagadas >= cuotas;

            boolean isFullyPaid = false;
            if (hasMonto && hasCuotas) {
                isFullyPaid = isMontoPagado && isCuotasPagadas;
            } else if (hasMonto) {
                isFullyPaid = isMontoPagado;
            } else if (hasCuotas) {
                isFullyPaid = isCuotasPagadas;
            }

            if (isFullyPaid) {
                e.setSituacionPago("PAGADO");
                if (hasMonto) e.setMontoYaPagado(montoTotal);
                if (hasCuotas) e.setCantidadCuotasPagadas(cuotas);
            }
        }
    }

    /**
     * Normalizacion al guardar un vehiculo, mueble o inmueble (antes copiada en los tres
     * servicios como {@code normalizeFinancialData}, #721).
     */
    public static void normalizarAlGuardar(ActivoConSituacionPago entity) {
        if (entity.getSituacionPago() == null) {
            return;
        }
        String situacion = entity.getSituacionPago().toUpperCase();
        if (situacion.equals("PAGADO") || situacion.equals("DADO")
                || situacion.equals("GANADO") || situacion.equals("COMODATO")) {
            if (entity.getMontoTotal() != null) {
                entity.setMontoYaPagado(entity.getMontoTotal());
            }
            if (entity.getCantidadCuotas() != null) {
                entity.setCantidadCuotasPagadas(entity.getCantidadCuotas());
            } else {
                entity.setCantidadCuotas(0);
                entity.setCantidadCuotasPagadas(0);
            }
        } else if (situacion.equals("PAGANDO")
                && debeMarcarComoPagado(entity.getSituacionPago(), entity.getMontoTotal(),
                        entity.getMontoYaPagado(), entity.getCantidadCuotas())) {
            entity.setSituacionPago("PAGADO");
            if (entity.getCantidadCuotas() != null && entity.getCantidadCuotas() > 0) {
                entity.setCantidadCuotasPagadas(entity.getCantidadCuotas());
            }
        }
    }

    public static void normalizarResumenSiPagadoCompleto(EnteFinancialSummaryDTO dto) {
        if (dto == null || !debeMarcarComoPagado(
                dto.getSituacionPago(), dto.getMontoTotal(), dto.getMontoYaPagado(), dto.getCuotasTotales())) {
            return;
        }
        dto.setSituacionPago("PAGADO");
        dto.setCuotasFaltantes(0);
        if (dto.getCuotasTotales() != null && dto.getCuotasTotales() > 0) {
            dto.setCuotasPagadas(dto.getCuotasTotales());
        }
        dto.setEstadoCuota("PAGADO");
    }
}
