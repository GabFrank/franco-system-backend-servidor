package com.franco.dev.service.financiero;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Una caja del PDV que no tiene retiros, tal como la ve el diálogo «Ingresar retiro de PDV»: cerrada y sin
 * ingresar todavía, o ya ingresada sin retiro. Los datos del ingreso ({@code cajaVirtualNombre} en adelante)
 * son null mientras no se ingresó. {@code abierta} con ingreso = se reabrió después de cargarla.
 */
@Getter
@Setter
public class CajaSinRetiroDto {

    private Long cajaId;
    private Long sucursalId;
    private String sucursalNombre;
    private String cajero;
    private LocalDateTime fechaCierre;
    private Boolean abierta;
    private String cajaVirtualNombre;
    private String usuario;
    private LocalDateTime ingresadoEn;
    private Double montoGs;
    private Double montoRs;
    private Double montoDs;
}
