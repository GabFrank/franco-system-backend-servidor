package com.franco.dev.graphql.rrhh;

import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.domain.rrhh.ValeCuota;
import com.franco.dev.domain.rrhh.enums.ValeEstado;
import com.franco.dev.graphql.rrhh.input.ValeInput;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.MotivoValeService;
import com.franco.dev.service.rrhh.ValeService;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;
import static com.franco.dev.utilitarios.DateUtils.stringToLocalDate;

@Component
public class ValeGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private ValeService service;

    @Autowired
    private com.franco.dev.service.rrhh.RrhhSecurityService seg;

    @Autowired
    private MotivoValeService motivoValeService;

    @Autowired
    private FuncionarioService funcionarioService;

    @Autowired
    private MonedaService monedaService;

    @Autowired
    private UsuarioService usuarioService;

    public Optional<Vale> vale(Long id) {
        seg.requireVer();
        return service.findById(id);
    }

    public List<Vale> valesPorFuncionario(Long funcionarioId) {
        seg.requireVer();
        return service.findByFuncionarioId(funcionarioId);
    }

    public List<Vale> valesPorEstado(ValeEstado estado) {
        seg.requireVer();
        return service.findByEstado(estado);
    }

    /** Padron del SaaS: toda lista paginada y filtrada en el backend. */
    public Page<Vale> valesPage(int page, int size, Long funcionarioId, ValeEstado estado,
                                String desde, String hasta) {
        seg.requireVer();
        return service.findPage(funcionarioId, estado, stringToLocalDate(desde), stringToLocalDate(hasta),
                PageRequest.of(page, size));
    }

    public List<ValeCuota> valeCuotas(Long valeId) {
        seg.requireVer();
        return service.findCuotas(valeId);
    }

    public Vale saveVale(ValeInput input) {
        seg.requireAnyRole(seg.GESTIONAR);
        return service.editar(input.getId(), e -> aplicar(input, e));
    }

    private void aplicar(ValeInput input, Vale e) {
        if (e.getId() != null) validarEdicion(e, input);
        // Con obligacion de pago el estado lo mueve tesoreria: por aca quedaria pagado sin caja.
        boolean protegido = esProtegido(e) || e.getSolicitudPagoId() != null;
        ValeEstado estadoPrevio = e.getEstado();
        com.franco.dev.domain.personas.Funcionario funcionario = e.getFuncionario();
        java.math.BigDecimal monto = e.getMonto();
        com.franco.dev.domain.financiero.Moneda moneda = e.getMoneda();
        mapInput(input, e);
        // En un vale en cuotas o en especie el estado solo lo cambian confirmar, anular, el pago de
        // tesoreria y la liquidacion: por saveVale (rol GESTIONAR) se podria confirmar sin caja o
        // devolver a SOLICITADO un vale en especie, que apareceria como pagable en tesoreria.
        if (protegido || esProtegido(e)) e.setEstado(estadoPrevio);
        // Pedido desde la app: es lo que pidio el funcionario. El monto se cambia con cambiarMontoVale.
        if (e.getMontoSolicitado() != null) {
            e.setFuncionario(funcionario);
            e.setMonto(monto);
            e.setMoneda(moneda);
            e.setEstado(estadoPrevio);
        }
    }

    public Vale cambiarMontoVale(Long id, java.math.BigDecimal monto) {
        seg.requireAnyRole(seg.APROBAR);
        return service.cambiarMonto(id, monto, seg.currentUsuario());
    }

    public Vale crearValeEnEspecie(ValeInput input, Long autorizadoPorId) {
        seg.requireAnyRole(seg.APROBAR);
        Vale e = mapInput(input, new Vale());
        return service.crearEnEspecie(e, autorizadoPorId);
    }

    public Vale confirmarVale(Long id, Long cajaVirtualId, Long autorizadoPorId, java.math.BigDecimal monto) {
        seg.requireAnyRole(seg.APROBAR);
        return service.confirmar(id, cajaVirtualId, autorizadoPorId, monto, seg.currentUsuario());
    }

    public Vale crearValeConfirmado(ValeInput input, Long cajaVirtualId, Long autorizadoPorId) {
        seg.requireAnyRole(seg.APROBAR);
        Vale e = mapInput(input, new Vale());
        return service.crearConfirmado(e, cajaVirtualId, autorizadoPorId, seg.currentUsuario());
    }

    public Vale anularVale(Long id) {
        seg.requireAnyRole(seg.GESTIONAR);
        return service.anular(id, seg.currentUsuario());
    }

    public Vale rechazarVale(Long id, String motivo) {
        seg.requireAnyRole(seg.GESTIONAR, seg.APROBAR);
        return service.rechazar(id, motivo, seg.currentUsuario());
    }

    private static boolean esProtegido(Vale v) {
        return ValeService.tieneCuotas(v) || Boolean.TRUE.equals(v.getEnEspecie());
    }

    /**
     * Fuera de SOLICITADO, las cuotas ya pueden estar en una liquidacion: no se cambia la cantidad de
     * cuotas de ningun vale, ni el monto o la fecha de uno en cuotas o en especie.
     */
    private void validarEdicion(Vale actual, ValeInput input) {
        if (actual.getEstado() == ValeEstado.SOLICITADO) return;
        if (actual.getEstado() == ValeEstado.ANULADO) {
            throw new GraphQLException("El vale #" + actual.getId() + " esta anulado: no se edita");
        }
        boolean cambiaCuotas = input.getCantidadCuotas() != null
                && !input.getCantidadCuotas().equals(actual.getCantidadCuotas());
        if (cambiaCuotas) {
            throw new GraphQLException("La cantidad de cuotas solo se puede cambiar mientras el vale esta SOLICITADO");
        }
        if (!esProtegido(actual)) return;
        boolean cambiaFuncionario = input.getFuncionarioId() != null && actual.getFuncionario() != null
                && !input.getFuncionarioId().equals(actual.getFuncionario().getId());
        if (cambiaFuncionario) {
            throw new GraphQLException("El funcionario de un vale en cuotas o en especie solo se puede cambiar"
                    + " mientras esta SOLICITADO");
        }
        boolean cambiaMonto = input.getMonto() != null && (actual.getMonto() == null
                || input.getMonto().compareTo(actual.getMonto()) != 0);
        LocalDate fecha = input.getFecha() != null && stringToDate(input.getFecha()) != null
                ? stringToDate(input.getFecha()).toLocalDate() : null;
        boolean cambiaFecha = fecha != null && !Objects.equals(fecha, actual.getFecha());
        if (cambiaMonto || cambiaFecha) {
            throw new GraphQLException("El monto y la fecha de un vale en cuotas o en especie solo se pueden"
                    + " cambiar mientras esta SOLICITADO");
        }
    }

    private Vale mapInput(ValeInput input, Vale e) {
        if (input.getFuncionarioId() != null)
            e.setFuncionario(funcionarioService.findById(input.getFuncionarioId()).orElse(null));
        if (input.getMotivoId() != null)
            e.setMotivo(motivoValeService.findById(input.getMotivoId()).orElse(null));
        e.setMonto(input.getMonto());
        if (input.getMonedaId() != null)
            e.setMoneda(monedaService.findById(input.getMonedaId()).orElse(null));
        if (input.getFecha() != null && stringToDate(input.getFecha()) != null)
            e.setFecha(stringToDate(input.getFecha()).toLocalDate());
        if (input.getEstado() != null) e.setEstado(input.getEstado());
        if (input.getEsAdelanto() != null) e.setEsAdelanto(input.getEsAdelanto());
        if (input.getCantidadCuotas() != null) e.setCantidadCuotas(input.getCantidadCuotas());
        e.setObservacion(input.getObservacion());
        e.setComprobanteUrl(input.getComprobanteUrl());
        if (input.getAutorizadoPorId() != null)
            e.setAutorizadoPor(usuarioService.findById(input.getAutorizadoPorId()).orElse(null));
        if (input.getUsuarioId() != null)
            e.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
        return e;
    }
}
