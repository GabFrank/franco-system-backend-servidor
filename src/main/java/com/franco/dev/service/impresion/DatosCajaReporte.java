package com.franco.dev.service.impresion;

import com.franco.dev.domain.financiero.PdvCaja;
import lombok.Data;

import java.text.DecimalFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Datos de la caja para el bloque «Caja» del reporte de ventas (reporte-ventas.jrxml), ya como texto.
 * Se arma con guardas: una caja con datos faltantes muestra «—», nunca rompe el reporte.
 * Los montos usan el locale de la JVM, igual que los patrones del resto del reporte.
 */
@Data
public class DatosCajaReporte {

    static final String SIN_DATO = "—";
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private String cajaId;
    private String cajero;
    private String fechaApertura;
    private String fechaCierre;
    private String montoApertura;
    private String montoCierre;
    private String totalVentas;

    /**
     * @param apertura    totales del conteo de apertura {Gs, Rs, Ds}; null si no hay conteo
     * @param cierre      idem del cierre; se ignora si la caja no tiene fecha de cierre (una reabierta guarda el conteo viejo)
     * @param totalVentas el «Total General» que muestra la pestaña de la caja (balance); null = 0
     */
    public static DatosCajaReporte de(PdvCaja caja, Double[] apertura, Double[] cierre, Double totalVentas) {
        DatosCajaReporte d = new DatosCajaReporte();
        d.cajaId = String.valueOf(caja.getId());
        d.cajero = caja.getUsuario() != null && caja.getUsuario().getPersona() != null
                && caja.getUsuario().getPersona().getNombre() != null
                ? caja.getUsuario().getPersona().getNombre() : SIN_DATO;
        d.fechaApertura = fecha(caja.getFechaApertura());
        boolean abierta = caja.getFechaCierre() == null;
        d.fechaCierre = abierta ? "Abierta" : fecha(caja.getFechaCierre());
        d.montoApertura = montos(apertura);
        d.montoCierre = abierta ? SIN_DATO : montos(cierre);
        d.totalVentas = new DecimalFormat("#,##0").format(totalVentas != null ? totalVentas : 0.0);
        return d;
    }

    private static String fecha(LocalDateTime f) {
        return f != null ? f.format(FECHA) : SIN_DATO;
    }

    private static String montos(Double[] m) {
        if (m == null) return SIN_DATO;
        DecimalFormat gs = new DecimalFormat("#,##0");
        DecimalFormat ext = new DecimalFormat("#,##0.00");
        return "Gs. " + gs.format(valor(m, 0)) + "  ·  Rs. " + ext.format(valor(m, 1)) + "  ·  Ds. " + ext.format(valor(m, 2));
    }

    private static double valor(Double[] m, int i) {
        return m.length > i && m[i] != null ? m[i] : 0.0;
    }
}
