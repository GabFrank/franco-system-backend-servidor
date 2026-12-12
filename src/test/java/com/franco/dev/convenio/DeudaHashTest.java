package com.franco.dev.convenio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Hash canónico de la deuda entre empresas (#746 F2a). */
class DeudaHashTest {

    private static final String U = "6f1c2a1e-0000-4000-8000-000000000001";
    private static final LocalDate D = LocalDate.of(2026, 12, 8);

    private static String h(String tipo, String acr, String deu, String iso, String monto, LocalDate venc, Integer cuotas,
                            String interes, String concepto) {
        return DeudaHash.calcular(U, tipo, acr, deu, iso, new BigDecimal(monto), D, venc, cuotas,
                interes == null ? null : new BigDecimal(interes), concepto);
    }

    @Test
    void cadaCampoCambiaElHash() {
        Set<String> hs = new HashSet<>();
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", null, null, null, "c"));
        hs.add(h("SALDO_INICIAL", "1-1", "2-2", "USD", "1500.00", null, null, null, "c"));
        hs.add(h("PRESTAMO", "2-2", "1-1", "USD", "1500.00", null, null, null, "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "BRL", "1500.00", null, null, null, "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.01", null, null, null, "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", D.plusDays(1), null, null, "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", null, 3, null, "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", null, null, "1.5", "c"));
        hs.add(h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", null, null, null, "d"));
        assertEquals(9, hs.size());
    }

    @Test
    void escalaYConceptoSonCanonicos() {
        // 1500 y 1500.00 en USD; concepto con espacios y con «é» compuesta o descompuesta: mismo hash.
        assertEquals(h("PRESTAMO", "1-1", "2-2", "USD", "1500", null, null, "1.5", " Préstamo "),
                h("PRESTAMO", "1-1", "2-2", "USD", "1500.00", null, null, "1.5000", "Préstamo"));
        assertEquals(64, h("SALDO_INICIAL", "1-1", "2-2", "PYG", "2086121", null, null, null, "x").length());
    }

    @Test
    void montoConMasDecimalesQueLaMonedaSeRechaza() {
        assertThrows(IllegalArgumentException.class, () -> DeudaHash.montoValido(new BigDecimal("100.5"), "PYG"));
        assertThrows(IllegalArgumentException.class, () -> DeudaHash.montoValido(new BigDecimal("1.001"), "USD"));
        assertThrows(IllegalArgumentException.class, () -> DeudaHash.montoValido(BigDecimal.ZERO, "PYG"));
        assertEquals(new BigDecimal("1.50"), DeudaHash.montoValido(new BigDecimal("1.5"), "USD"));
        assertEquals(new BigDecimal("100"), DeudaHash.montoValido(new BigDecimal("100.00"), "PYG"));
    }

    @Test
    void errorPermanenteSeReconoce() {
        assertTrue(ConvenioErrorPermanente.es("La empresa par respondió con error: " + new ConvenioErrorPermanente("x").getMessage()));
        assertFalse(ConvenioErrorPermanente.es("Todavía no tengo la deuda; reintentar"));
    }
}
