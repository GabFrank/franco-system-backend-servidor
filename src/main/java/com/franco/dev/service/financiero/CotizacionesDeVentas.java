package com.franco.dev.service.financiero;

import com.franco.dev.domain.operaciones.Venta;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * La cotización de cada venta para pasarla a la moneda de salida (#745), con el historial del comercio
 * cargado una sola vez: los reportes que recorren las ventas en Java la buscan en memoria.
 *
 * <p>Misma regla que {@code LucroEnMonedaSql}: la venta hecha en la moneda de salida usa su propia
 * cotización ({@code venta.cotizacion}); las demás, la del comercio vigente al crearse (la última fila
 * de {@code financiero.cambio} no desactivada, positiva y con {@code creado_en} hasta la venta; a igual
 * instante, la de mayor id). Las ventas sin cotización se juntan y {@link #exigirCotizaciones()} corta
 * el reporte con el aviso de siempre.
 */
public class CotizacionesDeVentas {

    private final MonedaDeSalida salida;
    private final TreeMap<LocalDateTime, Double> historial = new TreeMap<>();
    private final Set<String> sinCotizacion = new HashSet<>();

    /** @param filas {creado_en, valor_en_gs} ordenadas por creado_en e id, como las devuelve el repositorio. */
    public CotizacionesDeVentas(MonedaDeSalida salida, List<Object[]> filas) {
        this.salida = salida;
        if (filas == null) return;
        for (Object[] f : filas) {
            LocalDateTime desde = aFecha(f[0]);
            Number valor = (Number) f[1];
            if (desde != null && valor != null && valor.doubleValue() > 0) historial.put(desde, valor.doubleValue());
        }
    }

    public MonedaDeSalida getSalida() {
        return salida;
    }

    /** Si la venta se hizo en la moneda de salida y guardó su cotización. */
    public boolean enSalida(Venta v) {
        return v.getMoneda() != null && salida.getMonedaId().equals(v.getMoneda().getId())
                && v.getCotizacion() != null && v.getCotizacion().signum() > 0;
    }

    /** Gs por unidad de salida para esta venta, o null si no hay ninguna (la anota para el aviso). */
    public Double cotizacionDe(Venta v) {
        if (enSalida(v)) return v.getCotizacion().doubleValue();
        Map.Entry<LocalDateTime, Double> e = v.getCreadoEn() != null ? historial.floorEntry(v.getCreadoEn()) : null;
        if (e != null) return e.getValue();
        sinCotizacion.add(v.getId() + "/" + v.getSucursalId());
        return null;
    }

    /**
     * Factor que pasa los montos en Gs de esta venta a la moneda de salida (1 / cotización). Sin
     * cotización da 0: el reporte igual se corta en {@link #exigirCotizaciones()}.
     */
    public double factor(Venta v) {
        Double c = cotizacionDe(v);
        return c != null && c > 0 ? 1.0 / c : 0.0;
    }

    /** Corta el reporte si alguna venta quedó sin cotización. */
    public void exigirCotizaciones() {
        salida.exigirCotizaciones(sinCotizacion.size());
    }

    private static LocalDateTime aFecha(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDateTime) return (LocalDateTime) o;
        if (o instanceof java.sql.Timestamp) return ((java.sql.Timestamp) o).toLocalDateTime();
        if (o instanceof java.time.OffsetDateTime) return ((java.time.OffsetDateTime) o).toLocalDateTime();
        if (o instanceof java.util.Date) return new java.sql.Timestamp(((java.util.Date) o).getTime()).toLocalDateTime();
        return null;
    }
}
