package com.franco.dev.convenio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Envía la bandeja de salida a las empresas par (#746) cada 30 s. Con la red apagada no hace nada: la bandeja
 * queda congelada y se reanuda al prenderla. Un envío que agota los intentos queda en ERROR y se loguea con
 * la marca CONVENIO_BANDEJA_ERROR (la toma el monitor FRC) además de verse en convenioBandeja(estado: "ERROR").
 */
@Component
public class ConvenioBandejaScheduler {

    private static final Logger log = LoggerFactory.getLogger(ConvenioBandejaScheduler.class);
    static final String RECIBIR = "mutation($uuid: String!, $tipo: String!, $payload: String!) {"
            + " convenioRecibir(uuid: $uuid, tipo: $tipo, payload: $payload) }";

    private final ConvenioConfig config;
    private final BandejaSalidaService bandeja;
    private final EmpresaParService empresas;
    private final ConvenioParCliente cliente;

    public ConvenioBandejaScheduler(ConvenioConfig config, BandejaSalidaService bandeja, EmpresaParService empresas,
                                    ConvenioParCliente cliente) {
        this.config = config;
        this.bandeja = bandeja;
        this.empresas = empresas;
        this.cliente = cliente;
    }

    @Scheduled(fixedDelayString = "${convenio.bandeja.intervalo-ms:30000}", initialDelayString = "${convenio.bandeja.demora-inicial-ms:60000}")
    public void ejecutar() {
        if (!config.habilitada()) return;
        procesar(50);
    }

    /** Una pasada: reclama hasta {@code limite} envíos y los manda. Devuelve cuántos salieron bien. */
    public int procesar(int limite) {
        List<Map<String, Object>> filas = new java.util.ArrayList<>(bandeja.reclamar(limite));
        // El RETURNING del update no respeta el «order by id» de la subconsulta: se ordena acá para enviar en el orden
        // en que se encolaron (un DESCUENTO_REVERTIDO no tiene que salir antes que su DESCUENTO_APLICADO).
        filas.sort(java.util.Comparator.comparingLong(f -> ((Number) f.get("id")).longValue()));
        int ok = 0;
        for (Map<String, Object> f : filas) {
            long id = ((Number) f.get("id")).longValue();
            int intentos = ((Number) f.get("intentos")).intValue();
            Long empresaId = ((Number) f.get("empresa_par_id")).longValue();
            try {
                Map<String, Object> empresa = empresas.buscar(empresaId);
                if (empresa == null || !Boolean.TRUE.equals(empresa.get("activo")))
                    throw new IllegalStateException("Empresa par inactiva o inexistente: " + empresaId);
                Map<String, Object> vars = new HashMap<>();
                vars.put("uuid", String.valueOf(f.get("uuid")));
                vars.put("tipo", f.get("tipo"));
                vars.put("payload", f.get("payload"));
                cliente.ejecutar(empresaId, String.valueOf(empresa.get("url_api")), RECIBIR, vars);
                bandeja.marcarEnviado(id);
                ok++;
            } catch (RuntimeException e) {
                if (ConvenioErrorPermanente.es(e.getMessage())) {
                    bandeja.marcarErrorPermanente(id, intentos, e.getMessage());
                    log.error("CONVENIO_BANDEJA_ERROR envío {} a la empresa par {} rechazado sin reintento: {}",
                            f.get("uuid"), empresaId, e.getMessage());
                } else if (bandeja.marcarFallo(id, intentos, e.getMessage())) {
                    log.error("CONVENIO_BANDEJA_ERROR envío {} a la empresa par {} quedó en ERROR tras {} intentos: {}",
                            f.get("uuid"), empresaId, intentos + 1, e.getMessage());
                } else {
                    log.warn("Convenio: envío {} a la empresa par {} falló (intento {}): {}", f.get("uuid"), empresaId,
                            intentos + 1, e.getMessage());
                }
            }
        }
        return ok;
    }
}
