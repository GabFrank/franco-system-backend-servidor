package com.franco.dev.convenio;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Configuración de la red de convenios (#746). Con {@code convenio.red.enabled=false} (por defecto) la clave
 * técnica se rechaza, la bandeja no envía (queda congelada) y la administración responde que está apagada.
 *
 * La clave SALIENTE hacia cada empresa par (la que esa empresa emitió para nosotros) no se guarda en la base:
 * sale de {@code CONVENIO_PAR_<id>_TOKEN} (o la propiedad {@code convenio.par.<id>.token}). Para rotarla sin
 * corte: la otra empresa emite una nueva (las dos valen), se cambia acá, y después revoca la vieja.
 */
@Component
public class ConvenioConfig {

    private final boolean habilitada;
    private final Environment env;

    public ConvenioConfig(@Value("${convenio.red.enabled:false}") boolean habilitada, Environment env) {
        this.habilitada = habilitada;
        this.env = env;
    }

    public boolean habilitada() {
        return habilitada;
    }

    public void exigirHabilitada() {
        if (!habilitada) throw new graphql.GraphQLException("La red de convenios está apagada en este servidor.");
    }

    public String tokenSaliente(Long empresaParId) {
        String v = env.getProperty("CONVENIO_PAR_" + empresaParId + "_TOKEN");
        if (v == null || v.trim().isEmpty()) v = env.getProperty("convenio.par." + empresaParId + ".token");
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }
}
