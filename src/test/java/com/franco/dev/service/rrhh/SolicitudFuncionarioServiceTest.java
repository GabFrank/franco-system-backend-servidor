package com.franco.dev.service.rrhh;

import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.SolicitudFuncionario;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioEstado;
import com.franco.dev.domain.rrhh.enums.SolicitudFuncionarioTipo;
import com.franco.dev.fmc.event.SolicitudResultadoEvent;
import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.fmc.service.NotificationTemplateService;
import com.franco.dev.repository.rrhh.SolicitudFuncionarioRepository;
import com.franco.dev.service.financiero.BloqueoTransaccionalService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** #794 F3: lo que el funcionario pide desde la app y no mueve plata. */
class SolicitudFuncionarioServiceTest {

    private static final LocalDate HOY = LocalDate.now();

    private final SolicitudFuncionarioRepository repo = mock(SolicitudFuncionarioRepository.class);
    private final BloqueoTransaccionalService bloqueo = mock(BloqueoTransaccionalService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final SolicitudFuncionarioService service = new SolicitudFuncionarioService(repo, bloqueo, publisher);
    private final Funcionario ana = new Funcionario();

    @BeforeEach
    void setUp() {
        ana.setId(7L);
        ana.setPersona(persona(3L));
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private static Persona persona(Long id) {
        Persona p = new Persona();
        p.setId(id);
        return p;
    }

    private static Usuario usuario(Long personaId) {
        Usuario u = new Usuario();
        u.setPersona(persona(personaId));
        return u;
    }

    private SolicitudFuncionario pendiente(SolicitudFuncionarioTipo tipo, String detalle) {
        SolicitudFuncionario s = new SolicitudFuncionario();
        s.setId(9L);
        s.setFuncionario(ana);
        s.setTipo(tipo);
        s.setDetalle(detalle);
        s.setEstado(SolicitudFuncionarioEstado.PENDIENTE);
        when(repo.lockById(9L)).thenReturn(Optional.of(s));
        return s;
    }

    private void falla(SolicitudFuncionarioTipo tipo, String detalle, LocalDate desde, LocalDate hasta) {
        assertThrows(GraphQLException.class, () -> service.crear(ana, tipo, detalle, desde, hasta));
        verify(repo, never()).save(any());
    }

    @Test
    void nacePendiente() {
        SolicitudFuncionario s = service.crear(ana, SolicitudFuncionarioTipo.UNIFORME, "  Remera talle M ", null, null);
        assertEquals(SolicitudFuncionarioEstado.PENDIENTE, s.getEstado());
        assertEquals("Remera talle M", s.getDetalle());
        assertSame(ana, s.getFuncionario());
        assertNotNull(s.getCreadoEn());
    }

    @Test
    void exigeDetalleDeHasta500() {
        falla(SolicitudFuncionarioTipo.OTRO, "   ", null, null);
        falla(SolicitudFuncionarioTipo.OTRO, String.join("", java.util.Collections.nCopies(501, "a")), null, null);
    }

    @Test
    void cadaTipoLlevaSusFechas() {
        falla(SolicitudFuncionarioTipo.PERMISO, "x", HOY, null);
        falla(SolicitudFuncionarioTipo.PERMISO, "x", HOY, HOY.minusDays(1));
        falla(SolicitudFuncionarioTipo.RECLAMO_MARCACION, "x", null, null);
        falla(SolicitudFuncionarioTipo.RECLAMO_MARCACION, "x", HOY.plusDays(1), null);
        falla(SolicitudFuncionarioTipo.CAMBIO_HORARIO, "x", null, null);
        falla(SolicitudFuncionarioTipo.UNIFORME, "x", HOY, null);
        assertNotNull(service.crear(ana, SolicitudFuncionarioTipo.PERMISO, "x", HOY.minusDays(1), HOY));
        assertNotNull(service.crear(ana, SolicitudFuncionarioTipo.RECLAMO_MARCACION, "x", HOY, null));
        assertNotNull(service.crear(ana, SolicitudFuncionarioTipo.CAMBIO_HORARIO, "x", HOY.plusDays(5), null));
    }

    @Test
    void unInactivoNoPide() {
        ana.setActivo(false);
        falla(SolicitudFuncionarioTipo.OTRO, "x", null, null);
    }

    @Test
    void elMismoPedidoPendienteNoSeDuplica() {
        SolicitudFuncionario previa = pendiente(SolicitudFuncionarioTipo.OTRO, "Cambio de casillero");
        when(repo.findByFuncionarioIdAndTipoAndEstado(7L, SolicitudFuncionarioTipo.OTRO,
                SolicitudFuncionarioEstado.PENDIENTE)).thenReturn(Arrays.asList(previa));
        assertSame(previa, service.crear(ana, SolicitudFuncionarioTipo.OTRO, "Cambio de casillero ", null, null));
        verify(repo, never()).save(any());
        InOrder orden = inOrder(bloqueo, repo);
        orden.verify(bloqueo).tomar("solicitud-funcionario:7");
        orden.verify(repo).findByFuncionarioIdAndTipoAndEstado(any(), any(), any());

        assertNotSame(previa, service.crear(ana, SolicitudFuncionarioTipo.OTRO, "Otra cosa", null, null));
    }

    @Test
    void apruebaSinRespuestaYAvisaAlDuenio() {
        pendiente(SolicitudFuncionarioTipo.UNIFORME, "x");
        Usuario rrhh = usuario(8L);
        SolicitudFuncionario s = service.responder(9L, true, " ", rrhh, false);
        assertEquals(SolicitudFuncionarioEstado.APROBADA, s.getEstado());
        assertNull(s.getRespuesta());
        assertSame(rrhh, s.getResueltoPor());
        assertNotNull(s.getResueltoEn());
        verify(publisher).publishEvent(argThat((SolicitudResultadoEvent e) -> e.getPersonaId().equals(3L)));
    }

    @Test
    void rechazarExigeMotivo() {
        pendiente(SolicitudFuncionarioTipo.UNIFORME, "x");
        assertThrows(GraphQLException.class, () -> service.responder(9L, false, "  ", usuario(8L), false));
        assertEquals("No hay talle",
                service.responder(9L, false, "No hay talle", usuario(8L), false).getRespuesta());
    }

    @Test
    void unaYaRespondidaNoSeTocaMas() {
        pendiente(SolicitudFuncionarioTipo.UNIFORME, "x");
        service.responder(9L, true, null, usuario(8L), false);
        assertThrows(GraphQLException.class, () -> service.responder(9L, false, "no", usuario(8L), false));
        verify(publisher, times(1)).publishEvent(any(SolicitudResultadoEvent.class));
    }

    @Test
    void laPropiaSoloLaRespondeAdmin() {
        pendiente(SolicitudFuncionarioTipo.PERMISO, "x");
        assertThrows(GraphQLException.class, () -> service.responder(9L, true, null, usuario(3L), false));
        assertEquals(SolicitudFuncionarioEstado.APROBADA,
                service.responder(9L, true, null, usuario(3L), true).getEstado());
    }

    @Test
    void elAvisoNoDiceElContenido() {
        PushNotificationRequest r = new NotificationTemplateService().solicitudRespondida();
        assertEquals("RRHH respondió tu pedido", r.getTitle());
        assertEquals("Miralo en Mi trabajo, pestaña Solicitudes.", r.getMessage());
        assertEquals("RRHH_SOLICITUD_RESULTADO", r.getType());
        assertEquals("/mi-trabajo", r.getData());
    }
}
