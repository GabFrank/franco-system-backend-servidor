package com.franco.dev.graphql.financiero;

import com.franco.dev.service.financiero.CajaSinRetiroDto;
import com.franco.dev.service.financiero.CajaSinRetiroService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Ingreso a caja mayor de una caja del PDV que cerró sin retiros (ver {@link CajaSinRetiroService}). */
@Component
@AllArgsConstructor
public class CajaSinRetiroGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final CajaSinRetiroService service;
    private final TesoreriaSecurityService seg;

    /** Mismo permiso que retirosIngresadosDeCaja: el diálogo la pide al buscar por N° Caja. */
    public List<CajaSinRetiroDto> cajasSinRetiro(Long cajaId, Long sucId, Long cajaVirtualDestinoId) {
        seg.requireVerCaja();
        return service.buscar(cajaId, sucId, cajaVirtualDestinoId);
    }

    /** Solo TESORERIA GESTIONAR, no el rol acotado: es plata sin declaración del PDV (Franco, 2026-12-01). */
    public Boolean ingresarCajaSinRetiro(Long cajaId, Long sucId, Long cajaVirtualId,
                                         List<Map<String, Object>> montos, String observacion) {
        seg.requireGestionar();
        List<CajaSinRetiroService.MontoMoneda> lista = new ArrayList<>();
        if (montos != null) {
            for (Map<String, Object> m : montos) {
                CajaSinRetiroService.MontoMoneda mm = new CajaSinRetiroService.MontoMoneda();
                Object monedaId = m.get("monedaId");
                if (monedaId != null) mm.setMonedaId(Long.valueOf(monedaId.toString()));
                Object monto = m.get("monto");
                try {
                    if (monto != null) mm.setMonto(new BigDecimal(monto.toString()));
                } catch (NumberFormatException e) {
                    throw new graphql.GraphQLException("Monto inválido: " + monto);
                }
                lista.add(mm);
            }
        }
        service.ingresar(cajaId, sucId, cajaVirtualId, lista, observacion, seg.currentUsuario());
        return true;
    }
}
