package com.franco.dev.service.personas;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.GrupoConvenio;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Reglas que rigen para un cliente segun su grupo de convenio principal (#735).
 * <ul>
 *   <li>Limite de credito: {@code credito} si no es NULL (0 = bloqueado, decision 2); si no, el del grupo
 *   principal activo (&gt; 0); si no, 0.</li>
 *   <li>Tope de descuento: el del grupo principal activo (&gt; 0) manda; si el grupo no tiene, el del cliente
 *   (&gt; 0); si no, null (rige el global). Con grupo con tope el cliente no puede tener uno propio. Misma cuenta
 *   que la filial (TopeDescuentoFacturaValidator.topePropio).</li>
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
        Optional<GrupoConvenio> grupo = grupoConTope(c);
        if (grupo.isPresent()) return grupo.get().getDescuentoTopePorcentaje();
        BigDecimal propio = c.getDescuentoTopePorcentaje();
        return propio != null && propio.signum() > 0 ? propio : null;
    }

    /** El grupo principal activo del cliente, solo si tiene tope (&gt; 0): mientras lo tenga, no hay tope propio. */
    public Optional<GrupoConvenio> grupoConTope(Cliente c) {
        return principal(c).filter(g -> g.getDescuentoTopePorcentaje() != null
                && g.getDescuentoTopePorcentaje().signum() > 0);
    }

    private Optional<GrupoConvenio> principal(Cliente c) {
        if (c == null || c.getId() == null) return Optional.empty();
        return grupos.principalActivo(c.getId()).filter(g -> Boolean.TRUE.equals(g.getActivo()));
    }
}
