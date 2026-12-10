package com.franco.dev.domain.activos;

import java.math.BigDecimal;

/**
 * Los datos de pago que comparten vehiculo, mueble e inmueble. Existe para que la regla de
 * situacion de pago viva en un solo lugar ({@code ActivoPagoNormalizer}) en vez de copiada en
 * los tres resolvers y los tres servicios (#721).
 */
public interface ActivoConSituacionPago {

    String getSituacionPago();

    void setSituacionPago(String situacionPago);

    BigDecimal getMontoTotal();

    void setMontoTotal(BigDecimal montoTotal);

    BigDecimal getMontoYaPagado();

    void setMontoYaPagado(BigDecimal montoYaPagado);

    Integer getCantidadCuotas();

    void setCantidadCuotas(Integer cantidadCuotas);

    Integer getCantidadCuotasPagadas();

    void setCantidadCuotasPagadas(Integer cantidadCuotasPagadas);
}
