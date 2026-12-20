package com.franco.dev.fmc.listener;

import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.fmc.event.SolicitudResultadoEvent;
import com.franco.dev.fmc.event.ValeResultadoEvent;
import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.fmc.service.NotificationTemplateService;
import com.franco.dev.fmc.service.PushNotificationService;
import com.franco.dev.service.personas.UsuarioService;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Collections;
import java.util.function.Supplier;

@Component
@AllArgsConstructor
public class RrhhNotificationListener {

    private static final Logger LOGGER = LoggerFactory.getLogger(RrhhNotificationListener.class);

    private final PushNotificationService pushNotificationService;
    private final NotificationTemplateService notificationTemplateService;
    private final UsuarioService usuarioService;

    /**
     * Solo al funcionario del vale. Un fallo del aviso no puede tocar el pago ni el rechazo, que ya se guardaron.
     * REQUIRES_NEW: despues del commit, guardar sobre la transaccion terminada pierde el aviso sin dar error.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onValeResultado(ValeResultadoEvent event) {
        avisar(event.getPersonaId(), () -> notificationTemplateService.valeResultado(event),
                "el resultado del vale #" + event.getValeId());
    }

    /** Solo a quien hizo el pedido. Mismas reglas que el aviso del vale. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSolicitudResultado(SolicitudResultadoEvent event) {
        avisar(event.getPersonaId(), notificationTemplateService::solicitudRespondida,
                "la respuesta del pedido #" + event.getSolicitudId());
    }

    private void avisar(Long personaId, Supplier<PushNotificationRequest> aviso, String que) {
        if (personaId == null) return;
        try {
            Usuario usuario = usuarioService.findByPersonaId(personaId);
            if (usuario == null) return;
            PushNotificationRequest request = aviso.get();
            request.setUsuarioIds(Collections.singletonList(usuario.getId()));
            pushNotificationService.sendPushNotificationToToken(request);
        } catch (Exception e) {
            LOGGER.warn("No se pudo avisar {}: {}", que, e.getMessage());
        }
    }
}
