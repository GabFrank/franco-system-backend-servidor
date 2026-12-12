package com.franco.dev.convenio;

/**
 * Forma canónica de un documento para cruzar personas entre empresas (#746).
 * <ul>
 *   <li>CI: solo dígitos, sin ceros a la izquierda ("1.234.567" → "1234567").</li>
 *   <li>RUC: dígitos del número + "-" + DV ("80012345 - 6" → "80012345-6"). Sin DV no es un RUC válido.</li>
 *   <li>OTRO: sin espacios ni puntos, en mayúsculas.</li>
 * </ul>
 * El tipo es parte de la clave: un RUC con DV nunca se confunde con la CI de otra persona (por eso #632 no
 * normaliza el CI a dígitos sin mirar el tipo).
 */
public final class DocumentoCanonico {

    private DocumentoCanonico() {
    }

    public static String de(String tipoDoc, String documento) {
        if (documento == null || documento.trim().isEmpty()) throw new IllegalArgumentException("Documento vacío");
        String tipo = tipoDoc == null ? "" : tipoDoc.trim().toUpperCase();
        switch (tipo) {
            case "CI": {
                String limpio = documento.replaceAll("[\\s.]", "");
                if (!limpio.matches("\\d+")) throw new IllegalArgumentException("CI inválida: " + documento);
                return limpio.replaceFirst("^0+(?=.)", "");
            }
            case "RUC": {
                String[] partes = documento.trim().split("\\s*-\\s*");
                if (partes.length != 2) throw new IllegalArgumentException("RUC sin DV: " + documento);
                String num = partes[0].replaceAll("[\\s.]", "");
                String dv = partes[1].trim();
                if (!num.matches("\\d+") || !dv.matches("\\d")) throw new IllegalArgumentException("RUC inválido: " + documento);
                return num.replaceFirst("^0+(?=.)", "") + "-" + dv;
            }
            case "OTRO":
                return documento.replaceAll("[\\s.]", "").toUpperCase();
            default:
                throw new IllegalArgumentException("Tipo de documento desconocido: " + tipoDoc);
        }
    }
}
