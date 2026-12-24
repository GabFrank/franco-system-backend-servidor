package com.franco.dev.graphql.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.SolicitudFuncionario;
import com.franco.dev.domain.rrhh.VacacionPeriodo;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioEstado;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import com.franco.dev.graphql.rrhh.input.SolicitudFuncionarioInput;
import com.franco.dev.service.rrhh.RrhhMobileService;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import com.franco.dev.service.rrhh.SolicitudFuncionarioService;
import com.franco.dev.service.rrhh.VacacionService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Pedidos del funcionario (#794). Lo "Mobile" es siempre de quien esta en sesion; la bandeja es de RRHH. */
@Component
@AllArgsConstructor
public class SolicitudFuncionarioGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final SolicitudFuncionarioService service;
    private final RrhhMobileService mobile;
    private final VacacionService vacacionService;
    private final RrhhSecurityService seg;

    public List<SolicitudFuncionario> misSolicitudesMobile(Integer page, Integer size) {
        return service.mias(yo().getId(), page, size);
    }

    public List<VacacionPeriodo> misVacacionPeriodosMobile() {
        return vacacionService.findPeriodosDeFuncionario(yo().getId());
    }

    public SolicitudFuncionario crearSolicitudMobile(SolicitudFuncionarioInput input) {
        return service.crear(yo(), input.getTipo(), input.getDetalle(),
                fecha(input.getFechaDesde()), fecha(input.getFechaHasta()));
    }

    /** Un permiso puede traer un motivo medico: no entra quien solo liquida, paga o configura. */
    public Page<SolicitudFuncionario> solicitudesFuncionario(SolicitudFuncionarioEstado estado,
                                                             SolicitudFuncionarioTipo tipo,
                                                             Integer page, Integer size) {
        seg.requireAnyRole(RrhhSecurityService.VER, RrhhSecurityService.GESTIONAR, RrhhSecurityService.APROBAR);
        return service.page(estado, tipo, page, size);
    }

    public SolicitudFuncionario responderSolicitudFuncionario(Long id, boolean aprobar, String respuesta) {
        seg.requireAnyRole(RrhhSecurityService.GESTIONAR, RrhhSecurityService.APROBAR);
        // Sin roles en la lista, solo pasa ADMIN.
        return service.responder(id, aprobar, respuesta, seg.currentUsuario(), seg.hasAnyRole());
    }

    private Funcionario yo() {
        Usuario u = seg.currentUsuario();
        if (u == null) throw new GraphQLException("No autenticado");
        return mobile.funcionarioDe(u.getId());
    }

    private static LocalDate fecha(String valor) {
        if (valor == null || valor.trim().isEmpty()) return null;
        try {
            return LocalDate.parse(valor.trim());
        } catch (DateTimeParseException e) {
            throw new GraphQLException("Fecha inválida: " + valor);
        }
    }
}
