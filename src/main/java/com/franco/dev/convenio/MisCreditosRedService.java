package com.franco.dev.convenio;

import com.franco.dev.domain.financiero.dto.ConvenioRedCompra;
import com.franco.dev.domain.financiero.dto.ConvenioRedCompras;
import com.franco.dev.domain.financiero.dto.ConvenioRemoto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Crédito de la persona en sesión en cada empresa de la red de convenios (#746), para la PWA (pwa #191).
 *
 * Lo arma la empleadora con lo que ya tiene: el límite que asignó ({@code limite_empleadora}) y lo que las otras
 * empresas le mandaron y todavía no se descontó ({@code venta_red} EMPLEADORA VIGENTE o EN_RECLAMO menos sus
 * descuentos vigentes, el mismo remanente que usa {@link VentaRedDescuentos}). No consulta a la otra empresa.
 *
 * La empresa par que ya muestra {@code convenioOtraEmpresa} (mismo host que {@code convenio.remoto.url}) se omite,
 * para no mostrar dos tarjetas de la misma empresa.
 */
@Service
public class MisCreditosRedService {

    private final JdbcTemplate jdbc;
    private final String hostRemotoViejo;

    public MisCreditosRedService(JdbcTemplate jdbc, @Value("${convenio.remoto.url:}") String urlRemotoViejo) {
        this.jdbc = jdbc;
        this.hostRemotoViejo = host(urlRemotoViejo);
    }

    /** Del funcionario activo de esa persona; lista vacía si no es funcionario. */
    public List<ConvenioRemoto> dePersona(Long personaId) {
        Long f = funcionarioDe(personaId);
        return f == null ? Collections.emptyList() : deFuncionario(f);
    }

    /** Tope de compras por empresa: la lista se corta acá y {@code total} dice cuántas hay. */
    static final int TOPE_COMPRAS = 100;
    /** Tope del detalle que se devuelve por compra; si es más largo no se manda (un JSON cortado no sirve). */
    static final int TOPE_DETALLE = 16 * 1024;

    /**
     * Compras abiertas (VIGENTE o EN_RECLAMO) de la persona en cada empresa de la red, las mismas que suma «utilizado»
     * en {@link #dePersona}, con su pendiente. Más nuevas primero, hasta {@link #TOPE_COMPRAS} por empresa.
     */
    public List<ConvenioRedCompras> comprasDePersona(Long personaId) {
        Long f = funcionarioDe(personaId);
        return f == null ? Collections.emptyList() : comprasDeFuncionario(f);
    }

    private Long funcionarioDe(Long personaId) {
        if (personaId == null) return null;
        List<Long> f = jdbc.queryForList("select id from personas.funcionario where persona_id = ? and activo = true"
                + " order by id desc limit 1", Long.class, personaId);
        return f.isEmpty() ? null : f.get(0);
    }

    private static final String PENDIENTE = "v.monto - coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d"
            + " where d.venta_red_id = v.id and d.rol = 'EMPLEADORA' and d.vigente), 0)";

    /** Empresas de la red que se le muestran a ese funcionario (sin la de la tarjeta vieja), con límite y utilizado. */
    private List<Map<String, Object>> empresas(Long funcionarioId) {
        List<Map<String, Object>> filas = jdbc.queryForList("select ep.id, ep.nombre, ep.url_api, l.limite,"
                + " coalesce((select sum(" + PENDIENTE + ")"
                + "   from convenio.venta_red v where v.rol = 'EMPLEADORA' and v.funcionario_id = ? and v.empresa_par_id = ep.id"
                + "   and v.estado in ('VIGENTE', 'EN_RECLAMO')), 0) as utilizado"
                + " from convenio.empresa_par ep"
                + " left join convenio.limite_empleadora l on l.empresa_par_id = ep.id and l.funcionario_id = ?"
                + " where ep.activo = true and ("
                + "   (l.funcionario_id is not null and exists (select 1 from convenio.adhesion a where a.funcionario_id = ?"
                + "     and a.empresa_par_id = ep.id and a.activo = true))"
                + "   or exists (select 1 from convenio.venta_red v where v.rol = 'EMPLEADORA' and v.funcionario_id = ?"
                + "     and v.empresa_par_id = ep.id and v.estado in ('VIGENTE', 'EN_RECLAMO')))"
                + " order by ep.id", funcionarioId, funcionarioId, funcionarioId, funcionarioId);
        List<Map<String, Object>> r = new ArrayList<>();
        for (Map<String, Object> m : filas) {
            if (hostRemotoViejo != null && hostRemotoViejo.equals(host((String) m.get("url_api")))) continue;
            r.add(m);
        }
        return r;
    }

    List<ConvenioRemoto> deFuncionario(Long funcionarioId) {
        List<ConvenioRemoto> r = new ArrayList<>();
        for (Map<String, Object> m : empresas(funcionarioId)) {
            BigDecimal utilizado = (BigDecimal) m.get("utilizado");
            if (utilizado.signum() < 0) utilizado = BigDecimal.ZERO;
            r.add(new ConvenioRemoto(String.valueOf(m.get("nombre")), numero(m.get("limite")), utilizado.doubleValue()));
        }
        return r;
    }

    List<ConvenioRedCompras> comprasDeFuncionario(Long funcionarioId) {
        List<ConvenioRedCompras> r = new ArrayList<>();
        for (Map<String, Object> e : empresas(funcionarioId)) {
            Object par = e.get("id");
            Integer total = jdbc.queryForObject("select count(*) from convenio.venta_red v where v.rol = 'EMPLEADORA'"
                    + " and v.funcionario_id = ? and v.empresa_par_id = ? and v.estado in ('VIGENTE', 'EN_RECLAMO')",
                    Integer.class, funcionarioId, par);
            List<ConvenioRedCompra> compras = jdbc.query("select v.id, to_char(v.fecha, 'YYYY-MM-DD\"T\"HH24:MI:SSTZH:TZM') as fecha,"
                    + " v.numero_comprobante, greatest(" + PENDIENTE + ", 0) as pendiente, v.monto_original, v.estado, v.periodo,"
                    + " v.fuera_termino, case when length(v.detalle::text) <= " + TOPE_DETALLE + " then v.detalle::text end as detalle"
                    + " from convenio.venta_red v where v.rol = 'EMPLEADORA' and v.funcionario_id = ? and v.empresa_par_id = ?"
                    + " and v.estado in ('VIGENTE', 'EN_RECLAMO') order by v.fecha desc, v.id desc limit " + TOPE_COMPRAS,
                    (rs, i) -> new ConvenioRedCompra(rs.getLong("id"), rs.getString("fecha"), rs.getString("numero_comprobante"),
                            numero(rs.getBigDecimal("pendiente")), numero(rs.getBigDecimal("monto_original")), rs.getString("estado"),
                            rs.getString("periodo"), rs.getBoolean("fuera_termino"), rs.getString("detalle")),
                    funcionarioId, par);
            r.add(new ConvenioRedCompras(String.valueOf(e.get("nombre")), total, compras));
        }
        return r;
    }

    private static double numero(Object o) {
        return o == null ? 0d : new BigDecimal(String.valueOf(o)).doubleValue();
    }

    /** Host en minúsculas, sin esquema, puerto ni ruta; {@code null} si está vacío o no se entiende. */
    static String host(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        String u = url.trim();
        if (!u.contains("://")) u = "https://" + u;
        try {
            String h = URI.create(u).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
