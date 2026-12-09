package com.franco.dev.convenio;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoteHashTest {

    private static LoteHash.Item item(String uuid, long monto) {
        return new LoteHash.Item(uuid, "CONSUMO", "210", "6228961", "IT ANA", 5L, 1L, 7L, 1L,
                LocalDateTime.of(2026, 11, 3, 10, 0), BigDecimal.valueOf(monto), null);
    }

    private static String hash(List<LoteHash.Item> items, LocalDateTime corte, long total) {
        return LoteHash.calcular("u-1", 1, "80022222-2", "80011111-1", "MENSUAL", "2026-11",
                LocalDateTime.of(2026, 11, 1, 0, 0), corte, "PYG", BigDecimal.valueOf(total), items);
    }

    @Test
    void ordenEstableYSensibleACorteTotalEItems() {
        LocalDateTime corte = LocalDateTime.of(2026, 12, 1, 0, 0);
        String h = hash(Arrays.asList(item("a", 100), item("b", 50)), corte, 150);
        assertEquals(h, hash(Arrays.asList(item("b", 50), item("a", 100)), corte, 150), "el orden de llegada no cambia el hash");
        assertNotEquals(h, hash(Arrays.asList(item("a", 100), item("b", 50)), corte.plusDays(1), 150));
        assertNotEquals(h, hash(Arrays.asList(item("a", 100), item("b", 50)), corte, 151));
        assertNotEquals(h, hash(Arrays.asList(item("a", 100), item("b", 51)), corte, 150));
        assertNotEquals(h, hash(Collections.singletonList(item("a", 100)), corte, 150));
    }

    @Test
    void corteExclusivoYDiaMayorAlMes() {
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), LoteHash.corte("2026-11", null));
        assertEquals(LocalDateTime.of(2027, 3, 1, 0, 0), LoteHash.corte("2027-02", 31), "31 en febrero → último día");
        assertEquals(LocalDateTime.of(2026, 11, 26, 0, 0), LoteHash.corte("2026-11", 25));
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0), LoteHash.inicio("2026-12", null, LocalDate.of(2026, 11, 15)));
        assertEquals(LocalDateTime.of(2026, 11, 15, 0, 0), LoteHash.inicio("2026-11", null, LocalDate.of(2026, 11, 15)));
    }
}
