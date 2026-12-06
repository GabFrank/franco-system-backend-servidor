package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.ClienteGrupoConvenio;
import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.service.personas.*;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * Grupos de convenio de un cliente (#735, decision 1). Pide el permiso de editar clientes; si cambian las reglas
 * vigentes del grupo principal (las unicas que le aplican al cliente), ademas lo mismo que cambiarle esa regla al
 * cliente: tope → TESORERIA GESTIONAR; limite → ADMIN, o RRHH GESTIONAR / CONFIG si la persona es funcionario
 * (como ClienteGraphQL.protegerCredito). Si el principal nuevo tiene tope, borra el tope propio del cliente: el del
 * grupo manda.
 */
@Component
@AllArgsConstructor
public class ClienteGrupoConvenioGraphQL implements GraphQLMutationResolver {

    private final ClienteGrupoConvenioService service;
    private final GrupoConvenioService grupos;
    private final ClienteService clientes;
    private final FuncionarioService funcionarios;
    private final ConvenioSecurityService seg;

    public List<ClienteGrupoConvenio> saveClienteGruposConvenio(Long clienteId, List<Long> grupoIds, Long principalId) {
        seg.requireAnyRole(ConvenioSecurityService.ROLES_CLIENTES);
        Cliente cliente = clientes.findById(clienteId)
                .orElseThrow(() -> new GraphQLException("No existe el cliente " + clienteId));
        GrupoConvenio antes = service.deCliente(clienteId).stream()
                .filter(m -> Boolean.TRUE.equals(m.getPrincipal()))
                .map(ClienteGrupoConvenio::getGrupoConvenio).findFirst().orElse(null);
        Long nuevoId = principalId != null ? principalId
                : grupoIds != null && grupoIds.size() == 1 ? grupoIds.get(0) : null;
        GrupoConvenio despues = nuevoId != null ? grupos.findById(nuevoId).orElse(null) : null;

        if (!igual(tope(antes), tope(despues))) {
            seg.requireAnyRole(ConvenioSecurityService.TESORERIA_GESTIONAR);
        }
        if (!igual(limite(antes), limite(despues))) {
            boolean funcionario = cliente.getPersona() != null
                    && funcionarios.findByPersonaId(cliente.getPersona().getId()) != null;
            if (funcionario) seg.requireAnyRole(ConvenioSecurityService.RRHH_GESTIONAR, ConvenioSecurityService.RRHH_CONFIG);
            else seg.requireSuperusuario();
        }
        List<ClienteGrupoConvenio> res = service.reemplazar(clienteId, grupoIds, principalId, seg.currentUsuario());
        // Con un principal con tope, el tope propio ya no rige: se borra para que no reaparezca al salir del grupo.
        if (tope(despues) != null && cliente.getDescuentoTopePorcentaje() != null) {
            cliente.setDescuentoTopePorcentaje(null);
            clientes.save(cliente);
        }
        return res;
    }

    private static boolean activo(GrupoConvenio g) {
        return g != null && Boolean.TRUE.equals(g.getActivo());
    }

    private static BigDecimal tope(GrupoConvenio g) {
        return activo(g) && g.getDescuentoTopePorcentaje() != null && g.getDescuentoTopePorcentaje().signum() > 0
                ? g.getDescuentoTopePorcentaje() : null;
    }

    private static BigDecimal limite(GrupoConvenio g) {
        return activo(g) && g.getLimiteCredito() != null && g.getLimiteCredito().signum() > 0 ? g.getLimiteCredito() : null;
    }

    private static boolean igual(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }
}
