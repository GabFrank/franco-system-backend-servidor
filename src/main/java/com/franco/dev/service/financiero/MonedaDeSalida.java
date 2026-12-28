package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Moneda;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * La moneda en que sale un reporte cuando no es la de la empresa (#745), con lo que las consultas
 * necesitan para pasar el costo a esa moneda. La moneda de la empresa no tiene instancia: ahí el
 * reporte es el de siempre.
 *
 * <p>{@code costeoDesde} y {@code partida} vienen del módulo COSTOS: si hoy costea en esta moneda,
 * desde cuándo y con qué cotización de partida (Gs por unidad). Si no, una fecha que nunca llega y 0:
 * el costo se convierte con la cotización de cada venta.
 */
public final class MonedaDeSalida {

    /** Sin costeo en esta moneda: ninguna venta llega a esta fecha. */
    public static final LocalDateTime SIN_COSTEO = LocalDateTime.of(9999, 12, 31, 0, 0);

    private final Moneda moneda;
    private final LocalDateTime costeoDesde;
    private final BigDecimal partida;

    public MonedaDeSalida(Moneda moneda, LocalDateTime costeoDesde, BigDecimal partida) {
        this.moneda = moneda;
        this.costeoDesde = costeoDesde != null ? costeoDesde : SIN_COSTEO;
        this.partida = partida != null && partida.signum() > 0 ? partida : BigDecimal.ZERO;
    }

    public Moneda getMoneda() {
        return moneda;
    }

    public Long getMonedaId() {
        return moneda.getId();
    }

    public LocalDateTime getCosteoDesde() {
        return costeoDesde;
    }

    public BigDecimal getPartida() {
        return partida;
    }

    public int getDecimales() {
        return MonedaService.decimales(moneda);
    }

    /** Lo que va en el PDF: el símbolo, o la denominación si no tiene. */
    public String getEtiqueta() {
        String s = moneda.getSimbolo();
        return s != null && !s.trim().isEmpty() ? s.trim() : moneda.getDenominacion();
    }

    /** El formato de los montos en el PDF: miles y los decimales de la moneda. */
    public String getPatron() {
        int d = getDecimales();
        if (d <= 0) return "#,##0";
        StringBuilder p = new StringBuilder("#,##0.");
        for (int i = 0; i < d; i++) p.append('0');
        return p.toString();
    }

    /**
     * Corta el reporte si alguna venta no tiene de dónde sacar la cotización: es en otra moneda y no
     * había ninguna cotización del comercio cargada antes de ella. Sin esto la venta sumaría 0.
     */
    public void exigirCotizaciones(long ventasSinCotizacion) {
        exigirCotizaciones(ventasSinCotizacion, "venta", "ventas", "de la venta");
    }

    /** Lo mismo para lo que no son ventas (#807): «3 gastos», «del gasto». */
    public void exigirCotizaciones(long sinCotizacion, String singular, String plural, String antes) {
        if (sinCotizacion <= 0) return;
        throw new graphql.GraphQLException(sinCotizacion + " " + (sinCotizacion == 1 ? singular : plural)
                + " del período no tiene" + (sinCotizacion == 1 ? "" : "n")
                + " cotización de " + moneda.getDenominacion()
                + " cargada antes " + antes + ": no se puede pasar a " + getEtiqueta() + ".");
    }

    /** Redondeo de los montos del reporte, a los decimales de la moneda. */
    public double redondear(double valor) {
        return redondear(valor, getDecimales());
    }

    /**
     * Con 0 decimales es {@link Math#round}, el redondeo de siempre en Gs (difiere de HALF_UP en los
     * negativos: -2,5 da -2). Con decimales, HALF_UP.
     */
    public static double redondear(double valor, int decimales) {
        if (decimales <= 0) return Math.round(valor);
        if (Double.isNaN(valor) || Double.isInfinite(valor)) return valor;
        return BigDecimal.valueOf(valor).setScale(decimales, RoundingMode.HALF_UP).doubleValue();
    }
}
