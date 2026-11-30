package com.franco.dev.graphql.personas.resolver;

import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.domain.personas.Role;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.configuracion.InicioSesionService;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.RoleService;
import com.franco.dev.service.personas.UsuarioRoleService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.kickstart.tools.GraphQLResolver;
import com.franco.dev.graphql.personas.PersonaGraphQL;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class UsuarioResolver implements GraphQLResolver<Usuario> {

    @Autowired
    private PersonaService personaService;

    @Autowired
    private UsuarioService service;

    @Autowired
    private RoleService roleService;

    @Autowired
    private UsuarioRoleService usuarioRoleService;

    @Autowired
    private InicioSesionService inicioSesionService;

    @Autowired
    private Environment env;

    @Autowired
    private TesoreriaSecurityService seg;

    /** Ver `UsuarioGraphQL#lecturasRestringidas`. */
    @Value("${personas.lecturas.restringidas:false}")
    private boolean lecturasRestringidas;

    /** Con el control prendido, los roles y la sesión abierta de otro usuario solo con rol de lectura; si no, null. */
    private boolean puedeVerDatosDe(Usuario u) {
        if (!lecturasRestringidas) return true;
        Usuario yo = seg.currentUsuario();
        if (yo != null && u.getId() != null && u.getId().equals(yo.getId())) return true;
        return seg.hasAnyRole(PersonaGraphQL.ROLES_LECTURA_PERSONAS);
    }

    public List<String> roles(Usuario u) {
        if (!puedeVerDatosDe(u)) return null;
        List<Role> roleList = roleService.findByUsuarioId(u.getId());
        List<String> roleStringList = new ArrayList<>();
        for (Role r : roleList) {
            roleStringList.add(r.getNombre());
        }
        return roleStringList;
    }

    public InicioSesion inicioSesion(Usuario u) {
        if (!puedeVerDatosDe(u)) return null;
        Page<InicioSesion> inicioSesionPage = inicioSesionService.findByUsuarioIdAndHoraFinIsNul(u.getId(), null,
                PageRequest.of(0, 10));
        if (inicioSesionPage.getNumberOfElements() > 0) {
            return inicioSesionPage.getContent().get(0);
        } else {
            return null;
        }
    }
}
