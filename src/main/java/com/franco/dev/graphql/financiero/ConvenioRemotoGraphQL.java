package com.franco.dev.graphql.financiero;

import com.franco.dev.convenio.MisCreditosRedService;
import com.franco.dev.domain.financiero.dto.ConvenioRedCompras;
import com.franco.dev.domain.financiero.dto.ConvenioRemoto;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.financiero.ConvenioRemotoService;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

@Component
public class ConvenioRemotoGraphQL implements GraphQLQueryResolver {

    @Autowired
    private ConvenioRemotoService service;

    /** Sin argumentos a propósito: el CI sale de la sesión, nunca del cliente. */
    public ConvenioRemoto convenioOtraEmpresa() {
        return service.deLaPersonaEnSesion();
    }

    @Autowired
    private MisCreditosRedService red;

    @Autowired
    private UsuarioService usuarioService;

    /**
     * Crédito de la persona en sesión en cada empresa de la red de convenios (pwa #191). Sin argumentos a propósito:
     * el funcionario sale de la sesión. Sin sesión, lista vacía.
     */
    public List<ConvenioRemoto> convenioRedMisCreditos() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) return Collections.emptyList();
        Usuario usuario = usuarioService.findByNickname(auth.getName()).orElse(null);
        if (usuario == null || usuario.getPersona() == null) return Collections.emptyList();
        return red.dePersona(usuario.getPersona().getId());
    }

    /** Compras abiertas de la persona en sesión en cada empresa de la red. Sin argumentos: el funcionario sale de la sesión. */
    public List<ConvenioRedCompras> convenioRedMisCompras() {
        Long persona = personaEnSesion();
        return persona == null ? Collections.emptyList() : red.comprasDePersona(persona);
    }

    private Long personaEnSesion() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getName() == null) return null;
        Usuario usuario = usuarioService.findByNickname(auth.getName()).orElse(null);
        return usuario == null || usuario.getPersona() == null ? null : usuario.getPersona().getId();
    }
}
