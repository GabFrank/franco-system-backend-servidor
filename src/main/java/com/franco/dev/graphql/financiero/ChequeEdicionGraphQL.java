package com.franco.dev.graphql.financiero;

import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.domain.financiero.ChequeEdicion;
import com.franco.dev.graphql.financiero.input.EdicionChequeInput;
import com.franco.dev.service.financiero.ChequeEdicionService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** Editar un cheque mal cargado (issue #786). Mismo rol que emitir y anular. */
@Component
@AllArgsConstructor
public class ChequeEdicionGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private final ChequeEdicionService service;
    private final TesoreriaSecurityService seg;

    public Cheque editarCheque(EdicionChequeInput edicion) {
        seg.requireGestionar();
        return service.editar(edicion, seg.currentUsuario());
    }

    /** El cheque que ya tiene ese número en la chequera (null = libre), para avisar antes de guardar. */
    public Cheque chequeEnNumero(Long chequeId, Double numero) {
        seg.requireGestionar();
        return service.chequeEnNumero(chequeId, ChequeEdicionService.entero(numero));
    }

    public List<ChequeEdicion> chequeEdiciones(Long chequeId) {
        seg.requireVer();
        return service.historial(chequeId);
    }
}
