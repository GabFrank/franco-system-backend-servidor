package com.franco.dev.service.financiero;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.repository.financiero.MovimientoCajaVirtualRepository;
import com.franco.dev.repository.financiero.PdvCajaRepository;
import com.franco.dev.repository.financiero.RetiroRepository;
import com.franco.dev.service.empresarial.SucursalService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/**
 * Ingreso a caja mayor de una caja del PDV que cerró sin retiros: qué cajas se ofrecen, qué se rechaza y qué se
 * postea (un INGRESO por moneda, con la caja como origen).
 */
class CajaSinRetiroServiceTest {

    private PdvCajaRepository pdvCajaRepository;
    private RetiroRepository retiroRepository;
    private MovimientoCajaVirtualRepository movimientoRepository;
    private TesoreriaService tesoreria;
    private TesoreriaSecurityService seguridad;
    private BloqueoTransaccionalService bloqueo;
    private CajaSinRetiroService service;

    private CajaVirtual cajaMayor;
    private PdvCaja caja;

    @BeforeEach
    void setUp() {
        pdvCajaRepository = mock(PdvCajaRepository.class);
        retiroRepository = mock(RetiroRepository.class);
        movimientoRepository = mock(MovimientoCajaVirtualRepository.class);
        CajaVirtualService cajaVirtualService = mock(CajaVirtualService.class);
        MonedaService monedaService = mock(MonedaService.class);
        SucursalService sucursalService = mock(SucursalService.class);
        tesoreria = mock(TesoreriaService.class);
        seguridad = mock(TesoreriaSecurityService.class);
        bloqueo = mock(BloqueoTransaccionalService.class);
        service = new CajaSinRetiroService(pdvCajaRepository, retiroRepository, movimientoRepository,
                cajaVirtualService, monedaService, sucursalService, tesoreria, seguridad, bloqueo);

        cajaMayor = new CajaVirtual();
        cajaMayor.setId(20L);
        cajaMayor.setNombre("CAJA MAYOR");
        when(cajaVirtualService.findById(20L)).thenReturn(Optional.of(cajaMayor));
        when(monedaService.findById(1L)).thenReturn(Optional.of(moneda(1L, "GUARANI", 0)));
        when(monedaService.findById(2L)).thenReturn(Optional.of(moneda(2L, "REAL", 2)));
        when(monedaService.findById(3L)).thenReturn(Optional.of(moneda(3L, "DOLAR", 2)));
        Sucursal suc = new Sucursal();
        suc.setNombre("SUC 24");
        when(sucursalService.findById(24L)).thenReturn(Optional.of(suc));
        when(tesoreria.registrar(any())).thenAnswer(i -> i.getArgument(0));

        caja = pdvCaja(7L, 24L, LocalDateTime.of(2026, 12, 1, 20, 0));
        when(pdvCajaRepository.findByIdAndSucursalId(7L, 24L)).thenReturn(caja);
    }

    private static Moneda moneda(Long id, String denominacion, int decimales) {
        Moneda m = new Moneda();
        m.setId(id);
        m.setDenominacion(denominacion);
        m.setDecimales(decimales);
        return m;
    }

    private static PdvCaja pdvCaja(Long id, Long sucId, LocalDateTime cierre) {
        PdvCaja c = new PdvCaja();
        c.setId(id);
        c.setSucursalId(sucId);
        c.setFechaCierre(cierre);
        return c;
    }

    private static CajaSinRetiroService.MontoMoneda monto(Long monedaId, String monto) {
        CajaSinRetiroService.MontoMoneda m = new CajaSinRetiroService.MontoMoneda();
        m.setMonedaId(monedaId);
        m.setMonto(new BigDecimal(monto));
        return m;
    }

    private MovimientoCajaVirtual ingresoActivo(Long monedaId, double cantidad) {
        MovimientoCajaVirtual m = new MovimientoCajaVirtual();
        m.setCajaVirtual(cajaMayor);
        m.setMoneda(moneda(monedaId, "X", 0));
        m.setCantidad(cantidad);
        m.setCreadoEn(LocalDateTime.of(2026, 12, 1, 22, 5));
        return m;
    }

    private void yaIngresada(MovimientoCajaVirtual... movs) {
        when(movimientoRepository.findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(
                OrigenMovimientoTipo.CAJA_SIN_RETIRO, 7L, 24L)).thenReturn(Arrays.asList(movs));
    }

    @Test
    void postea_un_ingreso_por_moneda_con_monto_en_orden_de_moneda_y_con_la_caja_como_origen() {
        List<MovimientoCajaVirtual> res = service.ingresar(7L, 24L, 20L,
                Arrays.asList(monto(2L, "150.50"), monto(1L, "500000"), monto(3L, "0")), "  sin luz  ", null);

        assertEquals(2, res.size());
        ArgumentCaptor<MovimientoCajaVirtual> cap = ArgumentCaptor.forClass(MovimientoCajaVirtual.class);
        verify(tesoreria, times(2)).registrar(cap.capture());
        MovimientoCajaVirtual gs = cap.getAllValues().get(0);
        MovimientoCajaVirtual rs = cap.getAllValues().get(1);
        assertEquals(1L, gs.getMoneda().getId());
        assertEquals(500000.0, gs.getCantidad());
        assertEquals(2L, rs.getMoneda().getId());
        assertEquals(150.5, rs.getCantidad());
        assertEquals(CajaVirtualTipoMovimiento.INGRESO, gs.getTipoMovimiento());
        assertEquals(OrigenMovimientoTipo.CAJA_SIN_RETIRO, gs.getOrigenTipo());
        assertEquals(7L, gs.getOrigenId());
        assertEquals(24L, gs.getOrigenSucursalId());
        assertEquals(cajaMayor, gs.getCajaVirtual());
        assertEquals("Caja #7 de SUC 24 sin retiro — sin luz", gs.getDescripcion());
    }

    @Test
    void toma_el_lock_de_la_caja_antes_de_leerla_y_despues_del_permiso() {
        service.ingresar(7L, 24L, 20L, Collections.singletonList(monto(1L, "1000")), null, null);

        InOrder orden = inOrder(seguridad, bloqueo, pdvCajaRepository, tesoreria);
        orden.verify(seguridad).requireEscrituraCaja(20L);
        orden.verify(bloqueo).tomar("caja-sin-retiro:24:7", CajaSinRetiroService.ESPERA_LOCK);
        orden.verify(pdvCajaRepository).findByIdAndSucursalId(7L, 24L);
        orden.verify(tesoreria).registrar(any());
    }

    @Test
    void sin_observacion_la_descripcion_no_lleva_guion() {
        service.ingresar(7L, 24L, 20L, Collections.singletonList(monto(1L, "1000")), "   ", null);

        ArgumentCaptor<MovimientoCajaVirtual> cap = ArgumentCaptor.forClass(MovimientoCajaVirtual.class);
        verify(tesoreria).registrar(cap.capture());
        assertEquals("Caja #7 de SUC 24 sin retiro", cap.getValue().getDescripcion());
    }

    @Test
    void una_caja_abierta_no_se_ingresa() {
        caja.setFechaCierre(null);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.ingresar(7L, 24L, 20L,
                Collections.singletonList(monto(1L, "1000")), null, null));
        assertTrue(e.getMessage().contains("sigue abierta"), e.getMessage());
        verifyNoInteractions(tesoreria);
    }

    @Test
    void una_caja_con_retiros_vigentes_no_se_ingresa() {
        when(retiroRepository.existsVigenteDeCaja(7L, 24L)).thenReturn(true);
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.ingresar(7L, 24L, 20L,
                Collections.singletonList(monto(1L, "1000")), null, null));
        assertTrue(e.getMessage().contains("tiene retiros"), e.getMessage());
        verifyNoInteractions(tesoreria);
    }

    @Test
    void una_caja_ya_ingresada_no_se_vuelve_a_ingresar() {
        yaIngresada(ingresoActivo(1L, 1000));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.ingresar(7L, 24L, 20L,
                Collections.singletonList(monto(1L, "1000")), null, null));
        assertTrue(e.getMessage().startsWith("La caja #7 ya se ingresó sin retiro en CAJA MAYOR por el sistema el 01/12/26 22:05"),
                e.getMessage());
        verifyNoInteractions(tesoreria);
    }

    @Test
    void montos_invalidos_se_rechazan_sin_tomar_el_lock_ni_postear() {
        assertRechaza(Collections.emptyList(), "al menos una moneda");
        assertRechaza(Arrays.asList(monto(1L, "0"), monto(2L, "0")), "al menos una moneda");
        assertRechaza(Collections.singletonList(monto(2L, "-5")), "no puede ser negativo");
        assertRechaza(Collections.singletonList(monto(1L, "1000.5")), "admite hasta 0 decimales");
        assertRechaza(Arrays.asList(monto(1L, "1000"), monto(1L, "0")), "repetida");
        assertRechaza(Collections.singletonList(monto(4L, "10")), "guaraníes, reales y dólares");
        verifyNoInteractions(tesoreria, bloqueo);
    }

    private void assertRechaza(List<CajaSinRetiroService.MontoMoneda> montos, String texto) {
        GraphQLException e = assertThrows(GraphQLException.class,
                () -> service.ingresar(7L, 24L, 20L, montos, null, null));
        assertTrue(e.getMessage().contains(texto), e.getMessage());
    }

    @Test
    void el_ruido_de_punto_flotante_del_cliente_se_normaliza() {
        service.ingresar(7L, 24L, 20L, Collections.singletonList(monto(2L, "30.299999999999997")), null, null);

        ArgumentCaptor<MovimientoCajaVirtual> cap = ArgumentCaptor.forClass(MovimientoCajaVirtual.class);
        verify(tesoreria).registrar(cap.capture());
        assertEquals(30.3, cap.getValue().getCantidad());
    }

    @Test
    void buscar_trae_la_cerrada_sin_retiros_y_la_ingresada_aunque_se_haya_reabierto() {
        PdvCaja conRetiro = pdvCaja(7L, 1L, LocalDateTime.now());
        PdvCaja abiertaSinIngreso = pdvCaja(7L, 2L, null);
        PdvCaja reabiertaConIngreso = pdvCaja(7L, 24L, null);
        PdvCaja cerradaSinRetiros = pdvCaja(7L, 3L, LocalDateTime.of(2026, 12, 1, 20, 0));
        when(pdvCajaRepository.findByIdEnSucursal(7L, null))
                .thenReturn(Arrays.asList(conRetiro, abiertaSinIngreso, cerradaSinRetiros, reabiertaConIngreso));
        when(retiroRepository.existsVigenteDeCaja(7L, 1L)).thenReturn(true);
        when(movimientoRepository.findByOrigenTipoAndOrigenIdAndOrigenSucursalIdAndActivoTrue(any(), anyLong(), anyLong()))
                .thenReturn(Collections.emptyList());
        yaIngresada(ingresoActivo(1L, 500000), ingresoActivo(2L, 100.5));

        List<CajaSinRetiroDto> res = service.buscar(7L, null, null);

        assertEquals(2, res.size());
        assertEquals(3L, res.get(0).getSucursalId());
        assertFalse(res.get(0).getAbierta());
        assertNull(res.get(0).getCajaVirtualNombre());
        CajaSinRetiroDto ingresada = res.get(1);
        assertEquals(24L, ingresada.getSucursalId());
        assertTrue(ingresada.getAbierta());
        assertEquals("CAJA MAYOR", ingresada.getCajaVirtualNombre());
        assertEquals(500000.0, ingresada.getMontoGs());
        assertEquals(100.5, ingresada.getMontoRs());
        assertNull(ingresada.getMontoDs());
    }

    @Test
    void el_rol_acotado_no_ve_cajas_de_sucursales_que_su_caja_no_cubre() {
        when(seguridad.esSoloCaja()).thenReturn(true);
        when(seguridad.sucursalesOperablesIds()).thenReturn(Arrays.asList(1L, 2L));
        when(seguridad.sucursalesDeCajaIds(20L)).thenReturn(Collections.singletonList(1L));

        assertTrue(service.buscar(7L, 2L, 20L).isEmpty());
        service.buscar(7L, null, 20L);

        verify(pdvCajaRepository).findByIdEnSucursales(7L, Collections.singletonList(1L));
        verify(pdvCajaRepository, never()).findByIdEnSucursal(any(), any());
    }
}
