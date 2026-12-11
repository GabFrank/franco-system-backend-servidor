package com.franco.dev.convenio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** #746 F4 v2: reglas puras de la red venta por venta (período con zona -03:00 y reparto del descuento entre pares). */
class VentaRedReglasTest {

    // ---------------------------------------------------------------- período y fuera de término

    @Test
    void periodoEnElBordeDeMesConZonaAsuncion() {
        assertEquals("2026-12", VentaRedHash.periodoDe(OffsetDateTime.parse("2026-12-31T23:59:59-03:00")));
        assertEquals("2027-01", VentaRedHash.periodoDe(OffsetDateTime.parse("2027-01-01T00:00:00-03:00")));
        // El mismo instante expresado en UTC: lo que manda es la hora de Asunción, no la del servidor.
        assertEquals("2026-12", VentaRedHash.periodoDe(OffsetDateTime.parse("2027-01-01T02:59:59Z")));
        assertEquals("2027-01", VentaRedHash.periodoDe(OffsetDateTime.parse("2027-01-01T03:00:00Z")));
        // Una fecha en otra zona (por ejemplo, un servidor en UTC+1) se convierte igual.
        assertEquals("2026-12", VentaRedHash.periodoDe(OffsetDateTime.parse("2027-01-01T03:59:59+01:00")));
    }

    @Test
    void ventaGuardadaEnHoraLocalDelCentralCaeEnSuMes() {
        // Como en emitirVenta: el creado_en de la venta (hora local de Asunción) se interpreta en la zona de la red.
        for (String[] c : new String[][]{{"2026-12-31T23:59:59", "2026-12"}, {"2027-01-01T00:00:00", "2027-01"}}) {
            Timestamp ts = Timestamp.valueOf(LocalDateTime.parse(c[0]));
            OffsetDateTime f = ts.toLocalDateTime().atZone(VentaRedHash.ZONA).toOffsetDateTime();
            assertEquals(c[1], VentaRedHash.periodoDe(f), c[0]);
            assertEquals("-03:00", f.getOffset().toString(), c[0]);
        }
    }

    @Test
    void fueraDeTerminoPasaAlPrimerMesAbierto() {
        assertEquals("2027-01", VentaRedHash.siguiente("2026-12"));
        assertEquals("2026-12", VentaRedHash.siguiente("2026-11"));
        // Regla de emitirVenta: mientras el período esté cerrado, pasa al siguiente y queda «fuera de término».
        java.util.Set<String> cerrados = java.util.Set.of("2026-11", "2026-12");
        String p = VentaRedHash.periodoDe(OffsetDateTime.parse("2026-11-30T23:59:59-03:00"));
        boolean fuera = false;
        while (cerrados.contains(p)) {
            p = VentaRedHash.siguiente(p);
            fuera = true;
        }
        assertEquals("2027-01", p);
        assertTrue(fuera);
    }

    @Test
    void lafechaViajaConZonaExplicitaYLaHuellaCambiaConElPeriodo() {
        OffsetDateTime f = OffsetDateTime.parse("2026-12-31T23:59:59-03:00");
        assertTrue(VentaRedHash.fecha(f).endsWith("-03:00"), VentaRedHash.fecha(f));
        String a = VentaRedHash.venta("u", 1, "1", "2", "9", "CI", "1", "N", "1-1", "1", 1L, f, "2026-12", false, "PYG", new BigDecimal("1000"));
        String b = VentaRedHash.venta("u", 1, "1", "2", "9", "CI", "1", "N", "1-1", "1", 1L, f, "2027-01", true, "PYG", new BigDecimal("1000"));
        assertNotEquals(a, b, "una copia con otro período no puede dar la misma huella");
        String c = VentaRedHash.venta("u", 2, "1", "2", "9", "CI", "1", "N", "1-1", "1", 1L, f, "2026-12", false, "PYG", new BigDecimal("1000"));
        assertNotEquals(a, c, "la versión va en la huella");
    }

    // ---------------------------------------------------------------- reparto entre pares (tope y prioridad)

    /** Descuentos con las ventas pendientes fijas, sin base. */
    private static VentaRedDescuentos con(List<Map<String, Object>> pendientes) {
        return new VentaRedDescuentos(null, null) {
            @Override
            List<Map<String, Object>> pendientes(Long funcionarioId, String periodo, String liqTipo, Long liqId) {
                return pendientes;
            }
        };
    }

    private static Map<String, Object> v(long par, String nombre, String fecha, long remanente) {
        Map<String, Object> m = new HashMap<>();
        m.put("empresa_par_id", par);
        m.put("par", nombre);
        m.put("fecha", Timestamp.valueOf(LocalDateTime.parse(fecha)));
        m.put("remanente", BigDecimal.valueOf(remanente));
        return m;
    }

    /** Las pendientes llegan ordenadas por fecha (así las trae la consulta), mezclando pares. */
    private static List<Map<String, Object>> mezcla() {
        List<Map<String, Object>> l = new ArrayList<>();
        l.add(v(2, "Farmacia", "2026-12-02T10:00:00", 100000));
        l.add(v(3, "Don Franco", "2026-12-05T21:00:00", 80000));
        l.add(v(2, "Farmacia", "2026-12-20T10:00:00", 50000));
        l.add(v(3, "Don Franco", "2026-12-28T13:00:00", 40000));
        return l;
    }

    @Test
    void sinTopeUnaLineaPorParConElTotal() {
        List<VentaRedDescuentos.Linea> plan = con(mezcla()).planificar(1L, "2026-12", new BigDecimal("1000000"), "MENSUAL", 1L);
        assertEquals(2, plan.size());
        assertEquals(2L, plan.get(0).parId);
        assertEquals("COMPRAS EN Farmacia - 2026-12", plan.get(0).descripcion);
        assertEquals(0, plan.get(0).monto.compareTo(new BigDecimal("150000")));
        assertEquals(3L, plan.get(1).parId);
        assertEquals("COMPRAS EN Don Franco - 2026-12", plan.get(1).descripcion);
        assertEquals(0, plan.get(1).monto.compareTo(new BigDecimal("120000")));
    }

    @Test
    void conTopeParcialEntraPorFechaSinImportarLaEmpresa() {
        // Disponible 200.000: Farmacia 02/12 (100.000) + Don Franco 05/12 (80.000) + 20.000 de Farmacia 20/12; Don Franco 28/12 no entra.
        List<VentaRedDescuentos.Linea> plan = con(mezcla()).planificar(1L, "2026-12", new BigDecimal("200000"), "MENSUAL", 1L);
        assertEquals(2, plan.size());
        assertEquals(0, plan.get(0).monto.compareTo(new BigDecimal("120000")), "Farmacia");
        assertEquals(0, plan.get(1).monto.compareTo(new BigDecimal("80000")), "Don Franco");
        BigDecimal suma = plan.stream().map(x -> x.monto).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, suma.compareTo(new BigDecimal("200000")), "nunca pasa del tope");
    }

    @Test
    void topeMenorQueLaPrimeraVentaSoloEntraEsaEmpresa() {
        List<VentaRedDescuentos.Linea> plan = con(mezcla()).planificar(1L, "2026-12", new BigDecimal("60000"), "MENSUAL", 1L);
        assertEquals(1, plan.size());
        assertEquals(2L, plan.get(0).parId);
        assertEquals(0, plan.get(0).monto.compareTo(new BigDecimal("60000")));
    }

    @Test
    void sinDisponibleONegativoNoDescuentaNada() {
        assertTrue(con(mezcla()).planificar(1L, "2026-12", BigDecimal.ZERO, "MENSUAL", 1L).isEmpty());
        assertTrue(con(mezcla()).planificar(1L, "2026-12", new BigDecimal("-5000"), "MENSUAL", 1L).isEmpty());
        assertTrue(con(mezcla()).planificar(1L, "2026-12", null, "MENSUAL", 1L).isEmpty());
    }

    @Test
    void liquidacionFinalSinPeriodoNoAgregaSufijo() {
        List<VentaRedDescuentos.Linea> plan = con(mezcla()).planificar(1L, null, new BigDecimal("1000000"), "FINAL", 1L);
        assertEquals("COMPRAS EN Farmacia", plan.get(0).descripcion);
    }
}
