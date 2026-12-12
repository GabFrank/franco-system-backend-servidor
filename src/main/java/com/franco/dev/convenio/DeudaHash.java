package com.franco.dev.convenio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;

/**
 * Hash canónico (v1) de una deuda entre empresas (#746 F2a): las dos empresas lo calculan igual y la confirmación
 * solo vale si coincide. Los roles van como RUC de acreedora y deudora (iguales en las dos copias), el monto en la
 * escala de la moneda, fechas ISO, nulos como vacío, interés en escala 4 y el concepto con trim y NFC.
 */
public final class DeudaHash {

    private DeudaHash() {
    }

    public static int escala(String monedaIso) {
        return "PYG".equalsIgnoreCase(monedaIso) ? 0 : 2;
    }

    /** Valida que el monto sea positivo y no tenga más decimales que la moneda; lo devuelve en su escala. */
    public static BigDecimal montoValido(BigDecimal monto, String monedaIso) {
        if (monto == null || monto.signum() <= 0) throw new IllegalArgumentException("El monto tiene que ser mayor a cero");
        try {
            return monto.setScale(escala(monedaIso), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("El monto tiene más decimales que los de la moneda " + monedaIso);
        }
    }

    public static String concepto(String c) {
        return c == null ? "" : Normalizer.normalize(c.trim(), Normalizer.Form.NFC);
    }

    public static String calcular(String uuid, String tipo, String rucAcreedora, String rucDeudora, String monedaIso,
                                  BigDecimal monto, LocalDate fechaDocumento, LocalDate fechaVencimiento,
                                  Integer cuotas, BigDecimal interes, String concepto) {
        String canon = String.join("|",
                "v1", uuid, tipo, rucAcreedora, rucDeudora, monedaIso.toUpperCase(),
                monto.setScale(escala(monedaIso), RoundingMode.UNNECESSARY).toPlainString(),
                fechaDocumento.toString(),
                fechaVencimiento == null ? "" : fechaVencimiento.toString(),
                cuotas == null ? "" : cuotas.toString(),
                interes == null ? "" : interes.setScale(4, RoundingMode.HALF_UP).toPlainString(),
                concepto(concepto));
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(canon.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
