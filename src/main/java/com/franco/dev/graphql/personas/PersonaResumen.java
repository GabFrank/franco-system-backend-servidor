package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Persona;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Lo que un buscador necesita para elegir una persona: id, nombre, apodo y el final del documento. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PersonaResumen {
    private Long id;
    private String nombre;
    private String apodo;
    /** Los últimos 3 caracteres del documento («•••456»). */
    private String documentoParcial;

    public static PersonaResumen de(Persona p) {
        return p == null ? null : new PersonaResumen(p.getId(), p.getNombre(), p.getApodo(), documentoParcial(p.getDocumento()));
    }

    static String documentoParcial(String documento) {
        if (documento == null || documento.trim().isEmpty()) return null;
        String d = documento.trim();
        return d.length() <= 3 ? "•••" : "•••" + d.substring(d.length() - 3);
    }
}
