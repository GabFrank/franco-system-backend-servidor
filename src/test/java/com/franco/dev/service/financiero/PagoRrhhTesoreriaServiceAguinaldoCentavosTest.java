package com.franco.dev.service.financiero;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.rrhh.Aguinaldo;
import com.franco.dev.domain.rrhh.enums.AguinaldoEstado;
import com.franco.dev.repository.rrhh.AguinaldoRepository;
import com.franco.dev.repository.rrhh.LiquidacionFinalRepository;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import com.franco.dev.service.operaciones.SolicitudPagoService;
import com.franco.dev.service.rrhh.dto.PagoRrhhPendienteDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Un aguinaldo en guaraníes con centavos (planilla 2026) se cobra en guaraníes enteros: 0,33 nadie lo entrega. */
class PagoRrhhTesoreriaServiceAguinaldoCentavosTest {

    private static Moneda moneda(long id, int decimales, boolean principal) {
        Moneda m = new Moneda();
        m.setId(id);
        m.setDecimales(decimales);
        m.setPrincipal(principal);
        return m;
    }

    @Test
    void redondeaALosDecimalesDeLaMoneda() {
        assertEquals(new BigDecimal("3191583"),
                PagoRrhhTesoreriaService.redondearAMoneda(new BigDecimal("3191583.33"), moneda(1, 0, true)));
        assertEquals(new BigDecimal("3191584"),
                PagoRrhhTesoreriaService.redondearAMoneda(new BigDecimal("3191583.50"), moneda(1, 0, true)));
        assertEquals(new BigDecimal("120.33"),
                PagoRrhhTesoreriaService.redondearAMoneda(new BigDecimal("120.333"), moneda(3, 2, false)));
        BigDecimal sinDatos = new BigDecimal("10.5");
        assertEquals(sinDatos, PagoRrhhTesoreriaService.redondearAMoneda(sinDatos, null));
    }

    @Test
    void elPendienteDeTesoreriaSaleSinCentavos() {
        AguinaldoRepository aguinaldoRepository = mock(AguinaldoRepository.class);
        MonedaService monedaService = mock(MonedaService.class);
        Moneda gs = moneda(1, 0, true);
        when(monedaService.findAll2()).thenReturn(List.of(gs));
        PagoRrhhTesoreriaService service = new PagoRrhhTesoreriaService(mock(LiquidacionSueldoRepository.class),
                mock(LiquidacionFinalRepository.class), aguinaldoRepository, mock(SolicitudPagoService.class),
                mock(PagoProveedorService.class), monedaService,
                mock(com.franco.dev.service.rrhh.PrestamoCuotaDescuentoService.class),
                mock(com.franco.dev.service.rrhh.ValeCuotaDescuentoService.class),
                mock(com.franco.dev.service.rrhh.ItemProgramadoAplicacionService.class));
        Funcionario f = new Funcionario();
        f.setId(496L);
        f.setMoneda(gs);
        Aguinaldo a = new Aguinaldo();
        a.setId(217L);
        a.setFuncionario(f);
        a.setEstado(AguinaldoEstado.APROBADO);
        a.setMontoCalculado(new BigDecimal("3191583.33"));
        when(aguinaldoRepository.findByEstadoOrderByAnioDescIdDesc(AguinaldoEstado.APROBADO)).thenReturn(List.of(a));

        PagoRrhhPendienteDto d = service.listarAguinaldosPendientes().get(0);
        assertEquals(new BigDecimal("3191583"), d.getMonto());
        assertEquals(new BigDecimal("3191583"), d.getSaldoPendiente());
    }
}
