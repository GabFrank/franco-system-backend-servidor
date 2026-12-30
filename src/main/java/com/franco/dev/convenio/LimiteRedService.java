package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lado EMPLEADORA (#830): el crédito de cada funcionario adherido en cada empresa de la red, para verlo y cambiarlo.
 * El crédito actual se le pregunta a la otra empresa; si no contesta, la lista sale igual con lo que se sabe acá y un
 * aviso. El cambio lo hace {@link VentaRedService#asignarLimite}.
 */
@Service
public class LimiteRedService {

    private static final Logger log = LoggerFactory.getLogger(LimiteRedService.class);
    static final String CONSULTA = "query($ids:[String]!){ convenioCreditoFuncionarios(idsRemotos:$ids){ idRemoto estado credito } }";
    private static final int TANDA = 500;

    /** Con tipos propios y no un Map: el esquema GraphQL necesita saber qué lista trae {@code filas}. */
    public static class Limites {
        private final String aviso;
        private final List<Map<String, Object>> filas;

        Limites(String aviso, List<Map<String, Object>> filas) {
            this.aviso = aviso;
            this.filas = filas;
        }

        /** Empresas que no contestaron; null si contestaron todas. */
        public String getAviso() {
            return aviso;
        }

        public List<Map<String, Object>> getFilas() {
            return filas;
        }
    }

    private final JdbcTemplate jdbc;
    private final ConvenioParCliente parCliente;

    public LimiteRedService(JdbcTemplate jdbc, ConvenioParCliente parCliente) {
        this.jdbc = jdbc;
        this.parCliente = parCliente;
    }

    public Limites listar() {
        List<Map<String, Object>> filas = jdbc.queryForList("select ep.id as empresa_par_id, ep.nombre as empresa, ep.url_api,"
                + " f.id as funcionario_id, p.nombre, p.documento, l.limite as limite_asignado,"
                + " coalesce((select sum(v.monto - coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d"
                + "     where d.venta_red_id = v.id and d.rol = 'EMPLEADORA' and d.vigente), 0))"
                + "   from convenio.venta_red v where v.rol = 'EMPLEADORA' and v.funcionario_id = f.id and v.empresa_par_id = ep.id"
                + "   and v.estado in ('VIGENTE', 'EN_RECLAMO')), 0) as pendiente,"
                // el último envío de este límite: hasta que salga, la otra empresa sigue con el anterior
                + " (select b.estado from convenio.bandeja_salida b where b.empresa_par_id = ep.id and b.tipo = 'LIMITE_ASIGNADO'"
                + "   and b.payload->>'idRemotoFuncionario' = cast(f.id as text) order by b.id desc limit 1) as envio"
                + " from convenio.adhesion a join convenio.empresa_par ep on ep.id = a.empresa_par_id"
                + " join personas.funcionario f on f.id = a.funcionario_id join personas.persona p on p.id = f.persona_id"
                + " left join convenio.limite_empleadora l on l.funcionario_id = f.id and l.empresa_par_id = ep.id"
                + " where a.activo and ep.activo and f.activo order by p.nombre, ep.nombre, f.id");
        Map<Long, List<Map<String, Object>>> porPar = new LinkedHashMap<>();
        for (Map<String, Object> f : filas)
            porPar.computeIfAbsent(((Number) f.get("empresa_par_id")).longValue(), k -> new ArrayList<>()).add(f);

        List<String> avisos = new ArrayList<>();
        for (Map.Entry<Long, List<Map<String, Object>>> e : porPar.entrySet()) {
            Map<String, JsonNode> remotos;
            try {
                remotos = consultar(e.getKey(), e.getValue());
            } catch (RuntimeException ex) {
                Object empresa = e.getValue().get(0).get("empresa");
                log.warn("CONVENIO_LIMITES_SIN_RESPUESTA par={} {}", e.getKey(), ex.getMessage());
                avisos.add("No se pudo consultar el crédito actual en " + empresa + ". Se muestra solo el límite asignado desde acá.");
                continue;
            }
            for (Map<String, Object> f : e.getValue()) {
                JsonNode r = remotos.get(String.valueOf(f.get("funcionario_id")));
                f.put("estado_vinculo", r == null ? "SIN_VINCULO" : r.path("estado").asText());
                f.put("credito_actual", r == null || !r.hasNonNull("credito") ? null : r.get("credito").asText());
            }
        }
        for (Map<String, Object> f : filas) {
            f.remove("url_api");
            BigDecimal asignado = (BigDecimal) f.get("limite_asignado");
            f.put("limite_asignado", asignado == null ? null : VentaRedHash.monto(asignado));
            f.put("pendiente", ((BigDecimal) f.get("pendiente")).max(BigDecimal.ZERO)
                    .setScale(0, java.math.RoundingMode.HALF_UP).toPlainString());
        }
        return new Limites(avisos.isEmpty() ? null : String.join(" ", avisos), filas);
    }

    private Map<String, JsonNode> consultar(Long par, List<Map<String, Object>> filas) {
        Map<String, JsonNode> r = new HashMap<>();
        for (int i = 0; i < filas.size(); i += TANDA) {
            List<String> ids = new ArrayList<>();
            for (Map<String, Object> f : filas.subList(i, Math.min(filas.size(), i + TANDA))) ids.add(String.valueOf(f.get("funcionario_id")));
            Map<String, Object> vars = new HashMap<>();
            vars.put("ids", ids);
            JsonNode data = parCliente.ejecutar(par, String.valueOf(filas.get(0).get("url_api")), CONSULTA, vars);
            for (JsonNode n : data.path("convenioCreditoFuncionarios")) r.put(n.path("idRemoto").asText(), n);
        }
        return r;
    }
}
