package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

/** Empresas de la red de convenios (#746). */
@Service
public class EmpresaParService {

    private final JdbcTemplate jdbc;

    public EmpresaParService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * La URL de la API de la empresa par: siempre https, con host y sin usuario/clave embebidos. La clave técnica
     * viaja ahí, así que por http se filtraría.
     */
    public static String validarUrl(String url) {
        if (url == null) throw new IllegalArgumentException("Falta la URL de la API de la empresa");
        URI u;
        try {
            u = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("URL inválida: " + url);
        }
        if (!"https".equalsIgnoreCase(u.getScheme())) throw new IllegalArgumentException("La URL tiene que ser https");
        if (u.getHost() == null || u.getHost().isEmpty()) throw new IllegalArgumentException("La URL no tiene host");
        if (u.getUserInfo() != null) throw new IllegalArgumentException("La URL no puede llevar usuario o clave");
        if (u.getQuery() != null || u.getFragment() != null) throw new IllegalArgumentException("La URL no puede llevar parámetros");
        String limpia = u.toString();
        return limpia.endsWith("/") ? limpia.substring(0, limpia.length() - 1) : limpia;
    }

    @Transactional
    public Long guardar(Long id, String nombre, String ruc, String urlApi, String rol, Long clienteId,
                        Long proveedorId, Boolean activo) {
        if (nombre == null || nombre.trim().isEmpty()) throw new IllegalArgumentException("Falta el nombre");
        String rucCanonico = DocumentoCanonico.de("RUC", ruc);
        String url = validarUrl(urlApi);
        String r = rol == null ? "" : rol.trim().toUpperCase();
        if (!r.equals("EMPLEADORA") && !r.equals("ACREEDORA") && !r.equals("AMBAS"))
            throw new IllegalArgumentException("Rol inválido: " + rol);
        boolean act = activo == null || activo;
        if (id != null) {
            int n = jdbc.update("update convenio.empresa_par set nombre=?, ruc=?, url_api=?, rol=?, cliente_id=?,"
                    + " proveedor_id=?, activo=? where id=?", nombre.trim(), rucCanonico, url, r, clienteId, proveedorId, act, id);
            if (n == 0) throw new IllegalArgumentException("Empresa par no encontrada: " + id);
            return id;
        }
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(c -> {
            PreparedStatement ps = c.prepareStatement("insert into convenio.empresa_par (nombre, ruc, url_api, rol,"
                    + " cliente_id, proveedor_id, activo) values (?,?,?,?,?,?,?)", new String[]{"id"});
            ps.setString(1, nombre.trim());
            ps.setString(2, rucCanonico);
            ps.setString(3, url);
            ps.setString(4, r);
            ps.setObject(5, clienteId);
            ps.setObject(6, proveedorId);
            ps.setBoolean(7, act);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public List<Map<String, Object>> listar() {
        return jdbc.queryForList("select id, nombre, ruc, url_api, rol, cliente_id, proveedor_id, activo, creado_en"
                + " from convenio.empresa_par order by id");
    }

    public Map<String, Object> buscar(Long id) {
        List<Map<String, Object>> l = jdbc.queryForList("select id, nombre, ruc, url_api, rol, activo"
                + " from convenio.empresa_par where id = ?", id);
        return l.isEmpty() ? null : l.get(0);
    }
}
