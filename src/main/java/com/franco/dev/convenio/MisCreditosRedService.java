package com.franco.dev.convenio;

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
        if (personaId == null) return Collections.emptyList();
        List<Long> f = jdbc.queryForList("select id from personas.funcionario where persona_id = ? and activo = true"
                + " order by id desc limit 1", Long.class, personaId);
        return f.isEmpty() ? Collections.emptyList() : deFuncionario(f.get(0));
    }

    List<ConvenioRemoto> deFuncionario(Long funcionarioId) {
        List<Map<String, Object>> filas = jdbc.queryForList("select ep.id, ep.nombre, ep.url_api, l.limite,"
                + " coalesce((select sum(v.monto - coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d"
                + "     where d.venta_red_id = v.id and d.rol = 'EMPLEADORA' and d.vigente), 0))"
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
        List<ConvenioRemoto> r = new ArrayList<>();
        for (Map<String, Object> m : filas) {
            if (hostRemotoViejo != null && hostRemotoViejo.equals(host((String) m.get("url_api")))) continue;
            BigDecimal utilizado = (BigDecimal) m.get("utilizado");
            if (utilizado.signum() < 0) utilizado = BigDecimal.ZERO;
            r.add(new ConvenioRemoto(String.valueOf(m.get("nombre")), numero(m.get("limite")), utilizado.doubleValue()));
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
