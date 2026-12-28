package com.franco.dev.service.rrhh.dto;

import com.franco.dev.domain.general.Ciudad;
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
    private Ciudad ciudad;
    private String telefono;
    /** El de la cuenta: el del usuario o, si no tiene, el de la persona. */
    private String email;
    private String contactoEmergenciaNombre;
    private String contactoEmergenciaTelefono;
    private boolean tieneFoto;
    private String ubicacionUrl;
    private List<String> faltantes;
}
