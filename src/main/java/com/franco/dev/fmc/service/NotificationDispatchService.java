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
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class NotificationDispatchService {

    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationDispatchService.class);

    private final NotificacionEnvioLogRepository notificacionEnvioLogRepository;
    private final NotificacionRepository notificacionRepository;

    private final FCMService fcmService;
    private final InicioSesionService inicioSesionService;
    private final Optional<MeterRegistry> meterRegistry;

    @Value("${app.notifications.batch-size:25}")
    private int batchSize;

    @Value("${app.notifications.max-attempts:5}")
    private int maxAttempts;

    /**
     * Minutos que una fila puede estar EN_PROCESO antes de que el job la
     * devuelva a la cola. Una tanda de 25 envios tarda segundos; si pasa de
     * esto, quien la tomo ya no existe (reinicio, despliegue).
     */
    @Value("${app.notifications.en-proceso-timeout-minutos:10}")
    private int enProcesoTimeoutMinutos = 10;

    private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    public NotificationDispatchService(
            NotificacionEnvioLogRepository notificacionEnvioLogRepository,
            NotificacionRepository notificacionRepository,
            FCMService fcmService,
            InicioSesionService inicioSesionService,
            Optional<MeterRegistry> meterRegistry,
            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.notificacionEnvioLogRepository = notificacionEnvioLogRepository;
        this.notificacionRepository = notificacionRepository;
        this.fcmService = fcmService;
        this.inicioSesionService = inicioSesionService;
        this.meterRegistry = meterRegistry;
        this.transactionTemplate = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${app.notifications.dispatch-interval:5000}")
    public void scheduledDispatch() {
        dispatchInternal();
    }

    @Async("notificationExecutor")
    public void dispatchAsync() {
        dispatchInternal();
    }

    protected void dispatchInternal() {
        List<NotificacionEnvioLog> batch = fetchAndLockBatch();
        if (batch.isEmpty()) {
            return;
        }

        for (NotificacionEnvioLog target : batch) {
            procesar(target);
        }
    }

    /**
     * Un destino por vez, y un error en uno no corta la tanda (#718): antes una
     * excepcion dejaba EN_PROCESO para siempre a este y a todos los que venian
     * detras. Lo que falle aca se trata como error transitorio, con su
     * presupuesto de reintentos. Si ni siquiera se puede guardar, la fila queda
     * EN_PROCESO y la recupera {@link #liberarColgados()}.
     */
    void procesar(NotificacionEnvioLog target) {
        Notificacion notificacion = target.getNotificacion();
        DeliveryResult result;
        try {
            PushNotificationRequest request = new PushNotificationRequest();
            request.setTitle(notificacion.getTitulo());
            request.setMessage(notificacion.getMensaje());
            request.setData(notificacion.getData());
            request.setType(notificacion.getTipo());
            result = fcmService.sendToToken(target.getTokenFcm(), request);
        } catch (RuntimeException e) {
            LOGGER.error("Error inesperado enviando el push {}", target.getId(), e);
            result = DeliveryResult.transientError("Error inesperado: " + e.getMessage(), null);
        }
        try {
            handleResult(target, notificacion, result);
            target.setTomadoEn(null);
            notificacionEnvioLogRepository.save(target);
            notificacionRepository.save(notificacion);
        } catch (RuntimeException e) {
            LOGGER.error("No se pudo registrar el resultado del push {}", target.getId(), e);
        }
    }

    /**
     * Devuelve a PENDIENTE lo que quedo EN_PROCESO por un reinicio o un
     * despliegue en plena tanda (#718). Sin esto esos push no salian nunca y
     * la notificacion no llegaba a FINALIZADA.
     */
    @Scheduled(fixedDelayString = "${app.notifications.recuperar-interval:60000}")
    public void liberarColgados() {
        LocalDateTime limite = LocalDateTime.now().minusMinutes(enProcesoTimeoutMinutos);
        Integer liberados = transactionTemplate.execute(status -> notificacionEnvioLogRepository
                .liberarTomadosAntesDe(limite, EstadoEnvio.EN_PROCESO, EstadoEnvio.PENDIENTE));
        if (liberados != null && liberados > 0) {
            LOGGER.warn("{} push quedaron EN_PROCESO mas de {} min: vuelven a la cola", liberados,
                    enProcesoTimeoutMinutos);
            meter("notifications.recuperados");
        }
    }

    private synchronized List<NotificacionEnvioLog> fetchAndLockBatch() {
        return transactionTemplate.execute(status -> {
            List<NotificacionEnvioLog> pendientes = notificacionEnvioLogRepository.findBatchByEstado(
                    EstadoEnvio.PENDIENTE, PageRequest.of(0, batchSize));

            if (pendientes.isEmpty()) {
                return java.util.Collections.emptyList();
            }

            LocalDateTime ahora = LocalDateTime.now();
            for (NotificacionEnvioLog target : pendientes) {
                target.setEstadoEnvio(EstadoEnvio.EN_PROCESO);
                target.setTomadoEn(ahora);
            }
            return notificacionEnvioLogRepository.saveAll(pendientes);
        });
    }

    /**
     * Antepone el codigo de FCM al mensaje. Sin el codigo, mensaje_error queda
     * como texto libre y no hay forma de filtrar ni alertar por tipo de fallo.
     */
    private static String detalleError(DeliveryResult result) {
        if (result.getErrorCode() == null) {
            return result.getMessage();
        }
        return "[" + result.getErrorCode() + "] " + result.getMessage();
    }

    void handleResult(NotificacionEnvioLog target, Notificacion notificacion, DeliveryResult result) {
        LocalDateTime now = LocalDateTime.now();
        String detalle = detalleError(result);
        notificacion.setIntentosEnvio(Optional.ofNullable(notificacion.getIntentosEnvio()).orElse(0) + 1);
        int intentosDelDestino = Optional.ofNullable(target.getIntentos()).orElse(0) + 1;
        target.setIntentos(intentosDelDestino);
        switch (result.getOutcome()) {
            case SUCCESS:
                target.setEstadoEnvio(EstadoEnvio.ENVIADO);
                target.setFechaEnvio(now);
                target.setMensajeError(null);
                meter("notifications.success");
                break;
            case INVALID_TOKEN:
                target.setEstadoEnvio(EstadoEnvio.FALLO_DESTINO);
                target.setMensajeError(detalle);
                meter("notifications.invalid-token");
                inicioSesionService.clearToken(target.getTokenFcm());
                break;
            case TRANSIENT_ERROR:
                // El presupuesto es del destino, no de la notificacion: contarlo
                // en la notificacion lo repartia entre todos sus tokens y dejaba
                // a la mayoria sin ningun reintento real.
                if (intentosDelDestino >= maxAttempts) {
                    target.setEstadoEnvio(EstadoEnvio.CANCELADA);
                    target.setMensajeError(detalle);
                    meter("notifications.cancelled.max-attempts");
                } else {
                    target.setEstadoEnvio(EstadoEnvio.PENDIENTE);
                    target.setMensajeError(detalle);
                    meter("notifications.transient-error");
                }
                break;
            case FAILURE:
                target.setEstadoEnvio(EstadoEnvio.FALLO_ENVIO);
                target.setMensajeError(detalle);
                meter("notifications.failure");
                break;
        }
        notificacion.setUltimoError(detalle);
        if (!EstadoEnvio.PENDIENTE.equals(target.getEstadoEnvio())) {
            maybeFinalizeNotification(notificacion, target);
        }
    }

    /**
     * La notificacion termina cuando no le queda ningun envio por hacer, haya
     * salido bien o no.
     *
     * Antes solo se miraba tras un envio exitoso y contaba FALLO_ENVIO como
     * pendiente, que es terminal (la cola solo toma PENDIENTE): una
     * notificacion con un error permanente, o cuyo ultimo envio fallaba, no
     * terminaba nunca. Tampoco contaba EN_PROCESO, y la daba por terminada con
     * envios de la misma tanda todavia sin salir.
     *
     * La fila actual se excluye: en la base sigue EN_PROCESO hasta que el
     * despacho la guarde, despues de esto.
     */
    private void maybeFinalizeNotification(Notificacion notificacion, NotificacionEnvioLog target) {
        boolean quedanEnvios = target.getId() != null
                ? notificacionEnvioLogRepository.existsByNotificacionIdAndEstadoEnvioInAndIdNot(
                        notificacion.getId(), ENVIOS_ABIERTOS, target.getId())
                : notificacionEnvioLogRepository.existsByNotificacionIdAndEstadoEnvioIn(
                        notificacion.getId(), ENVIOS_ABIERTOS);
        if (!quedanEnvios) {
            notificacion.setEstado(EstadoNotificacion.FINALIZADA);
        }
    }

    private static final List<EstadoEnvio> ENVIOS_ABIERTOS = Arrays.asList(
            EstadoEnvio.PENDIENTE, EstadoEnvio.EN_PROCESO);

    private void meter(String name) {
        meterRegistry.ifPresent(registry -> registry.counter(name).increment());
    }
}
