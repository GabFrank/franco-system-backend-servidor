package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.operaciones.SolicitudPago;
import com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado;
import com.franco.dev.domain.operaciones.enums.TipoSolicitudPago;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.rrhh.Aguinaldo;
import com.franco.dev.domain.rrhh.LiquidacionFinal;
import com.franco.dev.domain.rrhh.LiquidacionFinalItem;
import com.franco.dev.domain.rrhh.Penalizacion;
import com.franco.dev.domain.rrhh.Vacacion;
import com.franco.dev.domain.rrhh.enums.AguinaldoEstado;
import com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado;
import com.franco.dev.domain.rrhh.enums.MotivoEgreso;
import com.franco.dev.graphql.rrhh.input.LiquidacionFinalGenerarInput;
import com.franco.dev.repository.financiero.CambioRepository;
import com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository;
import com.franco.dev.repository.financiero.VentaCreditoRepository;
import com.franco.dev.repository.rrhh.*;
import com.franco.dev.service.financiero.CajaVirtualService;
import com.franco.dev.service.financiero.ConversorMoneda;
import com.franco.dev.service.financiero.CotizacionService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.MovimientoCajaVirtualService;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.dto.LiquidacionFinalPreview;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Segundo finiquito de quien cobro uno, se reincorporo y vuelve a irse: cuenta solo lo posterior al reingreso. */
class LiquidacionFinalReincorporadoTest {

    private static final LocalDate EGRESO_ANTERIOR = LocalDate.of(2026, 11, 14);
    private static final LocalDate REINGRESO = LocalDate.of(2026, 12, 14);
    private static final LocalDate EGRESO = LocalDate.of(2026, 12, 24);

    private final LiquidacionFinalRepository repository = mock(LiquidacionFinalRepository.class);
    private final LiquidacionFinalItemRepository itemRepository = mock(LiquidacionFinalItemRepository.class);
    private final FuncionarioService funcionarioService = mock(FuncionarioService.class);
    private final VacacionRepository vacacionRepository = mock(VacacionRepository.class);
    private final PenalizacionRepository penalizacionRepository = mock(PenalizacionRepository.class);
    private final AguinaldoRepository aguinaldoRepository = mock(AguinaldoRepository.class);
    private final LiquidacionItemRepository mensualItems = mock(LiquidacionItemRepository.class);
    private final ConfiguracionRrhhService config = mock(ConfiguracionRrhhService.class);
    private final List<LiquidacionFinalItem> guardados = new ArrayList<>();
    private Funcionario f;
    private LiquidacionFinalService service;

    @BeforeEach
    void setUp() throws Exception {
        Moneda gs = new Moneda();
        gs.setId(1L);
        gs.setDenominacion("GUARANI");
        gs.setDecimales(0);

        f = new Funcionario();
        f.setId(7L);
        f.setActivo(true);
        f.setSueldo(BigDecimal.valueOf(3_000_000));
        f.setMoneda(gs);
        f.setFechaIngreso(REINGRESO.atStartOfDay());
        // Asi quedo en bodega: la reincorporacion no limpiaba el egreso.
        f.setFechaEgreso(EGRESO_ANTERIOR.atStartOfDay());
        when(funcionarioService.findById(7L)).thenReturn(Optional.of(f));

        when(repository.ultimoEgresoLiquidado(7L)).thenReturn(EGRESO_ANTERIOR);
        when(repository.findFirstByFuncionarioIdAndEstadoOrderByCreadoEnDesc(anyLong(), any())).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(i -> {
            LiquidacionFinal l = i.getArgument(0);
            if (l.getId() == null) l.setId(600L);
            return l;
        });
        when(itemRepository.save(any())).thenAnswer(i -> {
            guardados.add(i.getArgument(0));
            return i.getArgument(0);
        });
        when(itemRepository.findByLiquidacionFinalIdOrderByIdAsc(600L)).thenAnswer(i -> new ArrayList<>(guardados));
        when(config.getNumber(anyString(), any())).thenAnswer(i -> i.getArgument(1));
        MonedaService monedaService = mock(MonedaService.class);
        when(monedaService.empresa()).thenReturn(gs);
        when(monedaService.guarani()).thenReturn(gs);

        BaseRemunerativaService base = new BaseRemunerativaService();
        java.lang.reflect.Field campo = BaseRemunerativaService.class.getDeclaredField("liquidacionItemRepository");
        campo.setAccessible(true);
        campo.set(base, mensualItems);

        CajaVirtualService cajas = mock(CajaVirtualService.class);
        when(cajas.findById(anyLong())).thenReturn(Optional.of(new CajaVirtual()));
        MovimientoCajaVirtualService movimientos = mock(MovimientoCajaVirtualService.class);
        when(movimientos.registrarMovimiento(any())).thenReturn(new MovimientoCajaVirtual());

        service = new LiquidacionFinalService(repository, mock(PagoSolicitudDetalleRepository.class), itemRepository,
                funcionarioService, mock(LiquidacionSueldoRepository.class), vacacionRepository, config, cajas,
                movimientos, monedaService, mock(UsuarioService.class), mock(ValeRepository.class),
                mock(PrestamoRepository.class), mock(PrestamoCuotaRepository.class), mock(ClienteService.class),
                mock(VentaCreditoRepository.class), penalizacionRepository, mock(CreditoConvenioService.class),
                aguinaldoRepository, base, mock(PrestamoCuotaDescuentoService.class),
                mock(ValeCuotaDescuentoService.class), mock(ItemProgramadoAplicacionService.class),
                mock(LiquidacionItemProgramadoService.class),
                new ConversorMoneda(new CotizacionService(mock(CambioRepository.class))));
    }

    /** 3.000.000 por mes en los meses indicados. */
    private void percibio(int anio, int... meses) {
        List<Object[]> filas = new ArrayList<>();
        for (int m : meses) filas.add(new Object[]{String.format("%d-%02d", anio, m), new BigDecimal("3000000")});
        when(mensualItems.percibidoPorPeriodo(7L, anio)).thenReturn(filas);
    }

    private static void igual(String esperado, BigDecimal real) {
        assertEquals(0, new BigDecimal(esperado).compareTo(real), "esperado " + esperado + ", dio " + real);
    }

    private static LiquidacionFinalGenerarInput input(LocalDate egreso) {
        LiquidacionFinalGenerarInput in = new LiquidacionFinalGenerarInput();
        in.setFuncionarioId(7L);
        in.setMotivoEgreso(MotivoEgreso.RENUNCIA);
        in.setFechaEgreso(egreso.toString());
        return in;
    }

    @Test
    void elAguinaldoNoRepiteLosMesesDelFiniquitoAnterior() {
        percibio(2026, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12);
        LiquidacionFinalPreview p = service.previewDefaults(7L, EGRESO);
        igual("250000", p.getAguinaldoProporcional());
        assertEquals("2026-11-14", p.getFechaFiniquitoAnterior());
    }

    @Test
    void enOtroAnioCuentaTodosLosMesesDeEseAnio() {
        percibio(2027, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
        igual("2750000", service.previewDefaults(7L, LocalDate.of(2027, 11, 30)).getAguinaldoProporcional());
    }

    @Test
    void reingresoEnElMismoMesDelEgresoCuentaEseMes() {
        f.setFechaIngreso(LocalDate.of(2026, 11, 20).atStartOfDay());
        percibio(2026, 9, 10, 11);
        igual("250000", service.previewDefaults(7L, LocalDate.of(2026, 11, 28)).getAguinaldoProporcional());
    }

    @Test
    void sinFiniquitoAnteriorCuentaTodoElAnio() {
        when(repository.ultimoEgresoLiquidado(7L)).thenReturn(null);
        percibio(2026, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12);
        LiquidacionFinalPreview p = service.previewDefaults(7L, EGRESO);
        igual("2750000", p.getAguinaldoProporcional());
        assertNull(p.getFechaFiniquitoAnterior());
    }

    @Test
    void elAguinaldoAnualPagadoSeRestaSoloSiEsDelPeriodoNuevo() {
        percibio(2026, 1, 12);
        Aguinaldo a = new Aguinaldo();
        a.setEstado(AguinaldoEstado.PAGADO);
        a.setMontoCalculado(new BigDecimal("100000"));
        when(aguinaldoRepository.findByFuncionarioIdAndAnio(7L, 2026)).thenReturn(Optional.of(a));

        a.setFechaPago(LocalDate.of(2026, 11, 1));
        igual("250000", service.previewDefaults(7L, EGRESO).getAguinaldoProporcional());
        a.setFechaPago(LocalDate.of(2026, 12, 19));
        igual("150000", service.previewDefaults(7L, EGRESO).getAguinaldoProporcional());
    }

    @Test
    void losDiasDelMesCuentanDesdeElReingreso() {
        assertEquals(11, service.previewDefaults(7L, EGRESO).getDiasTrabajadosMes());
        assertEquals(5, service.previewDefaults(7L, LocalDate.of(2027, 1, 5)).getDiasTrabajadosMes());
    }

    @Test
    void lasVacacionesDelPeriodoAnteriorNoSeRepiten() {
        // Ingreso original 14/09/2026: su anio de servicio cierra el 14/09/2027, despues del egreso ya liquidado.
        when(vacacionRepository.findByFuncionarioIdAndPrescritaFalse(7L)).thenReturn(List.of(
                vacacion(LocalDate.of(2027, 9, 14)), vacacion(null), vacacion(REINGRESO.plusYears(1))));
        assertEquals(12, service.previewDefaults(7L, EGRESO).getDiasVacacionesNoGozadas());
    }

    private static Vacacion vacacion(LocalDate fechaCorte) {
        Vacacion v = new Vacacion();
        v.setAnioServicio(1);
        v.setDiasGenerados(12);
        v.setDiasGozados(0);
        v.setFechaCorte(fechaCorte);
        return v;
    }

    @Test
    void lasPenalizacionesSonDesdeElReingreso() {
        Penalizacion anterior = new Penalizacion();
        anterior.setMonto(new BigDecimal("500000"));
        when(penalizacionRepository.findByFuncionarioIdAndFechaBetweenAndAnuladaFalse(
                7L, LocalDate.of(2026, 12, 1), EGRESO)).thenReturn(List.of(anterior));
        service.generarBorrador(input(EGRESO));
        assertTrue(guardados.stream().noneMatch(i -> "PENALIZACION".equals(i.getReferenciaTipo())));
        verify(penalizacionRepository).findByFuncionarioIdAndFechaBetweenAndAnuladaFalse(7L, REINGRESO, EGRESO);
    }

    @Test
    void sinActualizarLaFechaDeIngresoSeRechaza() {
        f.setFechaIngreso(LocalDate.of(2025, 9, 3).atStartOfDay());
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.generarBorrador(input(EGRESO)));
        assertTrue(e.getMessage().contains("14/11/2026"), e.getMessage());
        assertThrows(GraphQLException.class, () -> service.previewDefaults(7L, EGRESO));
        verify(repository, never()).save(any());
    }

    @Test
    void unFiniquitoConEgresoPosteriorAlReingresoSeRechaza() {
        when(repository.ultimoEgresoLiquidado(7L)).thenReturn(LocalDate.of(2026, 12, 31));
        assertThrows(GraphQLException.class, () -> service.generarBorrador(input(EGRESO)));
    }

    private LiquidacionFinal aprobada(LocalDate egreso) {
        LiquidacionFinal lf = new LiquidacionFinal();
        lf.setId(600L);
        lf.setEstado(LiquidacionFinalEstado.APROBADA);
        lf.setFuncionario(f);
        lf.setFechaEgreso(egreso);
        lf.setTotalLiquidado(BigDecimal.TEN);
        when(repository.findById(600L)).thenReturn(Optional.of(lf));
        when(repository.findBySolicitudPagoId(5L)).thenReturn(lf);
        return lf;
    }

    private static SolicitudPago concluida() {
        SolicitudPago sp = new SolicitudPago();
        sp.setId(5L);
        sp.setTipo(TipoSolicitudPago.RRHH);
        sp.setEstado(SolicitudPagoEstado.CONCLUIDO);
        return sp;
    }

    @Test
    void pagarElSegundoRegistraSuEgresoPorLosDosCaminos() {
        aprobada(EGRESO);
        service.pagar(600L, 1L);
        assertEquals(false, f.getActivo());
        assertEquals(EGRESO.atStartOfDay(), f.getFechaEgreso());

        f.setActivo(true);
        f.setFechaEgreso(EGRESO_ANTERIOR.atStartOfDay());
        aprobada(EGRESO);
        service.sincronizarDesdeSolicitudPago(concluida());
        assertEquals(false, f.getActivo());
        assertEquals(EGRESO.atStartOfDay(), f.getFechaEgreso());
    }

    @Test
    void pagarTardeElPrimeroNoDaDeBajaAlReincorporado() {
        LiquidacionFinal lf = aprobada(EGRESO_ANTERIOR);
        service.pagar(600L, 1L);
        assertEquals(LiquidacionFinalEstado.PAGADA, lf.getEstado());
        assertEquals(true, f.getActivo());

        lf = aprobada(EGRESO_ANTERIOR);
        service.sincronizarDesdeSolicitudPago(concluida());
        assertEquals(LiquidacionFinalEstado.PAGADA, lf.getEstado());
        assertEquals(true, f.getActivo());
        verify(funcionarioService, never()).save(any());
    }

    // --- devengar: la fila del anio 1 del periodo nuevo ---

    private VacacionService vacaciones() {
        when(vacacionRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        return new VacacionService(vacacionRepository, mock(VacacionPeriodoRepository.class),
                mock(VacacionVentaRepository.class), repository, funcionarioService, config,
                mock(JustificativoService.class), mock(TipoJustificativoService.class), mock(UsuarioService.class));
    }

    @Test
    void devengarNoReusaLaFilaYaPagada() {
        LocalDate hoy = LocalDate.now();
        f.setFechaIngreso(hoy.minusDays(5).atStartOfDay());
        when(repository.ultimoEgresoLiquidado(7L)).thenReturn(hoy.minusDays(30));
        Vacacion vieja = vacacion(hoy.plusMonths(2));
        when(vacacionRepository.findByFuncionarioIdOrderByAnioServicioDesc(7L)).thenReturn(List.of(vieja));

        Vacacion nueva = vacaciones().devengar(7L);
        assertNotSame(vieja, nueva);
        assertEquals(hoy.minusDays(5).plusYears(1), nueva.getFechaCorte());

        when(vacacionRepository.findByFuncionarioIdOrderByAnioServicioDesc(7L)).thenReturn(List.of(nueva, vieja));
        assertSame(nueva, vacaciones().devengar(7L));
    }

    @Test
    void devengarSinFiniquitoAnteriorReusaLaDelAnio() {
        when(repository.ultimoEgresoLiquidado(7L)).thenReturn(null);
        f.setFechaIngreso(LocalDate.now().minusDays(5).atStartOfDay());
        Vacacion v = vacacion(null);
        when(vacacionRepository.findByFuncionarioIdOrderByAnioServicioDesc(7L)).thenReturn(List.of(v));
        assertSame(v, vacaciones().devengar(7L));
    }

    @Test
    void elReciboDelPrimeroConservaSuFechaDeEntrada() {
        LiquidacionFinal primero = new LiquidacionFinal();
        primero.setFechaEgreso(EGRESO_ANTERIOR);
        primero.setAntiguedadDias(564);
        assertEquals(EGRESO_ANTERIOR.minusDays(564), ReporteRrhhService.ingresoDelPeriodo(primero, f));

        LiquidacionFinal segundo = new LiquidacionFinal();
        segundo.setFechaEgreso(EGRESO);
        segundo.setAntiguedadDias(10);
        assertEquals(REINGRESO, ReporteRrhhService.ingresoDelPeriodo(segundo, f));
    }

    @Test
    void noAceptaUnEgresoAnteriorAlIngreso() {
        assertThrows(GraphQLException.class, () -> service.previewDefaults(7L, EGRESO_ANTERIOR));
        assertThrows(GraphQLException.class, () -> service.generarBorrador(input(EGRESO_ANTERIOR)));
        verify(repository, never()).save(any());
    }

    @Test
    void noVuelveABorradorSiYaHayOtroBorrador() {
        LiquidacionFinal viejo = new LiquidacionFinal();
        viejo.setId(42L);
        viejo.setFuncionario(f);
        viejo.setEstado(LiquidacionFinalEstado.APROBADA);
        when(repository.findById(42L)).thenReturn(Optional.of(viejo));
        when(repository.findFirstByFuncionarioIdAndEstadoOrderByCreadoEnDesc(7L, LiquidacionFinalEstado.BORRADOR))
                .thenReturn(Optional.of(new LiquidacionFinal()));

        assertThrows(GraphQLException.class, () -> service.volverBorrador(42L));
        assertEquals(LiquidacionFinalEstado.APROBADA, viejo.getEstado());
    }

    @Test
    void corregirElReingresoNoPierdeLasVacacionesYaDevengadas() {
        Vacacion v = new Vacacion();
        v.setAnioServicio(1);
        v.setDiasGenerados(12);
        v.setFechaCorte(REINGRESO.plusYears(1));
        when(vacacionRepository.findByFuncionarioIdAndPrescritaFalse(7L)).thenReturn(List.of(v));
        f.setFechaIngreso(REINGRESO.plusDays(2).atStartOfDay());
        assertEquals(12, service.previewDefaults(7L, EGRESO).getDiasVacacionesNoGozadas());
    }
}
