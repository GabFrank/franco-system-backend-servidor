package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Retiro;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.repository.financiero.RetiroCasoRepository;
import com.franco.dev.repository.financiero.RetiroRepository;
import com.franco.dev.repository.financiero.RetiroVerificacionRepository;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Un retiro cuya caja ya entró sin retiro no se verifica: la plata entraría dos veces. */
class RetiroVerificacionCajaSinRetiroTest {

    @Test
    void verificar_un_retiro_de_una_caja_ya_ingresada_sin_retiro_se_rechaza_despues_de_tomar_el_retiro() {
        RetiroRepository retiroRepository = mock(RetiroRepository.class);
        RetiroVerificacionRepository verificacionRepository = mock(RetiroVerificacionRepository.class);
        TesoreriaService tesoreria = mock(TesoreriaService.class);
        CajaSinRetiroService cajaSinRetiro = mock(CajaSinRetiroService.class);
        RetiroVerificacionService service = new RetiroVerificacionService(retiroRepository,
                mock(RetiroDetalleService.class), verificacionRepository, mock(RetiroCasoRepository.class),
                mock(MovimientoCajaVirtualRepository.class), mock(CajaVirtualService.class), mock(MonedaService.class),
                tesoreria, mock(TesoreriaSecurityService.class),
                mock(com.franco.dev.service.empresarial.SucursalService.class), cajaSinRetiro);

        Retiro retiro = new Retiro();
        retiro.setId(1151L);
        retiro.setSucursalId(24L);
        retiro.setCajaSalidaId(7L);
        when(retiroRepository.lockByIdAndSucursalId(1151L, 24L)).thenReturn(Optional.of(retiro));
        when(verificacionRepository.findVigente(1151L, 24L)).thenReturn(Optional.empty());
        when(retiroRepository.findSituacion(1151L, 24L)).thenReturn(Optional.empty());
        when(cajaSinRetiro.ingresoActivo(7L, 24L)).thenReturn(Optional.of("La caja #7 ya se ingresó sin retiro"));

        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.verificar(1151L, 24L, 3L, Collections.emptyList(), true, null, null));

        assertTrue(e.getMessage().endsWith(CajaSinRetiroService.ANULAR_ANTES_DEL_RETIRO), e.getMessage());
        InOrder orden = inOrder(retiroRepository, cajaSinRetiro);
        orden.verify(retiroRepository).lockByIdAndSucursalId(1151L, 24L);
        orden.verify(cajaSinRetiro).ingresoActivo(7L, 24L);
        verifyNoInteractions(tesoreria);
        verify(verificacionRepository, never()).save(any());
    }
}
