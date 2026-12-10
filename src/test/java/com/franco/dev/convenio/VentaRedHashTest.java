package com.franco.dev.convenio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class VentaRedHashTest {

    private static final String U = "0b6f3c1e-8a2d-4d4f-9c51-3f2a7d9e1b10";

    private static String h(int version, BigDecimal monto, String periodo, boolean fuera) {
        return VentaRedHash.venta(U, version, "80000001-1", "80000002-2", "210", "CI", "1234567", " Juan Pérez ", "13-998",
                "998", 13L, OffsetDateTime.parse("2026-12-31T23:59:59-03:00"), periodo, fuera, "PYG", monto);
    }

    @Test
    void periodoYFechaEnHoraDeAsuncion() {
        // 02:59:59 UTC del 1/1 = 23:59:59 del 31/12 en Asunción: sigue en diciembre.
        OffsetDateTime f = OffsetDateTime.parse("2027-01-01T02:59:59Z");
        assertEquals("2026-12", VentaRedHash.periodoDe(f));
        assertEquals("2026-12-31T23:59:59-03:00", VentaRedHash.fecha(f));
        assertEquals("2027-01", VentaRedHash.periodoDe(OffsetDateTime.parse("2027-01-01T03:00:00Z")));
        assertEquals("2027-01", VentaRedHash.siguiente("2026-12"));
    }

    @Test
    void huellaEstableYSensibleACadaCampo() {
        String base = h(1, new BigDecimal("150000"), "2026-12", false);
        assertEquals(base, h(1, new BigDecimal("150000"), "2026-12", false));
        // El nombre va con trim y NFC: con o sin espacios da lo mismo.
        assertEquals(base, VentaRedHash.venta(U.toUpperCase(), 1, "80000001-1", "80000002-2", "210", "CI", "1234567", "Juan Pérez",
                "13-998", "998", 13L, OffsetDateTime.parse("2027-01-01T02:59:59Z"), "2026-12", false, "pyg", new BigDecimal("150000")));
        assertNotEquals(base, h(2, new BigDecimal("150000"), "2026-12", false));
        assertNotEquals(base, h(1, new BigDecimal("150001"), "2026-12", false));
        assertNotEquals(base, h(1, new BigDecimal("150000"), "2027-01", true));
    }

    @Test
    void huellaDelCierreNoDependeDelOrden() {
        Map<String, Object> a = Map.of("ventaUuid", "b", "version", 1, "estado", "VIGENTE", "monto", "100");
        Map<String, Object> b = Map.of("ventaUuid", "a", "version", 2, "estado", "NO_DESCONTAR", "monto", "50");
        List<Map<String, Object>> sinAjustes = Collections.emptyList();
        String x = VentaRedHash.cierre("c", 1, "1", "2", "2026-12", new BigDecimal("150"), List.of(a, b), sinAjustes);
        assertEquals(x, VentaRedHash.cierre("c", 1, "1", "2", "2026-12", new BigDecimal("150"), List.of(b, a), sinAjustes));
        assertNotEquals(x, VentaRedHash.cierre("c", 2, "1", "2", "2026-12", new BigDecimal("150"), List.of(a, b), sinAjustes));
    }
}
