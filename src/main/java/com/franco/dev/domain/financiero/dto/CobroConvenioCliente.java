package com.franco.dev.domain.financiero.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/** Un cliente en el cobro por grupo de convenio (#735): su deuda abierta y, en el cobro, las ventas que se cobraron. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CobroConvenioCliente {
    private Long clienteId;
    private String nombre;
    private String documento;
    private Boolean principal;
    private Integer cantidadVentas;
    private Double deuda;
    private List<VentaCreditoRef> ventas = new ArrayList<>();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class VentaCreditoRef {
        private Long id;
        private Long sucursalId;
    }
}
