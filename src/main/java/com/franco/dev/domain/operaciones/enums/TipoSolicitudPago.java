package com.franco.dev.domain.operaciones.enums;

public enum TipoSolicitudPago {
    COMPRA,   // For payment requests related to purchases
    GASTO,    // For payment requests related to expenses
    RRHH,     // For payment requests related to human resources
    PRESTAMO, // Préstamo entre empresas de la red de convenios (#746); se gestiona solo desde convenio
    CONVENIO  // Saldo o cierre de convenio con otra empresa (#746); se gestiona solo desde convenio
} 