package com.franco.dev.convenio;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collections;

/**
 * Sesión de una empresa par (no de un usuario). Sin autenticar lleva la clave en texto; autenticada, solo los
 * ids de la empresa y de la clave.
 */
public class ConvenioParAuthentication extends AbstractAuthenticationToken {

    public static final String ROL = "ROLE_CONVENIO_PAR";

    private final String clave;
    private final Long empresaParId;
    private final Long tokenId;
    private final String ip;

    /** Pedido sin autenticar: la clave tal como llegó en la cabecera. */
    public ConvenioParAuthentication(String clave, String ip) {
        super(null);
        this.clave = clave;
        this.empresaParId = null;
        this.tokenId = null;
        this.ip = ip;
        setAuthenticated(false);
    }

    /** Sesión autenticada de la empresa par. */
    public ConvenioParAuthentication(Long empresaParId, Long tokenId, String ip) {
        super(Collections.singletonList(new SimpleGrantedAuthority(ROL)));
        this.clave = null;
        this.empresaParId = empresaParId;
        this.tokenId = tokenId;
        this.ip = ip;
        super.setAuthenticated(true);
    }

    @Override
    public void setAuthenticated(boolean authenticated) {
        if (authenticated) throw new IllegalArgumentException("Usar el constructor autenticado");
        super.setAuthenticated(false);
    }

    @Override
    public Object getCredentials() {
        return clave;
    }

    @Override
    public Object getPrincipal() {
        return getName();
    }

    @Override
    public String getName() {
        return empresaParId != null ? "convenio:" + empresaParId : "convenio:?";
    }

    public String getClave() {
        return clave;
    }

    public Long getEmpresaParId() {
        return empresaParId;
    }

    public Long getTokenId() {
        return tokenId;
    }

    public String getIp() {
        return ip;
    }

    /** La sesión actual es de una empresa par. */
    public static ConvenioParAuthentication actual() {
        org.springframework.security.core.Authentication a =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return a instanceof ConvenioParAuthentication && a.isAuthenticated() ? (ConvenioParAuthentication) a : null;
    }
}
