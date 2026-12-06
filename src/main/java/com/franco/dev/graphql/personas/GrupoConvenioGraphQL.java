package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.graphql.personas.input.GrupoConvenioInput;
import com.franco.dev.service.personas.ConvenioSecurityService;
import com.franco.dev.service.personas.GrupoConvenioService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * Grupos de convenio (#735). Leer: los roles de Clientes o GRUPOS CONVENIO. Escribir: GRUPOS CONVENIO, y
 * ademas lo que pide la regla que cambia (decision 1): tope → TESORERIA GESTIONAR, limite → superusuario. La
 * regla que rige es la de un grupo activo, asi que activarlo, desactivarlo o borrarlo cuenta como cambiarla.
 */
@Component
@AllArgsConstructor
public class GrupoConvenioGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final GrupoConvenioService service;
    private final ConvenioSecurityService seg;

    private void requireLeer() {
        if (!seg.hasAnyRole(ConvenioSecurityService.ROLES_CLIENTES) && !seg.hasAnyRole(ConvenioSecurityService.GRUPOS)) {
            throw new GraphQLException("No autorizado: se requiere el rol VER USUARIOS, VER PERSONAS o "
                    + ConvenioSecurityService.GRUPOS + " para esta acción.");
        }
    }

    public GrupoConvenio grupoConvenio(Long id) {
        requireLeer();
        return service.findById(id).orElse(null);
    }

    public Page<GrupoConvenio> gruposConvenio(String texto, Boolean activo, Integer page, Integer size) {
        requireLeer();
        return service.buscar(texto, activo, page, size);
    }

    public List<GrupoConvenio> gruposConvenioActivos() {
        requireLeer();
        return service.activos();
    }

    public GrupoConvenio saveGrupoConvenio(GrupoConvenioInput input) {
        seg.requireAnyRole(ConvenioSecurityService.GRUPOS);
        GrupoConvenio previo = input.getId() != null
                ? service.findById(input.getId()).orElseThrow(() -> new GraphQLException("No existe el grupo de convenio " + input.getId()))
                : null;
        boolean activoPrevio = previo != null && !Boolean.FALSE.equals(previo.getActivo());
        boolean activoNuevo = input.getActivo() != null ? input.getActivo() : (previo == null || activoPrevio);
        exigirSiCambian(
                vigente(previo != null ? previo.getDescuentoTopePorcentaje() : null, activoPrevio),
                vigente(bd(input.getDescuentoTopePorcentaje()), activoNuevo),
                vigente(previo != null ? previo.getLimiteCredito() : null, activoPrevio),
                vigente(bd(input.getLimiteCredito()), activoNuevo));
        return service.save(input, seg.currentUsuario());
    }

    public Boolean deleteGrupoConvenio(Long id) {
        seg.requireAnyRole(ConvenioSecurityService.GRUPOS);
        GrupoConvenio previo = service.findById(id)
                .orElseThrow(() -> new GraphQLException("No existe el grupo de convenio " + id));
        boolean activo = !Boolean.FALSE.equals(previo.getActivo());
        exigirSiCambian(vigente(previo.getDescuentoTopePorcentaje(), activo), null,
                vigente(previo.getLimiteCredito(), activo), null);
        return service.delete(id);
    }

    private void exigirSiCambian(BigDecimal topeAntes, BigDecimal topeDespues, BigDecimal limiteAntes, BigDecimal limiteDespues) {
        if (!igual(topeAntes, topeDespues)) seg.requireAnyRole(ConvenioSecurityService.TESORERIA_GESTIONAR);
        if (!igual(limiteAntes, limiteDespues)) seg.requireSuperusuario();
    }

    private static BigDecimal vigente(BigDecimal v, boolean activo) {
        return activo && v != null && v.signum() > 0 ? v : null;
    }

    private static BigDecimal bd(Double v) {
        return v == null ? null : BigDecimal.valueOf(v);
    }

    private static boolean igual(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
