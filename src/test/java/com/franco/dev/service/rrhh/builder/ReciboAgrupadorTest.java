package com.franco.dev.service.rrhh.builder;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.rrhh.LiquidacionFinalItem;
import com.franco.dev.domain.rrhh.LiquidacionItem;
import com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReciboAgrupadorTest {

    private static final String CUOTA = "CREDITO_CONVENIO_CUOTA";
    private static final String TEXTO = "COMPRAS EN LA BODEGA";

    private LiquidacionItem item(String codigo, String desc, String monto, LiquidacionItemTipo tipo) {
        LiquidacionItem it = new LiquidacionItem();
        it.setCodigo(codigo);
        it.setReferenciaTipo(codigo);
        it.setDescripcion(desc);
        it.setMonto(new BigDecimal(monto));
        it.setTipo(tipo);
        return it;
    }

    private LiquidacionItem cuota(String desc, String monto) {
        return item(CUOTA, desc, monto, LiquidacionItemTipo.DESCUENTO);
    }

    private BigDecimal neto(List<LiquidacionItem> items) {
        BigDecimal t = BigDecimal.ZERO;
        for (LiquidacionItem i : items) {
            t = i.getTipo() == LiquidacionItemTipo.HABER ? t.add(i.getMonto()) : t.subtract(i.getMonto());
        }
        return t;
    }

    @Test
    void agrupaVariasCuotasEnUnaFilaConElTextoConfigurado() {
        List<LiquidacionItem> items = Arrays.asList(
                item("SALARIO_BASE", "SALARIO BASE", "3100000", LiquidacionItemTipo.HABER),
                cuota("CUOTA CREDITO - venta #1", "10000"),
                cuota("CUOTA CREDITO - venta #2", "21500"),
                cuota("CUOTA CREDITO - venta #3 (parcial)", "98460"));

        List<LiquidacionItem> out = ReciboAgrupador.consolidarCuotasCredito(items, TEXTO);

        assertEquals(2, out.size(), "deberian quedar el salario y una sola linea de credito");
        LiquidacionItem agrupado = out.get(1);
        assertEquals(TEXTO, agrupado.getDescripcion());
        assertEquals(0, new BigDecimal("129960").compareTo(agrupado.getMonto()));
        assertEquals(LiquidacionItemTipo.DESCUENTO, agrupado.getTipo());
        assertEquals(CUOTA, agrupado.getCodigo(), "el recibo A4 busca la operacion por codigo");
    }

    /** #764: la fila generica aparece siempre, aunque haya una sola compra. */
    @Test
    void conUnaSolaCuotaTambienAgrupa() {
        List<LiquidacionItem> out = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                item("SALARIO_BASE", "SALARIO BASE", "3100000", LiquidacionItemTipo.HABER),
                cuota("CUOTA CREDITO - venta #7", "50000")), TEXTO);

        assertEquals(2, out.size());
        assertEquals(TEXTO, out.get(1).getDescripcion());
        assertEquals(0, new BigDecimal("50000").compareTo(out.get(1).getMonto()));
    }

    @Test
    void sinTextoConfiguradoUsaElPorDefecto() {
        List<LiquidacionItem> items = Arrays.asList(cuota("CUOTA CREDITO - venta #1", "10000"));
        assertEquals("COMPRAS A CREDITO", ReciboAgrupador.consolidarCuotasCredito(items, null).get(0).getDescripcion());
        assertEquals("COMPRAS A CREDITO", ReciboAgrupador.consolidarCuotasCredito(items, "  ").get(0).getDescripcion());
    }

    /** Lo que no puede pasar nunca: que agrupar cambie lo que el funcionario cobra. */
    @Test
    void noCambiaElNeto() {
        List<LiquidacionItem> items = Arrays.asList(
                item("SALARIO_BASE", "SALARIO BASE", "3100000", LiquidacionItemTipo.HABER),
                cuota("CUOTA CREDITO - venta #1", "10000"),
                item("IPS_DESCUENTO", "DESCUENTO IPS", "279000", LiquidacionItemTipo.DESCUENTO),
                cuota("CUOTA CREDITO - venta #2", "21500"),
                item(CUOTA, "CUOTA CREDITO - venta #3", "5000", LiquidacionItemTipo.HABER));

        assertEquals(0, neto(items).compareTo(neto(ReciboAgrupador.consolidarCuotasCredito(items, TEXTO))));
    }

    /** Las cuotas intercaladas con otros items van todas a la fila de la primera; el resto mantiene su orden. */
    @Test
    void laFilaQuedaEnElLugarDeLaPrimeraCuota() {
        List<LiquidacionItem> out = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                item("SALARIO_BASE", "SALARIO BASE", "3100000", LiquidacionItemTipo.HABER),
                cuota("CUOTA CREDITO - venta #1", "10000"),
                item("IPS_DESCUENTO", "DESCUENTO IPS", "279000", LiquidacionItemTipo.DESCUENTO),
                cuota("CUOTA CREDITO - venta #2", "21500")), TEXTO);

        assertEquals(3, out.size());
        assertEquals("SALARIO BASE", out.get(0).getDescripcion());
        assertEquals(TEXTO, out.get(1).getDescripcion());
        assertEquals(0, new BigDecimal("31500").compareTo(out.get(1).getMonto()));
        assertEquals("DESCUENTO IPS", out.get(2).getDescripcion());
    }

    /** Una cuota cambiada a HABER a mano no se suma como descuento: queda suelta. */
    @Test
    void unaCuotaPasadaAHaberQuedaSuelta() {
        List<LiquidacionItem> out = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                cuota("CUOTA CREDITO - venta #1", "10000"),
                item(CUOTA, "CUOTA CREDITO - venta #2", "5000", LiquidacionItemTipo.HABER)), TEXTO);

        assertEquals(2, out.size());
        assertEquals(0, new BigDecimal("10000").compareTo(out.get(0).getMonto()));
        assertEquals("CUOTA CREDITO - venta #2", out.get(1).getDescripcion());
    }

    /** Lo pedido fue agrupar las compras a credito, NO los prestamos. */
    @Test
    void noTocaLasCuotasDePrestamo() {
        List<LiquidacionItem> out = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                item("PRESTAMO_CUOTA", "CUOTA #2 PRESTAMO #1", "400000", LiquidacionItemTipo.DESCUENTO),
                item("PRESTAMO_CUOTA", "CUOTA #3 PRESTAMO #1", "400000", LiquidacionItemTipo.DESCUENTO)), TEXTO);

        assertEquals(2, out.size());
        assertEquals("CUOTA #2 PRESTAMO #1", out.get(0).getDescripcion());
        assertEquals("CUOTA #3 PRESTAMO #1", out.get(1).getDescripcion());
    }

    /** En una liquidacion en otra moneda, la fila sigue mostrando de donde salio: la suma en guaranies. */
    @Test
    void sumaElMontoEnLaMonedaDeOrigen() {
        Moneda gs = new Moneda();
        gs.setId(1L);
        LiquidacionItem a = cuota("CUOTA CREDITO - venta #1", "1.35");
        a.setMoneda(gs);
        a.setMontoMoneda(new BigDecimal("10000"));
        a.setCotizacion(new BigDecimal("7400"));
        LiquidacionItem b = cuota("CUOTA CREDITO - venta #2", "2.70");
        b.setMoneda(gs);
        b.setMontoMoneda(new BigDecimal("20000"));
        b.setCotizacion(new BigDecimal("7400"));

        LiquidacionItem agrupado = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(a, b), TEXTO).get(0);

        assertSame(gs, agrupado.getMoneda());
        assertEquals(0, new BigDecimal("30000").compareTo(agrupado.getMontoMoneda()));
        assertEquals(0, new BigDecimal("4.05").compareTo(agrupado.getMonto()));
        assertEquals(0, new BigDecimal("7400").compareTo(agrupado.getCotizacion()));
    }

    @Test
    void sinMonedaDeOrigenNoInventaUna() {
        LiquidacionItem agrupado = ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                cuota("CUOTA CREDITO - venta #1", "10000"), cuota("CUOTA CREDITO - venta #2", "20000")), TEXTO).get(0);
        assertNull(agrupado.getMontoMoneda());
        assertNull(agrupado.getMoneda());
    }

    @Test
    void soportaListaVaciaYSinCuotas() {
        assertTrue(ReciboAgrupador.consolidarCuotasCredito(new ArrayList<>(), TEXTO).isEmpty());
        assertEquals(1, ReciboAgrupador.consolidarCuotasCredito(Arrays.asList(
                item("SALARIO_BASE", "SALARIO BASE", "3100000", LiquidacionItemTipo.HABER)), TEXTO).size());
    }

    /** El finiquito no tiene codigo: las cuotas se reconocen por referenciaTipo. */
    @Test
    void agrupaLasCuotasDelFiniquito() {
        LiquidacionFinalItem indem = new LiquidacionFinalItem();
        indem.setDescripcion("INDEMNIZACION");
        indem.setMonto(new BigDecimal("5000000"));
        indem.setTipo(LiquidacionItemTipo.HABER);
        List<LiquidacionFinalItem> items = new ArrayList<>();
        items.add(indem);
        for (int i = 1; i <= 3; i++) {
            LiquidacionFinalItem c = new LiquidacionFinalItem();
            c.setDescripcion("CUOTA CREDITO - venta #" + i);
            c.setMonto(new BigDecimal("10000"));
            c.setTipo(LiquidacionItemTipo.DESCUENTO);
            c.setReferenciaTipo(CUOTA);
            c.setReferenciaId((long) i);
            items.add(c);
        }

        List<LiquidacionFinalItem> out = ReciboAgrupador.consolidarCuotasCreditoFinal(items, TEXTO);

        assertEquals(2, out.size());
        assertEquals("INDEMNIZACION", out.get(0).getDescripcion());
        assertEquals(TEXTO, out.get(1).getDescripcion());
        assertEquals(0, new BigDecimal("30000").compareTo(out.get(1).getMonto()));
        assertEquals(LiquidacionItemTipo.DESCUENTO, out.get(1).getTipo());
    }
}
