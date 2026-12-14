package com.franco.dev.convenio;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Claves técnicas que esta instancia emite para que cada empresa par la llame (#746). En la base queda solo el
 * SHA-256; la clave se muestra una vez, al emitirla. Varias claves vigentes por empresa = rotación sin corte.
 */
@Service
public class ConvenioTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;

    public ConvenioTokenService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public static String hash(String clave) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(clave.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Emite una clave nueva para la empresa par. Devuelve la clave en texto: no se puede volver a ver. */
    @Transactional
    public String emitir(Long empresaParId, String creadoPor) {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String clave = "frc_cv_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        jdbc.update("insert into convenio.token_tecnico (empresa_par_id, hash_sha256, prefijo, creado_por) values (?,?,?,?)",
                empresaParId, hash(clave), clave.substring(7, 15), creadoPor);
        return clave;
    }

    @Transactional
    public boolean revocar(Long tokenId) {
        return jdbc.update("update convenio.token_tecnico set revocado_en = now() where id = ? and revocado_en is null", tokenId) == 1;
    }

    /** Ids de la clave y de su empresa si la clave es válida (no revocada, empresa activa); si no, null. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long[] validar(String clave) {
        if (clave == null || !clave.startsWith("frc_cv_") || clave.length() < 20) return null;
        List<Map<String, Object>> filas = jdbc.queryForList(
                "select t.id, t.empresa_par_id, t.hash_sha256 from convenio.token_tecnico t"
                        + " join convenio.empresa_par e on e.id = t.empresa_par_id"
                        + " where t.hash_sha256 = ? and t.revocado_en is null and e.activo", hash(clave));
        if (filas.isEmpty()) return null;
        Map<String, Object> f = filas.get(0);
        // El índice ya compara por igualdad; se repite en tiempo constante por las dudas.
        if (!MessageDigest.isEqual(hash(clave).getBytes(StandardCharsets.US_ASCII),
                String.valueOf(f.get("hash_sha256")).getBytes(StandardCharsets.US_ASCII))) return null;
        long tokenId = ((Number) f.get("id")).longValue();
        jdbc.update("update convenio.token_tecnico set ultimo_uso = now() where id = ?", tokenId);
        return new long[]{tokenId, ((Number) f.get("empresa_par_id")).longValue()};
    }

    public List<Map<String, Object>> listar(Long empresaParId) {
        return jdbc.queryForList("select id, empresa_par_id, prefijo, creado_en, creado_por, revocado_en, ultimo_uso"
                + " from convenio.token_tecnico where empresa_par_id = ? order by id", empresaParId);
    }
}
