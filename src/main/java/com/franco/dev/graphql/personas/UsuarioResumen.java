package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Lo que un buscador necesita para elegir un usuario. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UsuarioResumen {
    private Long id;
    private String nickname;
    private Boolean activo;
    private PersonaResumen persona;

    public static UsuarioResumen de(Usuario u) {
        return u == null ? null : new UsuarioResumen(u.getId(), u.getNickname(), u.getActivo(), PersonaResumen.de(u.getPersona()));
    }
}
