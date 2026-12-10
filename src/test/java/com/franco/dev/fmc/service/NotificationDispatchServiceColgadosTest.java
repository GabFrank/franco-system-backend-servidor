package com.franco.dev.fmc.service;

import com.franco.dev.domain.configuracion.Notificacion;
import com.franco.dev.domain.configuracion.NotificacionEnvioLog;
import com.franco.dev.domain.configuracion.enums.EstadoEnvio;
import com.franco.dev.domain.configuracion.enums.EstadoNotificacion;
import com.franco.dev.fmc.model.DeliveryResult;
import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.repository.configuracion.NotificacionEnvioLogRepository;
import com.franco.dev.repository.configuracion.NotificacionRepository;
import com.franco.dev.service.configuracion.InicioSesionService;
import com.google.firebase.messaging.MessagingErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issue #718: un envio tomado no puede quedar EN_PROCESO para siempre, y la
 * notificacion termina cuando no le quedan envios por hacer.
 */
class NotificationDispatchServiceColgadosTest {

    private NotificationDispatchService service;
    private NotificacionEnvioLogRepository logRepository;
    private NotificacionRepository notificacionRepository;
    private FCMService fcmService;
    private Notificacion notificacion;

    @BeforeEach
    void setUp() {
        logRepository = mock(NotificacionEnvioLogRepository.class);
        notificacionRepository = mock(NotificacionRepository.class);
        fcmService = mock(FCMService.class);
        service = new NotificationDispatchService(logRepository, notificacionRepository, fcmService,
                mock(InicioSesionService.class), Optional.empty(), mock(PlatformTransactionManager.class));
        ReflectionTestUtils.setField(service, "maxAttempts", 5);
        ReflectionTestUtils.setField(service, "enProcesoTimeoutMinutos", 10);

        notificacion = new Notificacion();
        notificacion.setId(1L);
        notificacion.setIntentosEnvio(0);
        notificacion.setEstado(EstadoNotificacion.ACTIVA);
    }

    private NotificacionEnvioLog fila(long id) {
        NotificacionEnvioLog log = new NotificacionEnvioLog();
        log.setId(id);
        log.setNotificacion(notificacion);
        log.setEstadoEnvio(EstadoEnvio.EN_PROCESO);
        log.setTomadoEn(LocalDateTime.now());
        log.setTokenFcm("token-" + id);
        log.setIntentos(0);
        return log;
    }

    @Test
    void unaExcepcionAlEnviarNoDejaLaFilaColgada() {
        NotificacionEnvioLog fila = fila(7L);
        when(fcmService.sendToToken(anyString(), any(PushNotificationRequest.class)))
                .thenThrow(new IllegalStateException("se corto la red"));

        service.procesar(fila);

        assertEquals(EstadoEnvio.PENDIENTE, fila.getEstadoEnvio(), "vuelve a la cola como error transitorio");
        assertEquals(1, fila.getIntentos(), "y gasta un intento, para no reintentar sin fin");
        assertNull(fila.getTomadoEn());
        verify(logRepository).save(fila);
    }

    @Test
    void unaFilaQueFallaNoCortaLaTanda() {
        NotificacionEnvioLog mala = fila(1L);
        NotificacionEnvioLog buena = fila(2L);
        when(fcmService.sendToToken(eq("token-1"), any(PushNotificationRequest.class)))
                .thenThrow(new IllegalStateException("boom"));
        when(fcmService.sendToToken(eq("token-2"), any(PushNotificationRequest.class)))
                .thenReturn(DeliveryResult.success());

        service.procesar(mala);
        service.procesar(buena);

        assertEquals(EstadoEnvio.PENDIENTE, mala.getEstadoEnvio());
        assertEquals(EstadoEnvio.ENVIADO, buena.getEstadoEnvio());
    }

    @Test
    void liberaLoTomadoHaceMasDelLimite() {
        when(logRepository.liberarTomadosAntesDe(any(), eq(EstadoEnvio.EN_PROCESO), eq(EstadoEnvio.PENDIENTE)))
                .thenReturn(3);

        service.liberarColgados();

        ArgumentCaptor<LocalDateTime> limite = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(logRepository).liberarTomadosAntesDe(limite.capture(), eq(EstadoEnvio.EN_PROCESO),
                eq(EstadoEnvio.PENDIENTE));
        LocalDateTime esperado = LocalDateTime.now().minusMinutes(10);
        assertTrue(Math.abs(java.time.Duration.between(esperado, limite.getValue()).getSeconds()) < 5,
                "el limite es ahora menos el timeout");
    }

    @Test
    void terminaAunqueElUltimoEnvioFalle() {
        NotificacionEnvioLog fila = fila(5L);
        when(logRepository.existsByNotificacionIdAndEstadoEnvioInAndIdNot(eq(1L), anyList(), eq(5L)))
                .thenReturn(false);

        service.handleResult(fila, notificacion,
                DeliveryResult.failure("payload invalido", MessagingErrorCode.INVALID_ARGUMENT));

        assertEquals(EstadoNotificacion.FINALIZADA, notificacion.getEstado(),
                "FALLO_ENVIO es terminal: no hay nada mas que esperar");
    }

    @Test
    void noTerminaMientrasQuedenEnviosDeLaTanda() {
        NotificacionEnvioLog fila = fila(5L);
        when(logRepository.existsByNotificacionIdAndEstadoEnvioInAndIdNot(eq(1L), anyList(), eq(5L)))
                .thenReturn(true);

        service.handleResult(fila, notificacion, DeliveryResult.success());

        assertEquals(EstadoNotificacion.ACTIVA, notificacion.getEstado());
    }

    @Test
    void cuentaEnProcesoComoAbiertoPeroNoLaFilaActual() {
        NotificacionEnvioLog fila = fila(5L);

        service.handleResult(fila, notificacion, DeliveryResult.success());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.List<EstadoEnvio>> estados = ArgumentCaptor.forClass(java.util.List.class);
        verify(logRepository).existsByNotificacionIdAndEstadoEnvioInAndIdNot(eq(1L), estados.capture(), eq(5L));
        assertTrue(estados.getValue().contains(EstadoEnvio.EN_PROCESO));
        assertTrue(estados.getValue().contains(EstadoEnvio.PENDIENTE));
        assertTrue(!estados.getValue().contains(EstadoEnvio.FALLO_ENVIO), "FALLO_ENVIO no se reintenta");
    }

    @Test
    void unErrorTransitorioNoTerminaLaNotificacion() {
        NotificacionEnvioLog fila = fila(5L);

        service.handleResult(fila, notificacion,
                DeliveryResult.transientError("caido", MessagingErrorCode.UNAVAILABLE));

        assertEquals(EstadoNotificacion.ACTIVA, notificacion.getEstado());
        verify(logRepository, org.mockito.Mockito.never())
                .existsByNotificacionIdAndEstadoEnvioInAndIdNot(anyLong(), anyList(), anyLong());
    }
}
