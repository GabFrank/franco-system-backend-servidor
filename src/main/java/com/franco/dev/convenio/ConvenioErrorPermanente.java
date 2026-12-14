package com.franco.dev.convenio;

/**
 * Error de un envío entre empresas que no se arregla reintentando (datos inválidos, tipo desconocido, emisor que no
 * corresponde). El receptor lo devuelve con el prefijo {@link #PREFIJO} y quien envía pasa el envío a ERROR sin
 * reintentos (#746).
 */
public class ConvenioErrorPermanente extends RuntimeException {

    public static final String PREFIJO = "PERMANENTE: ";

    public ConvenioErrorPermanente(String mensaje) {
        super(mensaje.startsWith(PREFIJO) ? mensaje : PREFIJO + mensaje);
    }

    public static boolean es(String mensaje) {
        return mensaje != null && mensaje.contains(PREFIJO);
    }
}
