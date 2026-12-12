package com.franco.dev.convenio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Huellas canónicas (v1) de la red venta por venta (#746 F4 v2). Las dos empresas las calculan igual; si al recibir no
 * coincide, es un error permanente. Montos en guaraníes enteros, fechas con zona -03:00 a segundos, nulos como vacío y
 * textos con trim y NFC. Ver docs/convenios/contrato-venta.md.
 */
public final class VentaRedHash {

    public static final ZoneId ZONA = ZoneId.of("America/Asuncion");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");

    private VentaRedHash() {
    }

    /** Fecha canónica: zona de Asunción (-03:00), truncada a segundos. */
    public static String fecha(OffsetDateTime f) {
        return f.atZoneSameInstant(ZONA).truncatedTo(ChronoUnit.SECONDS).format(ISO);
    }

    /** Período (YYYY-MM) del mes de la fecha, en hora de Asunción. */
    public static String periodoDe(OffsetDateTime f) {
        return f.atZoneSameInstant(ZONA).toLocalDate().toString().substring(0, 7);
    }

    public static String monto(BigDecimal m) {
        return m.setScale(0, RoundingMode.UNNECESSARY).toPlainString();
    }

    static String texto(String t) {
        return t == null ? "" : Normalizer.normalize(t.trim(), Normalizer.Form.NFC);
    }

    /** Huella de una venta en una versión: cambia con el monto, el período y cada dato que ve la empleadora. */
    public static String venta(String uuid, int version, String rucVendedora, String rucEmpleadora, String idRemoto,
                               String tipoDoc, String documento, String nombre, String ventaIdOrigen,
                               String comprobante, Long sucursalId, OffsetDateTime fecha, String periodo,
                               boolean fueraTermino, String monedaIso, BigDecimal monto) {
        return sha256(String.join("|", "v1", uuid.toLowerCase(), String.valueOf(version), texto(rucVendedora),
                texto(rucEmpleadora), texto(idRemoto), texto(tipoDoc), texto(documento), texto(nombre),
                texto(ventaIdOrigen), texto(comprobante), sucursalId == null ? "" : sucursalId.toString(), fecha(fecha),
                periodo, String.valueOf(fueraTermino), monedaIso.toUpperCase(), monto(monto)));
    }

    /**
     * Huella del cierre: cabecera más una línea por venta (uuid|version|estado|monto) y por ajuste (uuid|monto),
     * ordenadas por uuid.
     */
    public static String cierre(String uuid, int version, String rucVendedora, String rucEmpleadora, String periodo,
                                BigDecimal total, List<Map<String, Object>> ventas, List<Map<String, Object>> ajustes) {
        return sha256(cierreCanon(uuid, version, rucVendedora, rucEmpleadora, periodo, total, ventas, ajustes));
    }

    private static String cierreCanon(String uuid, int version, String rucVendedora, String rucEmpleadora, String periodo,
                                      BigDecimal total, List<Map<String, Object>> ventas, List<Map<String, Object>> ajustes) {
        StringBuilder sb = new StringBuilder(String.join("|", "v1", uuid.toLowerCase(), String.valueOf(version),
                texto(rucVendedora), texto(rucEmpleadora), periodo, monto(total)));
        for (String l : ventas.stream().map(v -> String.join("|", String.valueOf(v.get("ventaUuid")).toLowerCase(),
                        String.valueOf(v.get("version")), String.valueOf(v.get("estado")), monto(new BigDecimal(String.valueOf(v.get("monto"))))))
                .sorted().collect(Collectors.toList()))
            sb.append('\n').append(l);
        for (String l : ajustes.stream().map(a -> String.join("|", String.valueOf(a.get("ajusteUuid")).toLowerCase(),
                        monto(new BigDecimal(String.valueOf(a.get("monto"))))))
                .sorted().collect(Collectors.toList()))
            sb.append('\n').append(l);
        return sb.toString();
    }

    /** Cierre con saldo negativo de un cierre anterior: solo si hay saldo se agrega la línea (sin saldo, la huella no cambia). */
    public static String cierre(String uuid, int version, String rucVendedora, String rucEmpleadora, String periodo,
                                BigDecimal total, List<Map<String, Object>> ventas, List<Map<String, Object>> ajustes,
                                String cierreAnteriorUuid, BigDecimal saldoAnterior) {
        if (saldoAnterior == null || saldoAnterior.signum() == 0)
            return cierre(uuid, version, rucVendedora, rucEmpleadora, periodo, total, ventas, ajustes);
        String base = cierreCanon(uuid, version, rucVendedora, rucEmpleadora, periodo, total, ventas, ajustes);
        return sha256(base + "\nsaldo|" + cierreAnteriorUuid.toLowerCase() + "|" + monto(saldoAnterior));
    }

    static String sha256(String canon) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Siguiente período (YYYY-MM). */
    public static String siguiente(String periodo) {
        return java.time.YearMonth.parse(periodo).plusMonths(1).toString();
    }

    public static OffsetDateTime ahora() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }
}
