package com.franco.dev.service.impresion;

import com.franco.dev.domain.financiero.FormaPago;
import com.franco.dev.domain.financiero.Moneda;

/**
 * Abreviaturas de moneda y forma de pago del ticket de 58 mm, con el mismo mapeo que el filial
 * ({@code Moneda.getAbreviatura()} / {@code FormaPago.getAbreviatura()} alla). En el central no van en las
 * entidades para no cambiar como se serializan.
 */
public final class AbreviaturaTicket {

    private AbreviaturaTicket() {
    }

    /** "Gs", "Rs", "Us" o las tres primeras letras de la denominacion; "?" sin moneda. */
    public static String de(Moneda moneda) {
        String d = moneda != null && moneda.getDenominacion() != null ? moneda.getDenominacion().trim() : "";
        switch (d) {
            case "GUARANI":
                return "Gs";
            case "REAL":
                return "Rs";
            case "DOLAR":
                return "Us";
            default:
                return d.isEmpty() ? "?" : d.substring(0, Math.min(3, d.length()));
        }
    }

    /** "E", "T", "TJ", "CH", "C" o las dos primeras letras de la descripcion; "?" sin forma de pago. */
    public static String de(FormaPago formaPago) {
        String d = formaPago != null && formaPago.getDescripcion() != null ? formaPago.getDescripcion().trim() : "";
        switch (d) {
            case "EFECTIVO":
                return "E";
            case "TRANSFERENCIA":
                return "T";
            case "TARJETA":
                return "TJ";
            case "CHEQUE":
                return "CH";
            case "CONVENIO":
                return "C";
            default:
                return d.isEmpty() ? "?" : d.substring(0, Math.min(2, d.length()));
        }
    }

    /**
     * Codigo ISO de una moneda: {@code codigo_iso} si esta cargado, si no deducido de la denominacion. Tambien
     * acepta un texto suelto, como {@code factura_legal.moneda_extranjera} ("USD" o "DOLAR"). null si no se sabe.
     */
    public static String iso(Moneda moneda) {
        if (moneda == null) return null;
        if (moneda.getCodigoIso() != null && !moneda.getCodigoIso().trim().isEmpty()) {
            return moneda.getCodigoIso().trim().toUpperCase();
        }
        return iso(moneda.getDenominacion());
    }

    public static String iso(String texto) {
        if (texto == null) return null;
        String d = texto.trim().toUpperCase();
        if (d.isEmpty()) return null;
        if (d.length() == 3 && d.chars().allMatch(Character::isLetter)) return d;
        if (d.contains("GUARAN")) return "PYG";
        if (d.contains("DOLAR") || d.contains("DÓLAR")) return "USD";
        if (d.contains("REAL")) return "BRL";
        if (d.contains("PESO ARG") || d.equals("PESO") || d.contains("ARGENTIN")) return "ARS";
        if (d.contains("EURO")) return "EUR";
        return null;
    }
}
