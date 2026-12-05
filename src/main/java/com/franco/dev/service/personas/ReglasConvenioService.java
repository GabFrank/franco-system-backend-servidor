package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.GrupoConvenio;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Reglas que rigen para un cliente segun su grupo de convenio principal (#735). Lo propio del cliente gana.
 * <ul>
 *   <li>Limite de credito: {@code credito} si no es NULL (0 = bloqueado, decision 2); si no, el del grupo
 *   principal activo (&gt; 0); si no, 0.</li>
 *   <li>Tope de descuento: el del cliente (&gt; 0); si no, el del grupo principal activo (&gt; 0); si no, null (rige
 *   el global). Misma cuenta que la filial (TopeDescuentoFacturaValidator.topePropio).</li>
 * </ul>
 */
@Service
@AllArgsConstructor
public class ReglasConvenioService {

    private final ClienteGrupoConvenioService grupos;

    public double limiteEfectivo(Cliente c) {
        return limiteEfectivo(c, c.getCredito());
    }

    /** El limite que tendria el cliente con {@code creditoPropio} en lugar del guardado. */
    public double limiteEfectivo(Cliente c, Float creditoPropio) {
        if (creditoPropio != null) return creditoPropio;
        return principal(c)
                .map(GrupoConvenio::getLimiteCredito)
                .filter(l -> l.signum() > 0)
                .map(BigDecimal::doubleValue)
                .orElse(0d);
    }

    public BigDecimal topeEfectivo(Cliente c) {
        BigDecimal propio = c.getDescuentoTopePorcentaje();
        if (propio != null && propio.signum() > 0) return propio;
        return principal(c)
                .map(GrupoConvenio::getDescuentoTopePorcentaje)
                .filter(t -> t.signum() > 0)
                .orElse(null);
    }

    private Optional<GrupoConvenio> principal(Cliente c) {
        if (c == null || c.getId() == null) return Optional.empty();
        return grupos.principalActivo(c.getId()).filter(g -> Boolean.TRUE.equals(g.getActivo()));
    }
}
