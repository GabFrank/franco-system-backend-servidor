package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.SolicitudFuncionario;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioEstado;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import com.franco.dev.fmc.event.SolicitudResultadoEvent;
import com.franco.dev.repository.rrhh.SolicitudFuncionarioRepository;
import com.franco.dev.service.financiero.BloqueoTransaccionalService;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Pedidos del funcionario que no mueven plata (#794): uniforme, constancia, permiso, cambio de horario, reclamo de
 * marcacion u otro. Aprobar uno solo lo contesta: el horario, la marcacion o el justificativo los carga RRHH aparte.
 */
@Service
@AllArgsConstructor
public class SolicitudFuncionarioService {

    static final int MAX_TEXTO = 500;
    private static final int MAX_PAGINA = 100;

    private final SolicitudFuncionarioRepository repository;
    private final BloqueoTransaccionalService bloqueo;
    private final ApplicationEventPublisher publisher;

    public List<SolicitudFuncionario> mias(Long funcionarioId, Integer page, Integer size) {
        return repository.findByFuncionarioIdOrderByIdDesc(funcionarioId, pagina(page, size, Sort.unsorted()));
    }

    /** Pendientes: primero la que mas espera. El resto, de la mas nueva a la mas vieja. */
    public Page<SolicitudFuncionario> page(SolicitudFuncionarioEstado estado, SolicitudFuncionarioTipo tipo,
                                           Integer page, Integer size) {
        Sort orden = estado == SolicitudFuncionarioEstado.PENDIENTE
                ? Sort.by("id").ascending() : Sort.by("id").descending();
        return repository.findPage(estado, tipo, pagina(page, size, orden));
    }

    /** El mismo pedido todavia pendiente no se carga dos veces (doble toque, reintento tras un corte): devuelve ese. */
    @Transactional
    public SolicitudFuncionario crear(Funcionario funcionario, SolicitudFuncionarioTipo tipo, String detalle,
                                      LocalDate desde, LocalDate hasta) {
        if (Boolean.FALSE.equals(funcionario.getActivo())) {
            throw new GraphQLException("Tu legajo está inactivo: consultá con RRHH");
        }
        if (tipo == null) throw new GraphQLException("Elegí qué querés pedir");
        String texto = texto(detalle, "El detalle");
        if (texto == null) throw new GraphQLException("Escribí el detalle del pedido");
        validarFechas(tipo, desde, hasta);

        bloqueo.tomar("solicitud-funcionario:" + funcionario.getId());
        for (SolicitudFuncionario s : repository.findByFuncionarioIdAndTipoAndEstado(
                funcionario.getId(), tipo, SolicitudFuncionarioEstado.PENDIENTE)) {
            if (texto.equals(s.getDetalle()) && Objects.equals(desde, s.getFechaDesde())
                    && Objects.equals(hasta, s.getFechaHasta())) {
                return s;
            }
        }
        SolicitudFuncionario s = new SolicitudFuncionario();
        s.setFuncionario(funcionario);
        s.setTipo(tipo);
        s.setDetalle(texto);
        s.setFechaDesde(desde);
        s.setFechaHasta(hasta);
        s.setEstado(SolicitudFuncionarioEstado.PENDIENTE);
        s.setCreadoEn(LocalDateTime.now());
        return repository.save(s);
    }

    /** {@code puedeLaPropia}: solo ADMIN contesta su propio pedido. */
    @Transactional
    public SolicitudFuncionario responder(Long id, boolean aprobar, String respuesta, Usuario quien,
                                          boolean puedeLaPropia) {
        String texto = texto(respuesta, "La respuesta");
        if (!aprobar && texto == null) throw new GraphQLException("Escribí el motivo del rechazo");
        // El lock es la primera lectura: con open-in-view, una fila ya cargada no se refresca.
        SolicitudFuncionario s = repository.lockById(id)
                .orElseThrow(() -> new GraphQLException("Pedido no encontrado"));
        if (s.getEstado() != SolicitudFuncionarioEstado.PENDIENTE) {
            throw new GraphQLException("El pedido #" + id + " ya fue respondido: está " + s.getEstado());
        }
        Long personaId = personaId(s.getFuncionario() != null ? s.getFuncionario().getPersona() : null);
        if (!puedeLaPropia && personaId != null && personaId.equals(personaId(quien.getPersona()))) {
            throw new GraphQLException("No podés responder tu propio pedido");
        }
        s.setEstado(aprobar ? SolicitudFuncionarioEstado.APROBADA : SolicitudFuncionarioEstado.RECHAZADA);
        s.setRespuesta(texto);
        s.setResueltoPor(quien);
        s.setResueltoEn(LocalDateTime.now());
        s = repository.save(s);
        publisher.publishEvent(new SolicitudResultadoEvent(this, s.getId(), personaId));
        return s;
    }

    private static void validarFechas(SolicitudFuncionarioTipo tipo, LocalDate desde, LocalDate hasta) {
        boolean llevaDesde = tipo == SolicitudFuncionarioTipo.PERMISO
                || tipo == SolicitudFuncionarioTipo.CAMBIO_HORARIO
                || tipo == SolicitudFuncionarioTipo.RECLAMO_MARCACION;
        boolean llevaHasta = tipo == SolicitudFuncionarioTipo.PERMISO;
        if (llevaDesde && desde == null || llevaHasta && hasta == null) {
            throw new GraphQLException("Falta la fecha del pedido");
        }
        if (!llevaDesde && desde != null || !llevaHasta && hasta != null) {
            throw new GraphQLException("Este pedido no lleva esa fecha");
        }
        if (llevaHasta && hasta.isBefore(desde)) {
            throw new GraphQLException("La fecha de fin no puede ser anterior a la de inicio");
        }
        if (tipo == SolicitudFuncionarioTipo.RECLAMO_MARCACION && desde.isAfter(LocalDate.now())) {
            throw new GraphQLException("El día de la marcación no puede ser futuro");
        }
    }

    /** Sin espacios sobrantes; vacio es nulo. */
    private static String texto(String valor, String que) {
        String t = valor != null ? valor.trim() : "";
        if (t.length() > MAX_TEXTO) {
            throw new GraphQLException(que + " no puede pasar de " + MAX_TEXTO + " letras");
        }
        return t.isEmpty() ? null : t;
    }

    private static Long personaId(Persona p) {
        return p != null ? p.getId() : null;
    }

    private static PageRequest pagina(Integer page, Integer size, Sort orden) {
        return PageRequest.of(page != null ? Math.max(page, 0) : 0,
                size != null ? Math.min(Math.max(size, 1), MAX_PAGINA) : 25, orden);
    }
}
