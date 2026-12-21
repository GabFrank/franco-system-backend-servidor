package com.franco.dev.fmc.service;

import com.franco.dev.domain.configuracion.InicioSesion;
import com.franco.dev.domain.configuracion.Notificacion;
import com.franco.dev.domain.configuracion.NotificacionDestinatario;
import com.franco.dev.domain.configuracion.NotificacionEnvioLog;
import com.franco.dev.domain.configuracion.enums.EstadoNotificacion;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.repository.configuracion.NotificacionDestinatarioRepository;
import com.franco.dev.repository.configuracion.NotificacionEnvioLogRepository;
import com.franco.dev.repository.configuracion.NotificacionRepository;
import com.franco.dev.service.configuracion.InicioSesionService;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import com.franco.dev.service.configuracion.NotificacionPreferenciaService;
import com.franco.dev.service.configuracion.NotificacionTipoEstadoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import javax.persistence.EntityManager;
import javax.persistence.TypedQuery;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issue #718: la bandeja no depende del push. Cada usuario pedido recibe su
 * fila en notificacion_destinatario aunque no tenga token FCM; el token solo
 * decide a donde sale el push.
 */
class PushNotificationServiceBandejaTest {

    private PushNotificationService service;
    private NotificacionRepository notificacionRepository;
    private NotificacionDestinatarioRepository destinatarioRepository;
    private NotificacionEnvioLogRepository envioLogRepository;
    private NotificationDispatchService dispatchService;
    private InicioSesionService inicioSesionService;
    private NotificacionPreferenciaService preferenciaService;
    private EntityManager entityManager;
    private NotificacionTipoEstadoService tipoEstado;
    private NotificacionCargoService cargoService;
    /** Usuarios que existen en la base. */
    private Set<Long> existentes;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        notificacionRepository = mock(NotificacionRepository.class);
        destinatarioRepository = mock(NotificacionDestinatarioRepository.class);
        envioLogRepository = mock(NotificacionEnvioLogRepository.class);
        dispatchService = mock(NotificationDispatchService.class);
        inicioSesionService = mock(InicioSesionService.class);
        preferenciaService = mock(NotificacionPreferenciaService.class);
        tipoEstado = mock(NotificacionTipoEstadoService.class);
        when(tipoEstado.estaActivo(anyString())).thenReturn(true);
        when(preferenciaService.getUsuariosConNotificacionDeshabilitada(anyString(), anyList()))
                .thenReturn(Collections.emptySet());
        when(inicioSesionService.findActiveSessionsByTokens(anyCollection())).thenReturn(Collections.emptyList());

        service = new PushNotificationService(notificacionRepository, destinatarioRepository, envioLogRepository,
                dispatchService, inicioSesionService, mock(FCMService.class), preferenciaService, tipoEstado);

        existentes = new HashSet<>(Arrays.asList(1L, 2L, 3L));
        entityManager = mock(EntityManager.class);
        TypedQuery<Long> query = mock(TypedQuery.class);
        when(entityManager.createQuery(anyString(), eq(Long.class))).thenReturn(query);
        ArgumentCaptor<Collection<Long>> ids = ArgumentCaptor.forClass(Collection.class);
        when(query.setParameter(eq("ids"), ids.capture())).thenReturn(query);
        when(query.getResultList()).thenAnswer(inv -> ids.getValue().stream()
                .filter(existentes::contains).collect(Collectors.toList()));
        when(entityManager.getReference(eq(Usuario.class), any())).thenAnswer(inv -> {
            Usuario u = new Usuario();
            u.setId(inv.getArgument(1));
            return u;
        });
        ReflectionTestUtils.setField(service, "entityManager", entityManager);
        cargoService = mock(NotificacionCargoService.class);
        ReflectionTestUtils.setField(service, "notificacionCargoService", cargoService);
    }

    private PushNotificationRequest retiro(Long... usuarios) {
        PushNotificationRequest request = pedido(usuarios);
        request.setType("RETIRO");
        return request;
    }

    /**
     * Los avisos de RRHH salian por el envio personalizado: rotulados
     * PERSONALIZADA y cortados por su interruptor, asi que configurarlos por
     * cargo no tenia efecto. Salen con su tipo real.
     */
    @Test
    void enviarATipo_rrhhConfiguradoPorCargo_saleConSuTipo() {
        when(tipoEstado.estaActivo("RRHH_SOLICITUD")).thenReturn(false);
        when(tipoEstado.estaActivo("PERSONALIZADA")).thenReturn(false);
        when(cargoService.tieneConfiguracion("RRHH_SOLICITUD")).thenReturn(true);
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.enviarATipo("RRHH_SOLICITUD", "VALE SOLICITADO", "mensaje", Arrays.asList(1L, 2L));

        assertEquals("RRHH_SOLICITUD", notificacionGuardada().getTipo());
        assertEquals(Arrays.asList(1L, 2L), destinatariosGuardados());
    }

    @Test
    void enviarATipo_rrhhSuspendidoSinCargo_noSeEnvia() {
        when(tipoEstado.estaActivo("RRHH_ALERTA")).thenReturn(false);
        when(cargoService.tieneConfiguracion("RRHH_ALERTA")).thenReturn(false);

        service.enviarATipo("RRHH_ALERTA", "Alertas RRHH", "mensaje", Arrays.asList(1L, 2L));

        verify(notificacionRepository, never()).save(any());
    }

    @Test
    void suspendidoConCargo_seEnvia() {
        when(tipoEstado.estaActivo("RETIRO")).thenReturn(false);
        when(cargoService.tieneConfiguracion("RETIRO")).thenReturn(true);
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.sendPushNotificationToToken(retiro(1L, 2L));

        assertEquals(Arrays.asList(1L, 2L), destinatariosGuardados());
    }

    @Test
    void suspendidoSinCargo_noSeEnvia() {
        when(tipoEstado.estaActivo("RETIRO")).thenReturn(false);
        when(cargoService.tieneConfiguracion("RETIRO")).thenReturn(false);

        service.sendPushNotificationToToken(retiro(1L, 2L));

        verify(notificacionRepository, never()).save(any());
        verify(destinatarioRepository, never()).saveAll(any());
    }

    @Test
    void configuradoPorCargo_respetaPreferencia() {
        when(tipoEstado.estaActivo("RETIRO")).thenReturn(false);
        when(cargoService.tieneConfiguracion("RETIRO")).thenReturn(true);
        when(preferenciaService.getUsuariosConNotificacionDeshabilitada(eq("RETIRO"), anyList()))
                .thenReturn(Collections.singleton(2L));
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.sendPushNotificationToToken(retiro(1L, 2L));

        assertEquals(Collections.singletonList(1L), destinatariosGuardados());
    }

    private PushNotificationRequest pedido(Long... usuarios) {
        PushNotificationRequest request = new PushNotificationRequest();
        request.setTitle("COMPRA A CRÉDITO REGISTRADA");
        request.setMessage("mensaje");
        request.setType("VENTA_CREDITO_CLIENTE");
        request.setUsuarioIds(Arrays.asList(usuarios));
        return request;
    }

    private InicioSesion sesion(long usuarioId, String token) {
        Usuario usuario = new Usuario();
        usuario.setId(usuarioId);
        InicioSesion s = new InicioSesion();
        s.setUsuario(usuario);
        s.setToken(token);
        return s;
    }

    @SuppressWarnings("unchecked")
    private List<Long> destinatariosGuardados() {
        ArgumentCaptor<List<NotificacionDestinatario>> captor = ArgumentCaptor.forClass(List.class);
        verify(destinatarioRepository).saveAll(captor.capture());
        return captor.getValue().stream().map(d -> d.getUsuario().getId()).collect(Collectors.toList());
    }

    private Notificacion notificacionGuardada() {
        ArgumentCaptor<Notificacion> captor = ArgumentCaptor.forClass(Notificacion.class);
        verify(notificacionRepository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void sinTokenLlegaIgualALaBandeja() {
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.sendPushNotificationToToken(pedido(1L));

        assertEquals(Collections.singletonList(1L), destinatariosGuardados());
        Notificacion n = notificacionGuardada();
        assertEquals(EstadoNotificacion.FINALIZADA, n.getEstado(), "no hay push que esperar: no es CANCELADA");
        assertEquals(PushNotificationService.SIN_PUSH, n.getUltimoError());
        verify(envioLogRepository, never()).saveAll(any());
        verify(dispatchService, never()).dispatchAsync();
    }

    @Test
    void conYSinTokenTodosVanALaBandejaYElPushSoloAQuienTiene() {
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.singletonList(sesion(2L, "tok-2")));

        service.sendPushNotificationToToken(pedido(1L, 2L));

        assertEquals(Arrays.asList(1L, 2L), destinatariosGuardados());
        assertEquals(EstadoNotificacion.ACTIVA, notificacionGuardada().getEstado());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NotificacionEnvioLog>> logs = ArgumentCaptor.forClass(List.class);
        verify(envioLogRepository).saveAll(logs.capture());
        assertEquals(1, logs.getValue().size());
        assertEquals("tok-2", logs.getValue().get(0).getTokenFcm());
        verify(dispatchService).dispatchAsync();
    }

    @Test
    void quienDeshabilitoElTipoNoLaRecibeNiEnLaBandeja() {
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());
        when(preferenciaService.getUsuariosConNotificacionDeshabilitada(eq("VENTA_CREDITO_CLIENTE"), anyList()))
                .thenReturn(Collections.singleton(1L));

        service.sendPushNotificationToToken(pedido(1L, 3L));

        assertEquals(Collections.singletonList(3L), destinatariosGuardados());
    }

    @Test
    void unUsuarioInexistenteNoRompeAlResto() {
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.sendPushNotificationToToken(pedido(1L, 999L));

        assertEquals(Collections.singletonList(1L), destinatariosGuardados());
    }

    @Test
    void sinNingunDestinatarioValidoSeCancela() {
        when(inicioSesionService.findSessionsWithValidTokensByUsuarioIds(anyCollection()))
                .thenReturn(Collections.emptyList());

        service.sendPushNotificationToToken(pedido(999L));

        assertEquals(EstadoNotificacion.CANCELADA, notificacionGuardada().getEstado());
        verify(destinatarioRepository, never()).saveAll(any());
    }
}
