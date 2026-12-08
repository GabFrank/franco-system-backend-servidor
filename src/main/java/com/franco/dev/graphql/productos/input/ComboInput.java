package com.franco.dev.graphql.productos.input;

import lombok.Data;

import java.util.List;

@Data
public class ComboInput {
    private Long id;
    private String codigo;
    private String descripcion;
    private Boolean activo;
    private Boolean todasSucursales;
    /** Guaranies, entero y mayor a 0; null = la suma de sus productos. */
    private Double precio;
    private List<ComboItemInput> items;
    private List<Long> sucursalIds;
}
