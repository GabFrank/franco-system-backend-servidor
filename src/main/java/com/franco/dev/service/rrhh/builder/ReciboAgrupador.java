package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.rrhh.LiquidacionFinalItem;
import com.franco.dev.domain.rrhh.LiquidacionItem;
import com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Politicas de agrupacion de items para la IMPRESION del recibo de liquidacion y de finiquito.
 *
 * <p>Clase pura, sin Spring ni JPA, para poder testearla sola — mismo criterio que
 * LiquidacionCalculator y los demas builders del modulo.</p>
 *
 * <p><b>Nada de esto se persiste.</b> Los items individuales tienen que seguir existiendo en la base
 * porque {@code aplicarEfectosCruzados} usa el {@code referenciaId} de cada uno para saldar su cuota
 * al pagar la liquidacion. Consolidar en el modelo descontaria la plata del sueldo y dejaria las
 * cuotas vivas.</p>
 */
public final class ReciboAgrupador {

    public static final String CODIGO_CREDITO_CONVENIO = "CREDITO_CONVENIO_CUOTA";
    /** Texto de la fila agrupada cuando la instancia no configuro uno. */
    public static final String DESCRIPCION_POR_DEFECTO = "COMPRAS A CREDITO";

    private ReciboAgrupador() { }

    /**
     * Junta las cuotas de compras a credito de la empresa ({@code CREDITO_CONVENIO_CUOTA}) en una sola
     * linea con {@code descripcion}, en el lugar de la primera. Agrupa desde una cuota: lo pedido es
     * que siempre se vea la fila generica (#764).
     *
     * <p>Solo las de tipo DESCUENTO: una cuota pasada a HABER a mano queda suelta, para no sumarla
     * con el signo equivocado. Las cuotas de prestamo ({@code CPP_CUOTA}) no se tocan.</p>
     */
    public static List<LiquidacionItem> consolidarCuotasCredito(List<LiquidacionItem> items, String descripcion) {
        if (items == null || items.isEmpty()) return items;
        List<LiquidacionItem> salida = new ArrayList<>();
        LiquidacionItem agrupado = null;
        for (LiquidacionItem it : items) {
            if (!esCuota(it.getReferenciaTipo(), it.getTipo())) {
                salida.add(it);
                continue;
            }
            if (agrupado == null) {
                agrupado = new LiquidacionItem();
                agrupado.setLiquidacion(it.getLiquidacion());
                agrupado.setCodigo(CODIGO_CREDITO_CONVENIO);
                agrupado.setReferenciaTipo(CODIGO_CREDITO_CONVENIO);
                agrupado.setDescripcion(texto(descripcion));
                agrupado.setMonto(BigDecimal.ZERO);
                agrupado.setTipo(LiquidacionItemTipo.DESCUENTO);
                agrupado.setManual(false);
                // Las cuotas nacen siempre en guaranies: la moneda de la primera vale para la suma.
                agrupado.setMoneda(it.getMoneda());
                agrupado.setCotizacion(it.getCotizacion());
                salida.add(agrupado);
            }
            agrupado.setMonto(agrupado.getMonto().add(nz(it.getMonto())));
            agrupado.setMontoMoneda(sumar(agrupado.getMontoMoneda(), it.getMontoMoneda()));
        }
        return salida;
    }

    /** Lo mismo para los items del finiquito. */
    public static List<LiquidacionFinalItem> consolidarCuotasCreditoFinal(List<LiquidacionFinalItem> items, String descripcion) {
        if (items == null || items.isEmpty()) return items;
        List<LiquidacionFinalItem> salida = new ArrayList<>();
        LiquidacionFinalItem agrupado = null;
        for (LiquidacionFinalItem it : items) {
            if (!esCuota(it.getReferenciaTipo(), it.getTipo())) {
                salida.add(it);
                continue;
            }
            if (agrupado == null) {
                agrupado = new LiquidacionFinalItem();
                agrupado.setLiquidacionFinal(it.getLiquidacionFinal());
                agrupado.setConcepto(it.getConcepto());
                agrupado.setReferenciaTipo(CODIGO_CREDITO_CONVENIO);
                agrupado.setDescripcion(texto(descripcion));
                agrupado.setMonto(BigDecimal.ZERO);
                agrupado.setTipo(LiquidacionItemTipo.DESCUENTO);
                agrupado.setManual(false);
                agrupado.setMoneda(it.getMoneda());
                agrupado.setCotizacion(it.getCotizacion());
                salida.add(agrupado);
            }
            agrupado.setMonto(agrupado.getMonto().add(nz(it.getMonto())));
            agrupado.setMontoMoneda(sumar(agrupado.getMontoMoneda(), it.getMontoMoneda()));
        }
        return salida;
    }

    private static boolean esCuota(String referenciaTipo, LiquidacionItemTipo tipo) {
        return CODIGO_CREDITO_CONVENIO.equals(referenciaTipo) && tipo == LiquidacionItemTipo.DESCUENTO;
    }

    private static String texto(String descripcion) {
        return descripcion != null && !descripcion.trim().isEmpty() ? descripcion.trim() : DESCRIPCION_POR_DEFECTO;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    /** Suma montos en moneda de origen; null si ninguna cuota lo trae (misma moneda que el documento). */
    private static BigDecimal sumar(BigDecimal acumulado, BigDecimal v) {
        if (v == null) return acumulado;
        return acumulado == null ? v : acumulado.add(v);
    }
}
