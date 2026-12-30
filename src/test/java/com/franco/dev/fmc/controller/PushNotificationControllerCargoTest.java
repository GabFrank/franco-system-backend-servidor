package com.franco.dev.fmc.controller;

import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.fmc.model.PushNotificationResponse;
import com.franco.dev.fmc.service.NotificationRoleService;
import com.franco.dev.fmc.service.NotificationTemplateService;
import com.franco.dev.fmc.service.PushNotificationService;
import com.franco.dev.fmc.model.VentaStockCriticoNotificationRequest;
import com.franco.dev.service.configuracion.NotificacionCargoService;
import com.franco.dev.service.configuracion.NotificacionPreferenciaService;
import com.franco.dev.service.empresarial.SucursalService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Los avisos que dispara la caja salen solo a los cargos que los tienen
 * asignados. Sin cargo no salen, y la caja recibe una respuesta normal: no es
 * un error suyo.
 */
class PushNotificationControllerCargoTest {

    private PushNotificationService push;
    private NotificationRoleService roles;
    private NotificacionCargoService cargos;
    private NotificacionPreferenciaService preferencias;
    private PushNotificationController controller;

    @BeforeEach
    void setUp() {
        push = mock(PushNotificationService.class);
        roles = mock(NotificationRoleService.class);
        preferencias = mock(NotificacionPreferenciaService.class);
        cargos = mock(NotificacionCargoService.class);
        controller = new PushNotificationController(push);
        ReflectionTestUtils.setField(controller, "notificationTemplateService", new NotificationTemplateService());
        ReflectionTestUtils.setField(controller, "notificationRoleService", roles);
        ReflectionTestUtils.setField(controller, "notificacionCargoService", cargos);
        ReflectionTestUtils.setField(controller, "notificacionPreferenciaService", preferencias);
        ReflectionTestUtils.setField(controller, "sucursalService", mock(SucursalService.class));
    }

    private ResponseEntity<PushNotificationResponse> avisar() {
        return controller.sendGastoNotification(10L, 2L, 3L, 50000.0, "CAJERO", "CENTRO");
    }

    @Test
    void conCargoAsignado_saleSoloALosDelCargo() {
        when(cargos.usuariosPorTipo("GASTO_REALIZADO")).thenReturn(Arrays.asList(5L, 7L));

        assertEquals(HttpStatus.ACCEPTED, avisar().getStatusCode());

        ArgumentCaptor<PushNotificationRequest> captor = ArgumentCaptor.forClass(PushNotificationRequest.class);
        verify(push).sendPushNotificationToToken(captor.capture());
        assertEquals(Arrays.asList(5L, 7L), captor.getValue().getUsuarioIds());
        assertEquals("GASTO_REALIZADO", captor.getValue().getType());
        assertTrue(captor.getValue().getMessage().contains("CENTRO"));
    }

    @Test
    void sinCargoAsignado_noSaleANadieAunqueTenganElRol() {
        when(cargos.usuariosPorTipo("GASTO_REALIZADO")).thenReturn(Collections.emptyList());

        assertEquals(HttpStatus.ACCEPTED, avisar().getStatusCode());

        verify(push, never()).sendPushNotificationToToken(any());
    }

    @Test
    void sinCargoAsignado_losDemasAvisosDeCajaTampocoSalenNiDanError() {
        VentaStockCriticoNotificationRequest stock = mock(VentaStockCriticoNotificationRequest.class, RETURNS_DEEP_STUBS);
        when(stock.getItems().isEmpty()).thenReturn(false);

        for (ResponseEntity<PushNotificationResponse> r : Arrays.asList(
                controller.sendRetiroNotification(1L, 2L, 3L, 1000.0, "CAJERO", "CENTRO"),
                controller.sendFacturaAltoValorNotification(1L, 2L, 5000000.0, "CLIENTE"),
                controller.sendVentaTransferenciaNotification(1L, 2L, 1000.0, "CAJERO", "CENTRO"),
                controller.sendDiferenciaMaletinNotification(1L, 2L, 50000.0, 0.0, 0.0, 0.0, "M1", "CENTRO"),
                controller.sendVentaStockCriticoNotification(stock))) {
            assertEquals(HttpStatus.ACCEPTED, r.getStatusCode(), String.valueOf(r.getBody()));
        }
        verify(push, never()).sendPushNotificationToToken(any());
    }
}
