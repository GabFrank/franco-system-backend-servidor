package com.franco.dev.graphql.rrhh.input;

import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import lombok.Data;

/** No lleva funcionario: sale de la sesion. Fechas en yyyy-MM-dd. */
@Data
public class SolicitudFuncionarioInput {
    private SolicitudFuncionarioTipo tipo;
    private String detalle;
    private String fechaDesde;
    private String fechaHasta;
}
