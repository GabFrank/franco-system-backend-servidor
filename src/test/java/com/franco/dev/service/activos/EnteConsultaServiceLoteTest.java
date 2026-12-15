package com.franco.dev.service.activos;

import com.franco.dev.domain.activos.Ente;
import com.franco.dev.domain.activos.EnteSucursal;
import com.franco.dev.domain.activos.Inmueble;
import com.franco.dev.domain.activos.Mueble;
import com.franco.dev.domain.activos.enums.TipoEnte;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.equipos.Equipo;
import com.franco.dev.domain.equipos.EquipoFinanciero;
import com.franco.dev.domain.financiero.EnteCuota;
import com.franco.dev.domain.financiero.EnteFinanciero;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.graphql.activos.dto.EnteSearchResponse;
import com.franco.dev.repository.activos.EnteRepository;
import com.franco.dev.repository.activos.EnteSucursalRepository;
import com.franco.dev.repository.activos.InmuebleRepository;
import com.franco.dev.repository.activos.MuebleRepository;
import com.franco.dev.repository.activos.VehiculoRepository;
import com.franco.dev.repository.equipos.EquipoRepository;
import com.franco.dev.repository.financiero.EnteCuotaRepository;
import com.franco.dev.repository.financiero.EnteFinancieroRepository;
import com.franco.dev.repository.personas.ProveedorRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * #652: la vista de entes lee el resumen de una lista entera con un numero fijo de consultas, no 5 o 6 por ente.
 * La cuenta del resumen esta en ResumenFinancieroEnte; aca se prueba que a cada ente le llegue lo suyo.
 */
class EnteConsultaServiceLoteTest {

    private EnteRepository enteRepo;
    private EnteFinancieroRepository financieroRepo;
    private EnteCuotaRepository cuotaRepo;
    private MuebleRepository muebleRepo;
    private InmuebleRepository inmuebleRepo;
    private VehiculoRepository vehiculoRepo;
    private EquipoRepository equipoRepo;
    private ProveedorRepository proveedorRepo;
    private EnteSucursalRepository asignacionRepo;
    private EnteConsultaService service;

    @BeforeEach
    void setUp() {
        enteRepo = mock(EnteRepository.class);
        financieroRepo = mock(EnteFinancieroRepository.class);
        cuotaRepo = mock(EnteCuotaRepository.class);
        muebleRepo = mock(MuebleRepository.class);
        inmuebleRepo = mock(InmuebleRepository.class);
        vehiculoRepo = mock(VehiculoRepository.class);
        equipoRepo = mock(EquipoRepository.class);
        proveedorRepo = mock(ProveedorRepository.class);
        asignacionRepo = mock(EnteSucursalRepository.class);
        service = new EnteConsultaService(enteRepo, financieroRepo, cuotaRepo, muebleRepo, inmuebleRepo,
                vehiculoRepo, equipoRepo, proveedorRepo, asignacionRepo);
    }

    // ---- fixtures

    private static Ente ente(long id, TipoEnte tipo, Long ref) {
        Ente e = new Ente();
        e.setId(id);
        e.setTipoEnte(tipo);
        e.setReferenciaId(ref);
        return e;
    }

    private static Mueble mueble(long id, String descripcion, String total) {
        Mueble m = new Mueble();
        m.setId(id);
        m.setDescripcion(descripcion);
        m.setMontoTotal(new BigDecimal(total));
        m.setMontoYaPagado(BigDecimal.ZERO);
        return m;
    }

    private static Persona persona(long id, String nombre) {
        Persona p = new Persona();
        p.setId(id);
        p.setNombre(nombre);
        return p;
    }

    private static Proveedor proveedor(long id, Persona persona) {
        Proveedor p = new Proveedor();
        p.setId(id);
        p.setPersona(persona);
        return p;
    }

    private static EnteFinanciero financiero(long id, Ente ente, String total, Persona proveedor) {
        EnteFinanciero f = new EnteFinanciero();
        f.setId(id);
        f.setEnte(ente);
        f.setMontoTotal(new BigDecimal(total));
        f.setMontoYaPagado(BigDecimal.ZERO);
        f.setProveedor(proveedor);
        return f;
    }

    private static EnteCuota cuota(EnteFinanciero f, int numero, String monto) {
        EnteCuota c = new EnteCuota();
        c.setEnteFinanciero(f);
        c.setNumeroCuota(numero);
        c.setMonto(new BigDecimal(monto));
        c.setPagado(false);
        c.setFechaVencimiento(LocalDate.of(2027, 1, numero));
        return c;
    }

    private static EnteSucursal asignacion(long id, Ente ente, long sucursalId, String nombre) {
        Sucursal s = new Sucursal();
        s.setId(sucursalId);
        s.setNombre(nombre);
        EnteSucursal a = new EnteSucursal();
        a.setId(id);
        a.setEnte(ente);
        a.setSucursal(s);
        return a;
    }

    @SuppressWarnings("unchecked")
    private static Collection<Long> ids(Object argumento) {
        return (Collection<Long>) argumento;
    }

    // ---- tests

    @Test
    void lasConsultasNoCrecenConLaCantidadDeEntes() {
        for (int cantidad : new int[] {1, 10, 500}) {
            setUp();
            List<Ente> entes = LongStream.rangeClosed(1, cantidad)
                    .mapToObj(i -> ente(i, TipoEnte.MUEBLE, 1000 + i)).collect(Collectors.toList());
            when(muebleRepo.findParaResumen(any())).thenAnswer(inv -> ids(inv.getArgument(0)).stream()
                    .map(r -> mueble(r, "M" + r, "100")).collect(Collectors.toList()));
            when(financieroRepo.findParaResumen(any())).thenAnswer(inv -> ids(inv.getArgument(0)).stream()
                    .map(e -> financiero(e, entes.get((int) (e - 1)), "50", null)).collect(Collectors.toList()));

            service.populateTransientFields(entes);

            verify(financieroRepo, times(1)).findParaResumen(any());
            verify(muebleRepo, times(1)).findParaResumen(any());
            verify(cuotaRepo, times(1)).findPendientesParaResumen(any());
            verify(asignacionRepo, times(1)).findParaResumen(any());
            assertEquals("M" + (1000 + cantidad), entes.get(cantidad - 1).getDescripcion());
            assertEquals(50.0, entes.get(0).getMontoTotal());
        }
    }

    @Test
    void sinBienesDeUnTipoNoSeConsultaEseTipo() {
        Ente e = ente(1, TipoEnte.MUEBLE, 10L);
        when(muebleRepo.findParaResumen(any())).thenReturn(Collections.singletonList(mueble(10, "Silla", "10")));

        service.populateTransientFields(Collections.singletonList(e));

        verifyNoInteractions(inmuebleRepo, vehiculoRepo, equipoRepo, cuotaRepo, proveedorRepo);
        assertEquals("Silla", e.getDescripcion());
        assertEquals("Sin sucursal", e.getSucursalesConcatenadas());
    }

    @Test
    void cadaEnteRecibeSuBienSusCuotasYSusSucursales() {
        Ente a = ente(1, TipoEnte.MUEBLE, 10L);
        Ente b = ente(2, TipoEnte.MUEBLE, 20L);
        when(muebleRepo.findParaResumen(any())).thenReturn(Arrays.asList(mueble(20, "B", "300"), mueble(10, "A", "100")));
        EnteFinanciero fa = financiero(7, a, "5000", null);
        when(financieroRepo.findParaResumen(any())).thenReturn(Collections.singletonList(fa));
        when(cuotaRepo.findPendientesParaResumen(any())).thenReturn(Arrays.asList(cuota(fa, 2, "1500"), cuota(fa, 3, "2500")));
        when(asignacionRepo.findParaResumen(any())).thenReturn(Arrays.asList(
                asignacion(1, a, 1, "SUC. CENTRAL"), asignacion(2, a, 13, "DEPOSITO"), asignacion(3, b, 13, "DEPOSITO")));

        service.populateTransientFields(Arrays.asList(a, b));

        assertEquals("A", a.getDescripcion());
        assertEquals(5000.0, a.getMontoTotal());
        assertEquals(4000.0, a.getMontoPendiente(), "suma de las cuotas pendientes");
        assertEquals(2, a.getCuotasFaltantes());
        assertEquals("SUC. CENTRAL, DEPOSITO", a.getSucursalesConcatenadas());
        assertEquals(Arrays.asList(1L, 13L), a.getSucursalIds());

        assertEquals("B", b.getDescripcion());
        assertEquals(300.0, b.getMontoTotal());
        assertNull(b.getCuotasFaltantes());
        assertEquals("DEPOSITO", b.getSucursalesConcatenadas());
    }

    @Test
    void elProveedorDelFinancieroYDelAlquilerSeBuscanJuntosPorPersona() {
        Persona delFinanciero = persona(100, "FINANCIERA");
        Persona delAlquiler = persona(200, "DUEÑO");
        Ente a = ente(1, TipoEnte.MUEBLE, 10L);
        Ente c = ente(3, TipoEnte.INMUEBLE, 30L);
        when(muebleRepo.findParaResumen(any())).thenReturn(Collections.singletonList(mueble(10, "A", "1")));
        Inmueble i = new Inmueble();
        i.setId(30L);
        i.setDireccion("Calle 1");
        i.setAlquilerProveedor(delAlquiler);
        when(inmuebleRepo.findParaResumen(any())).thenReturn(Collections.singletonList(i));
        when(financieroRepo.findParaResumen(any())).thenReturn(Collections.singletonList(financiero(7, a, "10", delFinanciero)));
        when(proveedorRepo.findParaResumenByPersonaIds(any()))
                .thenReturn(Arrays.asList(proveedor(1, delFinanciero), proveedor(2, delAlquiler)));

        service.populateTransientFields(Arrays.asList(a, c));

        verify(proveedorRepo, times(1)).findParaResumenByPersonaIds(argThat(x -> x.containsAll(Arrays.asList(100L, 200L))));
        assertEquals("FINANCIERA", a.getProveedorNombre());
        assertEquals("DUEÑO", c.getProveedorNombre());
        assertEquals("Calle 1", c.getDescripcion());
    }

    @Test
    void elEquipoUsaSuFinanciero() {
        Ente e = ente(5, TipoEnte.EQUIPO, 50L);
        Equipo eq = new Equipo();
        eq.setId(50L);
        eq.setIdentificador("EQ-1");
        EquipoFinanciero ef = new EquipoFinanciero();
        ef.setMontoTotal(new BigDecimal("800"));
        ef.setMontoYaPagado(BigDecimal.ZERO);
        ef.setCantidadCuotas(4);
        ef.setCantidadCuotasPagadas(1);
        Moneda gs = new Moneda();
        gs.setId(1L);
        gs.setSimbolo("Gs.");
        ef.setMoneda(gs);
        eq.setFinanciero(ef);
        when(equipoRepo.findParaResumen(any())).thenReturn(Collections.singletonList(eq));

        service.populateTransientFields(Collections.singletonList(e));

        assertEquals("EQ-1", e.getDescripcion());
        assertEquals(800.0, e.getMontoTotal());
        assertEquals(3, e.getCuotasFaltantes());
        assertEquals("Gs.", e.getMonedaSimbolo());
    }

    @Test
    void unBienQueNoExisteDejaElResumenVacio() {
        Ente e = ente(9, TipoEnte.MUEBLE, 999L);
        e.setDescripcion("de la columna");
        when(muebleRepo.findParaResumen(any())).thenReturn(Collections.emptyList());

        service.populateTransientFields(Collections.singletonList(e));

        assertNull(e.getDescripcion(), "igual que antes: el resumen sin bien pisa la descripcion con null");
        assertNull(e.getMontoTotal());
    }

    @Test
    void repetidosYNullsNoRompenNiRepitenConsultas() {
        Ente a = ente(1, TipoEnte.MUEBLE, 10L);
        when(muebleRepo.findParaResumen(any())).thenReturn(Collections.singletonList(mueble(10, "A", "1")));
        List<Ente> entes = new ArrayList<>(Arrays.asList(a, null, a));

        service.populateTransientFields(entes);

        verify(muebleRepo, times(1)).findParaResumen(argThat(x -> x.size() == 1));
        assertEquals("A", a.getDescripcion());
    }

    @Test
    void listaVaciaNoConsulta() {
        service.populateTransientFields(Collections.<Ente>emptyList());
        service.populateTransientFields((Ente) null);
        verifyNoInteractions(financieroRepo, muebleRepo, asignacionRepo);
    }

    @Test
    void laBusquedaConResumenFiltraYPaginaSobreTodos() {
        List<Ente> entes = LongStream.rangeClosed(1, 7)
                .mapToObj(i -> ente(i, TipoEnte.MUEBLE, 10 + i)).collect(Collectors.toList());
        when(enteRepo.findAllWithFiltersList(any(), any())).thenReturn(entes);
        when(muebleRepo.findParaResumen(any())).thenAnswer(inv -> ids(inv.getArgument(0)).stream()
                .map(r -> mueble(r, "M" + r, "100")).collect(Collectors.toList()));

        EnteSearchResponse r = service.searchWithSummary(null, null, null, null, null, 1, 5);

        assertEquals(7, r.getSummary().getTotalBienes());
        assertEquals(700.0, r.getSummary().getTotalComprometido());
        assertEquals(2, r.getPage().getContent().size());
        verify(muebleRepo, times(1)).findParaResumen(any());
    }
}
