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

    /** Vectores de referencia del contrato (docs/convenios/contrato-venta.md): Gourmet tiene que dar el mismo hex. */
    @Test
    void vectoresDeReferencia() {
        String v1 = h(1, new BigDecimal("150000"), "2026-12", false);
        String v2 = VentaRedHash.venta(U, 3, "80000001-1", "80000002-2", "210", "CI", "1234567", "Juan Pérez", "13-998", "998", null,
                OffsetDateTime.parse("2027-01-02T10:00:00-03:00"), "2027-01", true, "PYG", new BigDecimal("85000"));
        Map<String, Object> a = Map.of("ventaUuid", U, "version", 1, "estado", "VIGENTE", "monto", "150000");
        Map<String, Object> b = Map.of("ventaUuid", "1d2c3b4a-0000-4000-8000-000000000001", "version", 2, "estado", "NO_DESCONTAR", "monto", "50000");
        Map<String, Object> aj = Map.of("ajusteUuid", "9f9f9f9f-0000-4000-8000-000000000009", "ventaUuid", U, "monto", "-20000");
        String c1 = VentaRedHash.cierre("5e5e5e5e-0000-4000-8000-000000000005", 1, "80000001-1", "80000002-2", "2026-12",
                new BigDecimal("180000"), List.of(a, b), List.of(aj));
        assertEquals("476ff11223667cb0461988dafc514c44a3ab82e86d2c0a032fac272c70f41faf", v1);
        assertEquals("914bc7fdf5ab4b4f20fda36be646fff5e10400ac893139352008fde7017a13f2", v2);
        assertEquals("3aff0a044a00951dacf66a13873022eea47a05dc6b822d4b252816c31dbb985f", c1);
        // Con saldo negativo del cierre anterior (−30.000): total 150.000. Sin saldo, la huella es la de siempre.
        String c2 = VentaRedHash.cierre("5e5e5e5e-0000-4000-8000-000000000005", 1, "80000001-1", "80000002-2", "2026-12",
                new BigDecimal("150000"), List.of(a, b), List.of(aj), "4d4d4d4d-0000-4000-8000-000000000004", new BigDecimal("-30000"));
        assertEquals("bed48d64df8be6fbc1e9c14495ca58d5bfa5917f3712ccb573e8ccae402f7c24", c2);
        assertEquals(c1, VentaRedHash.cierre("5e5e5e5e-0000-4000-8000-000000000005", 1, "80000001-1", "80000002-2", "2026-12",
                new BigDecimal("180000"), List.of(a, b), List.of(aj), null, BigDecimal.ZERO));
    }
}
