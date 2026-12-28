package com.franco.dev.domain.operaciones.enums;

/**
 * Quién decidió de qué lote salió la mercadería de una venta. Null en el movimiento = sin dato (fila
 * vieja, desktop viejo o movimiento que no es venta).
 *
 * La escribe la filial. Un valor nuevo va primero acá: el central lee lo que sube por replicación.
 */
public enum OrigenAsignacionLote {
    /** El cajero marcó o tipeó el lote en el selector. */
    ELEGIDO,
    /** El cajero confirmó el lote que el selector trae marcado, sin tocarlo. */
    SUGERIDO,
    /** Había un solo lote y se asignó sin abrir el selector. */
    UNICO,
    /** El cajero cerró el selector sin elegir y asignó el sistema por FEFO. */
    AUTOMATICO,
    /** El sistema cubrió lo que faltaba sin que el cajero descartara elegir. */
    COMPLETADO
}
