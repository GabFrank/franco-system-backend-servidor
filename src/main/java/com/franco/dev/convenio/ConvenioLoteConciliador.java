package com.franco.dev.convenio;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Conciliación diaria de lotes de cierre con cada empresa par (#746 F4): le pide a la par estado, versión, total y hash
 * de los lotes de los últimos 120 días y deja CONVENIO_LOTE_DESCUADRE en el log por cada diferencia. No corrige nada:
 * las diferencias las resuelven las administraciones. Un lote tocado en la última hora se saltea (puede haber un
 * mensaje en vuelo). Con la red apagada no hace nada.
 */
@Component
public class ConvenioLoteConciliador {

    private static final Logger log = LoggerFactory.getLogger(ConvenioLoteConciliador.class);
    private static final String QUERY = "query($uuids:[String]!){ convenioLoteEstado(uuids:$uuids){ uuid estado version total hash } }";

    private final ConvenioConfig config;
    private final EmpresaParService empresas;
    private final ConvenioParCliente parCliente;
    private final JdbcTemplate jdbc;

    public ConvenioLoteConciliador(ConvenioConfig config, EmpresaParService empresas, ConvenioParCliente parCliente, JdbcTemplate jdbc) {
        this.config = config;
        this.empresas = empresas;
        this.parCliente = parCliente;
        this.jdbc = jdbc;
    }

    /** Concilia todas las pares activas; devuelve la cantidad de descuadres encontrados. */
    public int conciliarTodas() {
        if (!config.habilitada()) return 0;
        int n = 0;
        for (Map<String, Object> p : empresas.listar()) {
            if (!Boolean.TRUE.equals(p.get("activo"))) continue;
            Long parId = ((Number) p.get("id")).longValue();
            try {
                n += conciliar(parId).size();
                n += ventasTardias(parId).size();
            } catch (RuntimeException e) {
                log.warn("CONVENIO_LOTE conciliación con la par {} no hecha: {}", parId, e.getMessage());
            }
        }
        return n;
    }

    /** Devuelve los descuadres con la par (uuid, campo, local, remoto), y los deja en el log. */
    public List<Map<String, Object>> conciliar(Long empresaParId) {
        List<Map<String, Object>> descuadres = new ArrayList<>();
        if (!config.habilitada()) return descuadres;
        List<Map<String, Object>> locales = jdbc.queryForList("select uuid::text as uuid, estado, version, total, trim(hash_sha256) as hash"
                + " from convenio.lote where empresa_par_id = ? and creado_en > now() - interval '120 days'"
                + " and actualizado_en < now() - interval '1 hour' order by id", empresaParId);
        if (locales.isEmpty()) return descuadres;
        Map<String, Object> par = empresas.buscar(empresaParId);
        Map<String, JsonNode> remotos = new LinkedHashMap<>();
        for (int i = 0; i < locales.size(); i += 500) {
            List<String> uuids = new ArrayList<>();
            for (Map<String, Object> l : locales.subList(i, Math.min(locales.size(), i + 500))) uuids.add((String) l.get("uuid"));
            Map<String, Object> vars = new LinkedHashMap<>();
            vars.put("uuids", uuids);
            JsonNode data = parCliente.ejecutar(empresaParId, String.valueOf(par.get("url_api")), QUERY, vars);
            for (JsonNode n : data.path("convenioLoteEstado")) remotos.put(n.path("uuid").asText(), n);
        }
        for (Map<String, Object> l : locales) {
            String uuid = (String) l.get("uuid");
            JsonNode r = remotos.get(uuid);
            if (r == null) {
                descuadre(descuadres, empresaParId, uuid, "existe", "si", "no");
                continue;
            }
            if (!Objects.equals(l.get("estado"), r.path("estado").asText(null)))
                descuadre(descuadres, empresaParId, uuid, "estado", l.get("estado"), r.path("estado").asText(null));
            if (((Number) l.get("version")).intValue() != r.path("version").asInt(-1))
                descuadre(descuadres, empresaParId, uuid, "version", l.get("version"), r.path("version").asText(null));
            if (!mismoMonto((BigDecimal) l.get("total"), r.path("total").asText(null)))
                descuadre(descuadres, empresaParId, uuid, "total", l.get("total"), r.path("total").asText(null));
            if (!Objects.equals(l.get("hash"), r.path("hash").isNull() ? null : r.path("hash").asText(null)))
                descuadre(descuadres, empresaParId, uuid, "hash", l.get("hash"), r.path("hash").asText(null));
        }
        return descuadres;
    }

    /**
     * A7: recuenta las ventas a crédito del período de cada lote de la acreedora (no anulado, últimos 120 días) y deja
     * CONVENIO_LOTE_VENTAS_TARDIAS por cada sucursal cuyo recuento subió (llegaron ventas por réplica después de proponer).
     * Esas cuotas no están en ningún lote, así que entran solas en el lote siguiente. Devuelve (uuid, sucursal, antes, ahora).
     */
    public List<Map<String, Object>> ventasTardias(Long empresaParId) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!config.habilitada()) return out;
        for (Map<String, Object> l : jdbc.queryForList("select id, uuid::text as uuid, id_remoto_funcionario, inicio, corte from convenio.lote"
                + " where empresa_par_id = ? and rol_propio = 'ACREEDORA' and estado <> 'ANULADO' and conteo_ventas_por_sucursal is not null"
                + " and creado_en > now() - interval '120 days' order by id", empresaParId)) {
            Map<String, Long> antes = new LinkedHashMap<>();
            for (Map<String, Object> f : jdbc.queryForList("select key, value from jsonb_each_text((select conteo_ventas_por_sucursal from convenio.lote where id = ?))", l.get("id")))
                antes.put(String.valueOf(f.get("key")), Long.parseLong(String.valueOf(f.get("value"))));
            Map<String, Long> ahora = CierreConvenioService.conteo(jdbc, empresaParId, (String) l.get("id_remoto_funcionario"),
                    ((java.sql.Timestamp) l.get("inicio")).toLocalDateTime(), ((java.sql.Timestamp) l.get("corte")).toLocalDateTime(),
                    ((Number) l.get("id")).longValue());
            for (Map.Entry<String, Long> e : ahora.entrySet()) {
                long a = antes.getOrDefault(e.getKey(), 0L);
                if (e.getValue() > a) {
                    log.warn("CONVENIO_LOTE_VENTAS_TARDIAS lote {} par {} sucursal {}: {} ventas al proponer, {} ahora (entran en el lote siguiente)",
                            l.get("uuid"), empresaParId, e.getKey(), a, e.getValue());
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("uuid", l.get("uuid"));
                    m.put("sucursal", e.getKey());
                    m.put("antes", a);
                    m.put("ahora", e.getValue());
                    out.add(m);
                }
            }
        }
        return out;
    }

    private static boolean mismoMonto(BigDecimal local, String remoto) {
        if (local == null || remoto == null) return local == null && remoto == null;
        return local.compareTo(new BigDecimal(remoto)) == 0;
    }

    private static void descuadre(List<Map<String, Object>> out, Long parId, String uuid, String campo, Object local, Object remoto) {
        log.warn("CONVENIO_LOTE_DESCUADRE lote {} con la par {}: {} local={} remoto={}", uuid, parId, campo, local, remoto);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("uuid", uuid);
        d.put("campo", campo);
        d.put("local", local == null ? null : String.valueOf(local));
        d.put("remoto", remoto == null ? null : String.valueOf(remoto));
        out.add(d);
    }
}
