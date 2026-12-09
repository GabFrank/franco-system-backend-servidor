package com.franco.dev.convenio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Hash canónico (v1) de un lote de cierre mensual (#746 F4) y cálculo del corte. Las dos empresas lo calculan igual
 * a partir de los mismos datos (los que viajan en LOTE_PROPUESTO); la confirmación de la empleadora solo vale con el
 * hash de la versión vigente. Orden de ítems estable por item_uuid; nulos como vacío; montos en escala 0 (PYG).
 */
public final class LoteHash {

    private LoteHash() {
    }

    /** Un renglón tal como viaja y se hashea. */
    public static final class Item {
        public final String itemUuid, tipo, idRemoto, documento, nombre, ajusteDe;
        public final Long ventaCreditoId, sucursalId, cuotaId, cuotaSucursalId;
        public final LocalDateTime fechaVenta;
        public final BigDecimal monto;

        public Item(String itemUuid, String tipo, String idRemoto, String documento, String nombre, Long ventaCreditoId,
                    Long sucursalId, Long cuotaId, Long cuotaSucursalId, LocalDateTime fechaVenta, BigDecimal monto,
                    String ajusteDe) {
            this.itemUuid = itemUuid;
            this.tipo = tipo;
            this.idRemoto = idRemoto;
            this.documento = documento;
            this.nombre = nombre;
            this.ventaCreditoId = ventaCreditoId;
            this.sucursalId = sucursalId;
            this.cuotaId = cuotaId;
            this.cuotaSucursalId = cuotaSucursalId;
            this.fechaVenta = fechaVenta;
            this.monto = monto;
            this.ajusteDe = ajusteDe;
        }
    }

    public static String calcular(String uuid, int version, String rucAcreedora, String rucEmpleadora, String tipo,
                                  String periodo, LocalDateTime inicio, LocalDateTime corte, String monedaIso,
                                  BigDecimal total, List<Item> items) {
        List<Item> orden = new ArrayList<>(items);
        orden.sort(Comparator.comparing(i -> i.itemUuid));
        StringBuilder sb = new StringBuilder();
        sb.append(String.join("|", "v1", uuid, String.valueOf(version), rucAcreedora, rucEmpleadora, tipo, periodo,
                inicio.toString(), corte.toString(), monedaIso.toUpperCase(), escala0(total)));
        for (Item i : orden) {
            sb.append('\n').append(String.join("|", i.itemUuid, i.tipo, s(i.idRemoto), s(i.documento),
                    DeudaHash.concepto(i.nombre), s(i.ventaCreditoId), s(i.sucursalId), s(i.cuotaId), s(i.cuotaSucursalId),
                    i.fechaVenta == null ? "" : i.fechaVenta.toString(), escala0(i.monto), s(i.ajusteDe)));
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : h) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Corte exclusivo del período: 00:00 del día siguiente al día de corte (Asunción; las fechas de venta se guardan en
     * hora local). Día NULL o mayor que el largo del mes → último día del mes (31 en febrero → 28/29).
     */
    public static LocalDateTime corte(String periodo, Integer diaCorte) {
        YearMonth ym = YearMonth.parse(periodo);
        int dia = diaCorte == null ? ym.lengthOfMonth() : Math.min(diaCorte, ym.lengthOfMonth());
        return ym.atDay(dia).plusDays(1).atStartOfDay();
    }

    /** Inicio del período: el corte del mes anterior, nunca antes de inicio_red. */
    public static LocalDateTime inicio(String periodo, Integer diaCorte, LocalDate inicioRed) {
        LocalDateTime anterior = corte(YearMonth.parse(periodo).minusMonths(1).toString(), diaCorte);
        LocalDateTime red = inicioRed.atStartOfDay();
        return red.isAfter(anterior) ? red : anterior;
    }

    private static String escala0(BigDecimal v) {
        return v.setScale(0, RoundingMode.UNNECESSARY).toPlainString();
    }

    private static String s(Object o) {
        return o == null ? "" : o.toString();
    }
}
