package com.franco.dev.service.operaciones;

import com.franco.dev.domain.operaciones.InventarioProductoItem;

/**
 * Las marcas de un renglon contado: {@code verificado} = «cantidad exacta», {@code revisado} =
 * «modificado». Son dos resultados excluyentes del mismo paso, no dos etapas, y las decide el
 * central al guardar: los clientes las mandan pero no mandan (issue PWA #164).
 *
 * <p>Se compara lo contado, pasado a unidades ({@code cantidad} esta en la presentacion), contra
 * {@code cantidadFisica}, que es el stock del sistema en unidades. La comparacion lleva tolerancia:
 * con productos pesables los dos lados salen de multiplicar o sumar doubles
 * ({@code 0.1 × 3 = 0.30000000000000004}), y una comparacion exacta marcaba «modificado» lo que
 * coincidia. La tolerancia queda muy por debajo de la diferencia real mas chica (un gramo, 0.001).
 */
public final class InventarioConteoMarcas {

    static final double TOLERANCIA = 1e-6;

    private InventarioConteoMarcas() {
    }

    /**
     * Pone las dos marcas segun lo contado. Un renglon sin {@code cantidad} todavia no se conto
     * (el alta sin peso de la PWA): ahi las marcas quedan como las mando el cliente.
     */
    public static void aplicar(InventarioProductoItem item) {
        if (item == null || item.getCantidad() == null) {
            return;
        }
        boolean coincide = coincide(enUnidades(item), item.getCantidadFisica());
        item.setVerificado(coincide);
        item.setRevisado(!coincide);
    }

    static boolean coincide(double contadoEnUnidades, Double sistema) {
        double enSistema = sistema != null ? sistema : 0.0;
        return Math.abs(contadoEnUnidades - enSistema) < TOLERANCIA;
    }

    private static double enUnidades(InventarioProductoItem item) {
        Double porPresentacion = item.getPresentacion() != null ? item.getPresentacion().getCantidad() : null;
        return porPresentacion != null && porPresentacion != 0
                ? item.getCantidad() * porPresentacion
                : item.getCantidad();
    }
}
