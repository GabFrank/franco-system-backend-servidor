package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.ConteoCajaVirtual;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.graphql.financiero.input.BilleteContadoInput;
import com.franco.dev.repository.financiero.ConteoCajaVirtualRepository;
import com.franco.dev.service.financiero.AjusteDeSaldoService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Conteos de una caja mayor y su ajuste (issues #376 y #815). El de saldo bancario sigue en
 * CuentaBancariaGraphQL.
 */
@Component
@RequiredArgsConstructor
public class AjusteDeSaldoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final AjusteDeSaldoService service;
    private final ConteoCajaVirtualRepository conteoRepository;
    private final TesoreriaSecurityService seg;

    public Page<ConteoCajaVirtual> conteosCajaVirtual(Long cajaVirtualId, Long monedaId, int page, int size) {
        seg.requireVer();
        seg.requireLecturaCaja(cajaVirtualId);
        return conteoRepository.findByCajaVirtualIdAndMonedaIdOrderByIdDesc(cajaVirtualId, monedaId,
                PageRequest.of(page, size));
    }

    /** No se carga nada acá: el servicio toma el saldo con lock dentro de su transacción. */
    public ConteoCajaVirtual guardarConteoCajaVirtual(Long cajaVirtualId, Long monedaId, Double saldoEsperado,
                                                      List<BilleteContadoInput> billetes, Double contado,
                                                      Boolean ajustar, String claveIdempotencia) {
        seg.requireGestionar();
        return service.guardarConteo(cajaVirtualId, monedaId, saldoEsperado, billetes, contado,
                Boolean.TRUE.equals(ajustar), claveIdempotencia, seg.currentUsuario());
    }

    /**
     * El desktop manda el saldo que vio y lo que contó; la diferencia la calcula el central. No se
     * carga nada acá: el servicio toma el saldo con lock dentro de su transacción.
     */
    public MovimientoCajaVirtual ajustarCajaVirtualPorConteo(Long cajaVirtualId, Long monedaId,
                                                             Double saldoEsperado, Double contado) {
        seg.requireGestionar();
        return service.ajustarCajaPorConteo(cajaVirtualId, monedaId, saldoEsperado, contado, seg.currentUsuario());
    }
}
