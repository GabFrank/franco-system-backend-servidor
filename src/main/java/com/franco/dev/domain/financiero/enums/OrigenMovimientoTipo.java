package com.franco.dev.domain.financiero.enums;

/**
 * Origen (dominio dueño) de un {@code MovimientoCajaVirtual}. Se persiste como
 * varchar (EnumType.STRING), no como enum de Postgres, para poder agregar valores
 * sin migración de tipo. Habilita el **bloqueo de anulación cross-módulo**: un
 * movimiento con origen distinto de {@link #MANUAL} solo se anula desde su módulo
 * dueño, nunca directamente desde la caja mayor.
 */
public enum OrigenMovimientoTipo {
    /** Movimiento operado directo en tesorería (ingreso/egreso/ajuste/transferencia manual). Anulable desde la caja. */
    MANUAL,
    /** Contra-movimiento de anulación (referencia al original). */
    ANULACION,
    // --- RRHH ---
    RRHH_VALE,
    RRHH_PRESTAMO,
    RRHH_AGUINALDO,
    RRHH_LIQUIDACION_SUELDO,
    RRHH_LIQUIDACION_FINAL,
    // --- Financiero / operaciones (se usan en fases posteriores) ---
    RETIRO_CAJA,
    VENTA_CREDITO_COBRO,
    DEVOLUCION,
    GASTO,
    ENTRADA_VARIA,
    OPERACION_FINANCIERA,
    PAGO_CPP,
    CHEQUE,
    ACREDITACION_POS,
    /** Ingreso/egreso de un maletín en la caja mayor (recaudación física que llega/sale en el maletín).
     *  Se opera manualmente en tesorería, por eso es anulable directamente desde la caja mayor. */
    MALETIN,
    /** Ingreso con el que se devuelve lo que sobró de un egreso (origenId = el egreso). Anulable desde la
     *  caja mayor: al anularlo, el egreso vuelve a tener pendiente. */
    VUELTO,
    /** Efectivo de una caja del PDV que cerró sin retiros (origenId = la caja, origenSucursalId = su sucursal):
     *  lo carga tesorería con los montos que llegaron. Anulable desde la caja mayor, todas sus monedas juntas. */
    CAJA_SIN_RETIRO,
    /** Plata de una deuda con otra empresa de la red de convenios (#746 F2b; origenId = convenio.deuda_movimiento).
     *  No se anula desde la caja ni el banco: se anula o se devuelve desde la red, para que las dos empresas queden
     *  iguales. */
    CONVENIO
}
