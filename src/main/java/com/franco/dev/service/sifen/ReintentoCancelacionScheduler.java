package com.franco.dev.service.sifen;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.enums.EstadoDE;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.operaciones.enums.VentaEstado;
import com.franco.dev.repository.financiero.DocumentoElectronicoRepository.CancelacionPorReintentar;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.operaciones.VentaService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

import javax.annotation.PreDestroy;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Vuelve a pedirle a SIFEN la cancelacion de las facturas que quedaron vigentes con su venta cancelada.
 * <p>
 * Cancelar una venta manda el evento una sola vez, y SIFEN responde «0100 Error Inesperado» a cerca de 1 de
 * cada 4, sin relacion con el documento: al repetirlo sale. Plan:
 * docs/manuales-implementacion/sifen/PLAN-REINTENTO-CANCELACION-SIFEN.md
 * <p>
 * Los eventos son reales e irreversibles: corre donde SIFEN esta prendido, salvo que se
 * apague con {@code sifen.cancelacion.reintento.enabled=false}.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = {"sifen.enabled", "sifen.cancelacion.reintento.enabled"}, havingValue = "true")
public class ReintentoCancelacionScheduler {

    /** Fallas de SIFEN, no del pedido. Con cualquier otro codigo (4009 fuera de plazo, 4002, 2450) no se insiste. */
    static final List<String> CODIGOS_REINTENTABLES =
            Collections.unmodifiableList(Arrays.asList("0100", "3590", "0160"));
    private static final String CDC_ENCONTRADO = "0422";

    private final DocumentoElectronicoService documentoElectronicoService;
    private final SifenService sifenService;
    private final VentaService ventaService;

    /** Hilo propio: SIFEN puede tardar 45 s en no contestar y no debe frenar a las demas tareas. */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sifen-reintento-cancelacion");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean corriendo = new AtomicBoolean(false);

    public ReintentoCancelacionScheduler(DocumentoElectronicoService documentoElectronicoService,
                                         SifenService sifenService, VentaService ventaService) {
        this.documentoElectronicoService = documentoElectronicoService;
        this.sifenService = sifenService;
        this.ventaService = ventaService;
    }

    @PreDestroy
    void cerrar() {
        executor.shutdownNow();
    }

    @Scheduled(fixedDelayString = "${sifen.cancelacion.reintento.fixed-delay:1800000}", initialDelay = 120000)
    public void programado() {
        if (!corriendo.compareAndSet(false, true)) {
            log.warn("Reintento de cancelaciones: la corrida anterior sigue; se saltea esta");
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    reintentar();
                } catch (Exception e) {
                    log.error("Reintento de cancelaciones: error inesperado", e);
                } finally {
                    corriendo.set(false);
                }
            });
        } catch (RuntimeException e) {
            corriendo.set(false);   // no llego a correr, su finally tampoco
            throw e;
        }
    }

    void reintentar() {
        List<CancelacionPorReintentar> pendientes =
                documentoElectronicoService.findCancelacionesPorReintentar(CODIGOS_REINTENTABLES);
        if (pendientes.isEmpty()) {
            return;
        }
        log.info("Reintento de cancelaciones: {} factura(s) vigentes con la venta cancelada", pendientes.size());
        for (CancelacionPorReintentar p : pendientes) {
            if (EstadoDE.APROBADO.name().equals(p.getEstado())) {
                String codigo;
                try {
                    // Si SIFEN ya la cancelo y se perdio la respuesta, esto deja el documento CANCELADO.
                    codigo = sifenService.consultarDE(p.getCdc()).getdCodRes();
                } catch (TransactionException e) {
                    // Fallo guardar lo que SIFEN contesto por este documento: es de el, no de SIFEN.
                    log.error("Reintento de cancelaciones: no se pudo actualizar el CDC {}; se saltea", p.getCdc(), e);
                    continue;
                } catch (RuntimeException e) {
                    log.warn("Reintento de cancelaciones: SIFEN no responde, se corta hasta la proxima: {}", e.getMessage());
                    return;
                }
                // La consulta puede dejar el documento RECHAZADO (con 0420, por ejemplo), y ahi la baja inactivaria
                // la factura sin haberla cancelado.
                EstadoDE estado = documentoElectronicoService.findByCdc(p.getCdc())
                        .map(DocumentoElectronico::getEstado).orElse(null);
                if (!CDC_ENCONTRADO.equals(codigo)
                        || (estado != EstadoDE.APROBADO && estado != EstadoDE.CANCELADO)) {
                    log.error("Reintento de cancelaciones: SIFEN responde {} y el documento queda {}: CDC {}, venta {}/{};"
                            + " no se toca, revisar a mano", codigo, estado, p.getCdc(), p.getVentaId(), p.getSucursalId());
                    continue;
                }
            }
            try {
                Venta venta = ventaService.findByIdAndSucursalId(p.getVentaId(), p.getSucursalId());
                if (venta == null || venta.getEstado() != VentaEstado.CANCELADA) {
                    continue;   // la reactivaron mientras tanto
                }
                ventaService.darDeBajaFactura(venta, false);
            } catch (RuntimeException e) {
                log.error("Reintento de cancelaciones: fallo la venta {}/{}", p.getVentaId(), p.getSucursalId(), e);
            }
        }
    }
}
