package com.franco.dev.service.grafico.excel;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class GraficoExcelFiltrosContext {
    String titulo;
    String filtroAnhos;
    String filtroMeses;
    String filtroRangoDias;
    String filtroSucursales;
    String filtroExtra;
    /** Formato de los montos; entero salvo en una moneda con decimales (#807). */
    @Builder.Default
    String patronMonto = "#,##0";
}
