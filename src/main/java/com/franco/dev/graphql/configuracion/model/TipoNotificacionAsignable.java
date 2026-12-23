package com.franco.dev.graphql.configuracion.model;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Un aviso que RRHH puede asignar a un cargo, con su nombre para mostrar. */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class TipoNotificacionAsignable {
    private String tipo;
    private String nombre;
}
