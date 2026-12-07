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
    private List<ComboItemInput> items;
    private List<Long> sucursalIds;
}
