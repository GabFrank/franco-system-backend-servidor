package com.franco.dev.domain.financiero.enums;

/**
 * Qué hacer cuando el número que se le pone a un cheque al editarlo ya lo tiene otro (issue #786). Sin indicarlo, la
 * edición se rechaza y dice qué cheque lo tiene.
 */
public enum ConflictoNumeroCheque {
    /** Anula el otro cheque (con el motivo que se indique) y el editado se queda con el número. */
    ANULAR_OTRO,
    /** Los dos cheques cambian de número entre sí. */
    INTERCAMBIAR
}
