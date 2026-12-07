package com.franco.dev.utilitarios.print;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComboTicketEscPosTest {

    private static ComboTicketEscPos.Item item(String desc, double cant, Double precio) {
        ComboTicketEscPos.Item it = new ComboTicketEscPos.Item();
        it.descripcion = desc;
        it.cantidad = cant;
        it.precio = precio;
        return it;
    }

    private static ComboTicketEscPos.Datos canasta() {
        ComboTicketEscPos.Datos d = new ComboTicketEscPos.Datos();
        d.codigo = "00001";
        d.descripcion = "CANASTA NAVIDEÑA";
        d.fecha = "07-12-2026 16:55";
        d.items.add(item("SANTANDER SIDRA 910ML", 2, 11000d));
        d.items.add(item("LA FARRUCA SIDRA 910ML", 1, 16000d));
        d.items.add(item("BRAHMA LITRO RETORNABLE", 1, 7500d));
        d.cambioRs = 1100d;
        d.cambioDs = 6240d;
        return d;
    }

    private static String texto(ComboTicketEscPos.Datos d) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ComboTicketEscPos.escribir(d, out);
        return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    @Test
    void productosCantidadesYTotalesEnTresMonedas() throws Exception {
        String t = texto(canasta());
        assertTrue(t.contains("CANASTA NAVIDENA"), "sin Ñ: la termica no la tiene");
        assertTrue(t.contains("2 x 11.000"));
        assertTrue(t.contains("22.000"));
        assertTrue(t.contains("45.500"));
        assertTrue(t.contains(String.format("%.2f", 45500d / 1100d)));
        assertTrue(t.contains(String.format("%.2f", 45500d / 6240d)));
        assertTrue(t.contains("Precios al 07-12-2026"));
    }

    @Test
    void codigoDeBarrasCode128ConElCodigo() throws Exception {
        String t = texto(canasta());
        // GS k 73 (CODE128), largo, "{B" + codigo: lo que el lector leyo en la prueba en papel.
        assertTrue(t.contains("\u001DkI\u0007{B00001"));
    }

    @Test
    void sinCotizacionNoInventaUnTotal() throws Exception {
        ComboTicketEscPos.Datos d = canasta();
        d.cambioRs = null;
        d.cambioDs = 0d;
        String t = texto(d);
        assertTrue(t.contains("Total Rs:" + " ".repeat(32 - 9 - 1) + TicketFormato.SIN_COTIZACION));
        assertFalse(t.contains("Infinity"));
    }

    @Test
    void presentacionSinPrecioCuentaCero() throws Exception {
        ComboTicketEscPos.Datos d = canasta();
        d.items.add(item("MONO ROJO", 1, null));
        String t = texto(d);
        assertTrue(t.contains("1 x sin precio"));
        assertTrue(t.contains("45.500"));
    }

    @Test
    void anchoDeBarraSegunLargoDelCodigo() {
        assertEquals(3, ComboTicketEscPos.anchoModulo("00001"));
        assertEquals(3, ComboTicketEscPos.anchoModulo("CANASTA1"));
        assertEquals(2, ComboTicketEscPos.anchoModulo("NAVIDAD-2026-A"));
    }

    @Test
    void cantidadDeBalanzaConDecimales() {
        assertEquals("2", ComboTicketEscPos.cantidad(2d));
        assertEquals("1,25", ComboTicketEscPos.cantidad(1.25));
    }
}
