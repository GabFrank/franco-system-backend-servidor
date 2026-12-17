package com.franco.dev.service.rrhh.dto;

import lombok.Data;

import java.util.List;

/** Datos del funcionario de la sesion, y cuales le faltan para pedir un vale. */
@Data
public class MisDatosMobileDto {
    private String documento;
    /** yyyy-MM-dd */
    private String nacimiento;
    private String sexo;
    private String direccion;
    private String telefono;
    private String ubicacionUrl;
    private List<String> faltantes;
}
