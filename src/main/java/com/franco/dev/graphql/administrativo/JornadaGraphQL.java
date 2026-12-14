package com.franco.dev.graphql.administrativo;

import com.franco.dev.domain.administrativo.EstadoMarcacionUsuario;
import com.franco.dev.domain.administrativo.Jornada;
import com.franco.dev.domain.administrativo.dto.JornadaHistorial;
import com.franco.dev.domain.administrativo.enums.Turno;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.service.administrativo.EstadoMarcacionService;
import com.franco.dev.service.administrativo.JornadaService;
import com.franco.dev.service.personas.UsuarioService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
public class JornadaGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private com.franco.dev.service.rrhh.RrhhSecurityService seg;

    @Autowired
    private JornadaService service;

    @Autowired
    private EstadoMarcacionService estadoMarcacionService;

    @Autowired
    private UsuarioService usuarioService;

    /*
     * Lecturas (#714): las propias sin rol; las de otro o de todos, con un rol RRHH o ADMIN. Marcar sigue abierto
     * a cualquier sesion, y estadoMarcacionUsuario tambien: lo usa «Marcar horario» del desktop.
     */

    public Optional<Jornada> jornada(Long id, Long sucursalId) {
        Optional<Jornada> j = service.findById(new EmbebedPrimaryKey(id, sucursalId));
        seg.requireVerOPropio(j.map(Jornada::getUsuario).map(u -> u.getId()).orElse(null));
        return j;
    }

    public List<Jornada> jornadas(String fechaInicio, String fechaFin, Integer page, Integer size) {
        seg.requireVer();
        if (fechaInicio != null && fechaFin != null) {
            return service.findByFechaRange(fechaInicio, fechaFin);
        }
        if (page == null)
            page = 0;
        if (size == null)
            size = 10;
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    public JornadaHistorial jornadasHistorial(Long usuarioId, String fechaInicio, String fechaFin, Turno turno,
            Long sucursalEntradaId, Long sucursalSalidaId, Integer page, Integer size) {
        seg.requireVerOPropio(usuarioId);
        return service.findHistorial(usuarioId, fechaInicio, fechaFin, turno, sucursalEntradaId, sucursalSalidaId,
                page, size);
    }

    public List<Jornada> jornadasPorUsuario(Long usuarioId, String fechaInicio, String fechaFin) {
        seg.requireVerOPropio(usuarioId);
        if (fechaInicio != null && fechaFin != null) {
            return service.findByUsuarioIdAndFechaRange(usuarioId, fechaInicio, fechaFin);
        }
        return service.findByUsuarioId(usuarioId);
    }

    public EstadoMarcacionUsuario estadoMarcacionUsuario(Long usuarioId) {
        return estadoMarcacionService.obtenerEstado(usuarioId);
    }

    public Jornada ajustarJornadaA8Horas(Long id, Long sucursalId, String observacion) {
        seg.requireAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.GESTIONAR);
        return service.ajustarA8Horas(id, sucursalId, observacion);
    }

    public Jornada guardarObservacionJornada(Long id, Long sucursalId, String observacion) {
        seg.requireAnyRole(com.franco.dev.service.rrhh.RrhhSecurityService.GESTIONAR);
        return service.guardarObservacion(id, sucursalId, observacion);
    }
}
