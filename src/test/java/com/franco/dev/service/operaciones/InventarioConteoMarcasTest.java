package com.franco.dev.service.operaciones;

import com.franco.dev.domain.operaciones.InventarioProductoItem;
import com.franco.dev.domain.productos.Presentacion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue PWA #164: las marcas «cantidad exacta» / «modificado» de un conteo las decide el central,
 * comparando con tolerancia. Con productos pesables lo contado sale de multiplicar doubles y una
 * comparacion exacta marcaba «Modificado» lo que en realidad coincidia.
 */
class InventarioConteoMarcasTest {

    private static InventarioProductoItem item(Double contado, Double presentacionCantidad, Double sistema) {
        InventarioProductoItem item = new InventarioProductoItem();
        item.setCantidad(contado);
        item.setCantidadFisica(sistema);
        if (presentacionCantidad != null) {
            Presentacion presentacion = new Presentacion();
            presentacion.setCantidad(presentacionCantidad);
            item.setPresentacion(presentacion);
        }
        return item;
    }

    private static void assertExacta(InventarioProductoItem item) {
        assertTrue(item.getVerificado(), "verificado");
        assertFalse(item.getRevisado(), "revisado");
    }

    private static void assertModificado(InventarioProductoItem item) {
        assertFalse(item.getVerificado(), "verificado");
        assertTrue(item.getRevisado(), "revisado");
    }

    @Test
    void loQueCoincideQuedaExacta() {
        InventarioProductoItem item = item(10.0, 1.0, 10.0);
        InventarioConteoMarcas.aplicar(item);
        assertExacta(item);
    }

    @Test
    void contarDeMasODeMenosQuedaModificado() {
        InventarioProductoItem menos = item(7.0, 1.0, 10.0);
        InventarioProductoItem mas = item(12.0, 1.0, 10.0);
        InventarioConteoMarcas.aplicar(menos);
        InventarioConteoMarcas.aplicar(mas);
        assertModificado(menos);
        assertModificado(mas);
    }

    @Test
    void elRuidoDeLosDoublesNoEsUnaDiferencia() {
        // 0.1 × 3 = 0.30000000000000004 contra un sistema en 0.3
        InventarioProductoItem peso = item(0.1, 3.0, 0.3);
        // stock que sale de sumar movimientos en double
        InventarioProductoItem suma = item(1.234, 1.0, 1.2340000000000002);
        InventarioConteoMarcas.aplicar(peso);
        InventarioConteoMarcas.aplicar(suma);
        assertExacta(peso);
        assertExacta(suma);
    }

    @Test
    void elStockQueLlegaComoFloatNoEsUnaDiferencia() {
        // stockByProductoIdAndSucursalId devuelve Float: es lo que el cliente guarda como sistema.
        // Visto en la caja gris: 8.117 se guardo como 8.11699962615967.
        InventarioProductoItem chico = item(8.117, 1.0, (double) 8.117f);
        InventarioProductoItem grande = item(1234.567, 1.0, (double) 1234.567f);
        InventarioProductoItem muyGrande = item(7999.999, 1.0, (double) 7999.999f);
        InventarioConteoMarcas.aplicar(chico);
        InventarioConteoMarcas.aplicar(grande);
        InventarioConteoMarcas.aplicar(muyGrande);
        assertExacta(chico);
        assertExacta(grande);
        assertExacta(muyGrande);
    }

    @Test
    void unGramoDeDiferenciaSigueSiendoDiferencia() {
        InventarioProductoItem item = item(1.233, 1.0, 1.234);
        InventarioProductoItem grande = item(1234.566, 1.0, (double) 1234.567f);
        InventarioConteoMarcas.aplicar(item);
        InventarioConteoMarcas.aplicar(grande);
        assertModificado(item);
        assertModificado(grande);
    }

    @Test
    void seComparaEnUnidadesDeLaPresentacion() {
        // 2 cajas de 12 contra 24 unidades en el sistema
        InventarioProductoItem coincide = item(2.0, 12.0, 24.0);
        InventarioProductoItem falta = item(2.0, 12.0, 25.0);
        InventarioConteoMarcas.aplicar(coincide);
        InventarioConteoMarcas.aplicar(falta);
        assertExacta(coincide);
        assertModificado(falta);
    }

    @Test
    void sinPresentacionSeComparaTalCual() {
        InventarioProductoItem item = item(5.0, null, 5.0);
        InventarioConteoMarcas.aplicar(item);
        assertExacta(item);
    }

    @Test
    void unSistemaSinDatoSeComparaContraCero() {
        InventarioProductoItem cero = item(0.0, 1.0, null);
        InventarioProductoItem algo = item(4.0, 1.0, null);
        InventarioConteoMarcas.aplicar(cero);
        InventarioConteoMarcas.aplicar(algo);
        assertExacta(cero);
        assertModificado(algo);
    }

    @Test
    void sinContarNoSeTocanLasMarcas() {
        // El renglon recien dado de alta, sin peso ni cantidad: lo que mando el cliente queda.
        InventarioProductoItem item = item(null, 1.0, 10.0);
        item.setVerificado(false);
        item.setRevisado(false);
        InventarioConteoMarcas.aplicar(item);
        assertFalse(item.getVerificado());
        assertFalse(item.getRevisado());

        InventarioProductoItem sinMarcas = item(null, 1.0, 10.0);
        InventarioConteoMarcas.aplicar(sinMarcas);
        assertNull(sinMarcas.getVerificado());
        assertNull(sinMarcas.getRevisado());
    }

    @Test
    void lasMarcasDelClienteNoMandan() {
        // Un cliente que todavia compara exacto (o el frc-mobile viejo) manda «modificado»: gana el central.
        InventarioProductoItem item = item(0.1, 3.0, 0.3);
        item.setVerificado(false);
        item.setRevisado(true);
        InventarioConteoMarcas.aplicar(item);
        assertExacta(item);
    }

    @Test
    void nuncaLasDos() {
        for (double contado : new double[]{0, 7, 10, 12}) {
            InventarioProductoItem item = item(contado, 1.0, 10.0);
            InventarioConteoMarcas.aplicar(item);
            assertEquals(!item.getVerificado(), item.getRevisado());
        }
    }
}
