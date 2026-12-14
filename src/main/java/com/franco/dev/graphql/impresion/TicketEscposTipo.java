package com.franco.dev.graphql.impresion;

/** Que comprobante genera {@link TicketEscposGraphQL#ticketEscpos} en el central. */
public enum TicketEscposTipo {
    /** Una factura legal (id + sucursal). Igual que "Reimprimir" de la lista de facturas. */
    FACTURA,
    /** El balance de cierre de una caja (id + sucursal). Igual que "Imprimir Cierre". */
    BALANCE,
    /** Una venta (id + sucursal): su factura si la tiene, si no su ticket. Igual que reimprimirVenta. */
    VENTA,
    /** El ticket de un combo (id; la sucursal no se usa): para pegar en la canasta. */
    COMBO,
    /** Una venta a crédito (id + sucursal): el pagaré. Igual que "Imprimir" de la lista de ventas a crédito. */
    VENTA_CREDITO
}
