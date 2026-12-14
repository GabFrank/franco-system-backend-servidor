package com.franco.dev.convenio;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.stereotype.Component;

/** Autentica la cabecera X-Convenio-Token (#746). Con la red apagada rechaza siempre. */
@Component
public class ConvenioTokenAuthenticationProvider implements AuthenticationProvider {

    private final ConvenioConfig config;
    private final ConvenioTokenService tokens;
    private final ConvenioAuditoria auditoria;

    public ConvenioTokenAuthenticationProvider(ConvenioConfig config, ConvenioTokenService tokens,
                                               ConvenioAuditoria auditoria) {
        this.config = config;
        this.tokens = tokens;
        this.auditoria = auditoria;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        ConvenioParAuthentication pedido = (ConvenioParAuthentication) authentication;
        if (!config.habilitada()) {
            throw new BadCredentialsException("La red de convenios está apagada");
        }
        long[] ids = tokens.validar(pedido.getClave());
        if (ids == null) {
            auditoria.registrar(null, null, "autenticacion", false, "clave inválida o revocada", pedido.getIp());
            throw new BadCredentialsException("Clave de convenio inválida");
        }
        return new ConvenioParAuthentication(ids[1], ids[0], pedido.getIp());
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return ConvenioParAuthentication.class.isAssignableFrom(authentication);
    }
}
