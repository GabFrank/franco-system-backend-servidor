package com.franco.dev.graphql.personas;

import com.franco.dev.config.multitenant.CustomPage;
import com.franco.dev.config.multitenant.CustomPageImpl;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.service.personas.PersonaService;
import com.franco.dev.service.personas.PersonasResumenService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/** Consultas para buscadores y selectores: lo justo para elegir un usuario o una persona. */
@Component
public class PersonasResumenGraphQL implements GraphQLQueryResolver {

    private final UsuarioService usuarioService;
    private final PersonaService personaService;
    private final PersonasResumenService busqueda;
    private final UsuarioGraphQL usuarioGraphQL;
    private final com.franco.dev.service.financiero.TesoreriaSecurityService seg;

    public PersonasResumenGraphQL(UsuarioService usuarioService, PersonaService personaService,
                                  PersonasResumenService busqueda, UsuarioGraphQL usuarioGraphQL,
                                  com.franco.dev.service.financiero.TesoreriaSecurityService seg) {
        this.usuarioService = usuarioService;
        this.personaService = personaService;
        this.busqueda = busqueda;
        this.usuarioGraphQL = usuarioGraphQL;
        this.seg = seg;
    }

    public UsuarioResumen usuarioResumen(Long id) {
        return usuarioService.findById(id).map(UsuarioResumen::de).orElse(null);
    }

    public UsuarioResumen usuarioResumenPorPersonaId(Long personaId) {
        return UsuarioResumen.de(usuarioService.findByPersonaId(personaId));
    }

    public PersonaResumen personaResumen(Long id) {
        return personaService.findById(id).map(PersonaResumen::de).orElse(null);
    }

    public List<UsuarioResumen> usuariosResumen(String texto) {
        return busqueda.buscarUsuarios(texto, seg.hasAnyRole(PersonaGraphQL.ROLES_BUSCAR_PERSONA)).stream().map(UsuarioResumen::de).collect(Collectors.toList());
    }

    public List<UsuarioResumen> usuariosActivosResumen() {
        return usuarioService.findAllActivos().stream().map(UsuarioResumen::de).collect(Collectors.toList());
    }

    public CustomPage<PersonaResumen> personasResumen(String texto, Integer page, Integer size) {
        Page<Persona> p = busqueda.buscarPersonas(texto, page, size, seg.hasAnyRole(PersonaGraphQL.ROLES_BUSCAR_PERSONA));
        List<PersonaResumen> contenido = p.getContent().stream().map(PersonaResumen::de).collect(Collectors.toList());
        return new CustomPageImpl<>(contenido, p.getPageable(), p.getTotalElements(), null);
    }

    /** Igual que `usuarioPorEmbedding` (mismo tope de consultas), con el usuario acotado. */
    public UsuarioSimilitudResumen usuarioPorEmbeddingResumen(List<Double> embedding, List<Integer> excludeIds) {
        UsuarioSimilitudResult r = usuarioGraphQL.usuarioPorEmbedding(embedding, excludeIds);
        if (r == null) return null;
        return new UsuarioSimilitudResumen(UsuarioResumen.de(r.getUsuario()), r.getSimilitud(), r.getSimilitudSegundo(),
                r.getMargen());
    }
}
