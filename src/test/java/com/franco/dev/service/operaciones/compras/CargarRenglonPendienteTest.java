package com.franco.dev.service.operaciones.compras;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.operaciones.DocumentoRecibido;
import com.franco.dev.domain.operaciones.DocumentoRecibidoItem;
import com.franco.dev.domain.operaciones.Pedido;
import com.franco.dev.domain.operaciones.PedidoItem;
import com.franco.dev.domain.operaciones.PedidoSucursalEntrega;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.domain.productos.ProveedorCodigoProducto;
import com.franco.dev.graphql.operaciones.GuardadoPedidoItemGraphQL;
import com.franco.dev.graphql.operaciones.compras.RepartoRenglonMobileInput;
import com.franco.dev.graphql.operaciones.compras.SugerenciaProductoMobile;
import com.franco.dev.graphql.operaciones.input.PedidoItemDistribucionInput;
import com.franco.dev.graphql.operaciones.input.PedidoItemInput;
import com.franco.dev.repository.operaciones.DocumentoRecibidoItemRepository;
import com.franco.dev.repository.operaciones.PedidoSucursalEntregaRepository;
import com.franco.dev.repository.productos.ProveedorCodigoProductoRepository;
import com.franco.dev.service.financiero.CotizacionService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.productos.PresentacionService;
import graphql.GraphQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Cargar desde el celular un renglón que quedó afuera de la compra (PWA #124): crea su ítem en el pedido. */
class CargarRenglonPendienteTest {

    @Mock private ComprasSecurityService seguridad;
    @Mock private RenglonPendienteService renglonPendienteService;
    @Mock private PresentacionService presentacionService;
    @Mock private PedidoSucursalEntregaRepository pedidoSucursalEntregaRepository;
    @Mock private GuardadoPedidoItemGraphQL guardadoPedidoItemGraphQL;
    @Mock private DocumentoRecibidoItemRepository renglonRepository;
    @Mock private AprendizajeProveedor aprendizaje;
    @Mock private ProveedorCodigoProductoRepository aprendizajeRepository;
    @Mock private MonedaService monedaService;
    @Mock private CotizacionService cotizacionService;
    @InjectMocks private ComprasMobileService service;
    private AutoCloseable mocks;

    private DocumentoRecibidoItem renglon;
    private DocumentoRecibido doc;
    private Pedido pedido;
    private Presentacion caja;
    private final PedidoItem item = new PedidoItem();

    @BeforeEach
    void setUp() {
        mocks = MockitoAnnotations.openMocks(this);
        pedido = new Pedido();
        pedido.setId(7L);
        pedido.setMoneda(moneda("GUARANI"));
        doc = new DocumentoRecibido();
        doc.setId(10L);
        doc.setPedido(pedido);
        doc.setMoneda("PYG");
        doc.setCargarAlFinalizar(true);
        doc.setProveedor(new Proveedor());
        renglon = new DocumentoRecibidoItem();
        renglon.setId(1L);
        renglon.setOrden(4);
        renglon.setDocumentoRecibido(doc);
        renglon.setDescripcion("MECANO TUERCA");
        renglon.setCodigoProveedor("M-1");
        renglon.setCantidad(3.0);
        renglon.setPrecioUnitario(12000.0);
        renglon.setTotal(36000.0);
        Producto producto = new Producto();
        producto.setId(50L);
        producto.setActivo(true);
        caja = new Presentacion();
        caja.setId(30L);
        caja.setProducto(producto);
        caja.setCantidad(12.0);
        caja.setActivo(true);
        item.setId(101L);
        when(renglonPendienteService.renglonParaCargar(1L)).thenReturn(renglon);
        when(presentacionService.findById(30L)).thenReturn(Optional.of(caja));
        when(guardadoPedidoItemGraphQL.guardarPedidoItemConDistribuciones(any(), any(), isNull())).thenReturn(item);
        when(renglonRepository.save(any(DocumentoRecibidoItem.class))).thenAnswer(inv -> inv.getArgument(0));
        entregaEn(20L);
    }

    @AfterEach
    void tearDown() throws Exception {
        mocks.close();
    }

    private static Moneda moneda(String denominacion) {
        Moneda m = new Moneda();
        m.setDenominacion(denominacion);
        return m;
    }

    private void entregaEn(Long... ids) {
        List<PedidoSucursalEntrega> entregas = new ArrayList<>();
        for (Long id : ids) {
            Sucursal s = new Sucursal();
            s.setId(id);
            PedidoSucursalEntrega e = new PedidoSucursalEntrega();
            e.setSucursal(s);
            entregas.add(e);
        }
        when(pedidoSucursalEntregaRepository.findByPedidoIdOrderBySucursalIdAsc(7L)).thenReturn(entregas);
    }

    private static RepartoRenglonMobileInput reparto(long sucursalId, double cantidad) {
        RepartoRenglonMobileInput r = new RepartoRenglonMobileInput();
        r.setRenglonId(1L);
        r.setSucursalId(sucursalId);
        r.setCantidad(cantidad);
        return r;
    }

    @SuppressWarnings("unchecked")
    private List<PedidoItemDistribucionInput> distribucionGuardada(ArgumentCaptor<PedidoItemInput> input) {
        ArgumentCaptor<List<PedidoItemDistribucionInput>> d = ArgumentCaptor.forClass(List.class);
        verify(guardadoPedidoItemGraphQL).guardarPedidoItemConDistribuciones(input.capture(), d.capture(), isNull());
        return d.getValue();
    }

    @Test
    void creaElItemEnUnidadesBaseYVinculaElRenglon() {
        service.cargarRenglonEnPedido(1L, 30L, null, true, null);

        ArgumentCaptor<PedidoItemInput> input = ArgumentCaptor.forClass(PedidoItemInput.class);
        List<PedidoItemDistribucionInput> reparto = distribucionGuardada(input);
        assertEquals(7L, input.getValue().getPedidoId());
        assertEquals(50L, input.getValue().getProductoId());
        assertEquals(36.0, input.getValue().getCantidadSolicitada(), 1e-9);
        assertEquals(1000.0, input.getValue().getPrecioUnitarioSolicitado(), 1e-9);
        assertEquals(1, reparto.size());
        assertEquals(20L, reparto.get(0).getSucursalEntregaId());
        assertEquals(36.0, reparto.get(0).getCantidadAsignada(), 1e-9);
        assertSame(item, renglon.getPedidoItem());
        assertEquals("MANUAL", renglon.getTipoMatch());
        verify(aprendizaje).aprender(doc.getProveedor(), renglon, caja, 12.0);
    }

    @Test
    void elBultoElegidoMandaSobreElDeLaPresentacion() {
        service.cargarRenglonEnPedido(1L, 30L, 6.0, false, null);

        ArgumentCaptor<PedidoItemInput> input = ArgumentCaptor.forClass(PedidoItemInput.class);
        distribucionGuardada(input);
        assertEquals(18.0, input.getValue().getCantidadSolicitada(), 1e-9);
        assertEquals(2000.0, input.getValue().getPrecioUnitarioSolicitado(), 1e-9);
        verifyNoInteractions(aprendizaje);
    }

    @Test
    void conVariasSucursalesUsaElReparto() {
        entregaEn(20L, 21L);
        service.cargarRenglonEnPedido(1L, 30L, null, false, Arrays.asList(reparto(20, 1), reparto(21, 2)));

        List<PedidoItemDistribucionInput> d = distribucionGuardada(ArgumentCaptor.forClass(PedidoItemInput.class));
        assertEquals(2, d.size());
        assertEquals(12.0, d.get(0).getCantidadAsignada(), 1e-9);
        assertEquals(24.0, d.get(1).getCantidadAsignada(), 1e-9);
    }

    @Test
    void conVariasSucursalesYRepartoIncompletoNoCarga() {
        entregaEn(20L, 21L);
        assertThrows(GraphQLException.class,
                () -> service.cargarRenglonEnPedido(1L, 30L, null, false, Collections.singletonList(reparto(20, 1))));
        verifyNoInteractions(guardadoPedidoItemGraphQL);
    }

    @Test
    void convierteElPrecioConLaCotizacionDelPedido() {
        pedido.setMoneda(moneda("DOLAR"));
        pedido.setCotizacion(8000.0);
        service.cargarRenglonEnPedido(1L, 30L, null, false, null);

        ArgumentCaptor<PedidoItemInput> input = ArgumentCaptor.forClass(PedidoItemInput.class);
        distribucionGuardada(input);
        assertEquals(0.125, input.getValue().getPrecioUnitarioSolicitado(), 1e-9);
    }

    @Test
    void facturaEnDolaresSinCotizacionUsaLaDelSistema() {
        doc.setMoneda("USD");
        renglon.setTotal(36.0);
        Moneda dolar = moneda("DOLAR");
        dolar.setId(2L);
        when(monedaService.findByDescripcion("DOLAR")).thenReturn(dolar);
        when(cotizacionService.paraCompraDouble(dolar)).thenReturn(8000.0);
        service.cargarRenglonEnPedido(1L, 30L, null, false, null);

        ArgumentCaptor<PedidoItemInput> input = ArgumentCaptor.forClass(PedidoItemInput.class);
        distribucionGuardada(input);
        assertEquals(8000.0, input.getValue().getPrecioUnitarioSolicitado(), 1e-9);
    }

    @Test
    void sinCotizacionNoInventaElPrecio() {
        pedido.setMoneda(moneda("DOLAR"));
        assertThrows(GraphQLException.class, () -> service.cargarRenglonEnPedido(1L, 30L, null, false, null));
        verifyNoInteractions(guardadoPedidoItemGraphQL);
    }

    /** La descripción del renglón ya se vinculó antes a la caja. */
    private void aprendidoPorDescripcion() {
        doc.getProveedor().setId(9L);
        caja.getProducto().setDescripcion("CHOCOLATE MECANO");
        ProveedorCodigoProducto aprendido = new ProveedorCodigoProducto();
        aprendido.setPresentacion(caja);
        aprendido.setFactor(12.0);
        aprendido.setDescripcionProveedor("MECANO TUERCA");
        aprendido.setDescripcionNormalizada("MECANO TUERCA");
        when(aprendizajeRepository.findByProveedorIdAndDescripcionNormalizada(9L, "MECANO TUERCA"))
                .thenReturn(Collections.singletonList(aprendido));
        when(renglonRepository.findById(1L)).thenReturn(Optional.of(renglon));
    }

    @Test
    void sugiereProductosParaElPendiente() {
        aprendidoPorDescripcion();
        List<SugerenciaProductoMobile> sugeridas = service.sugerenciasDePendiente(1L);
        assertEquals(1, sugeridas.size());
        assertEquals(30L, sugeridas.get(0).getPresentacionId());
        assertEquals(12.0, sugeridas.get(0).getFactor(), 1e-9);
    }

    @Test
    void sinSugerenciasSiYaEstaCargadoODescartado() {
        aprendidoPorDescripcion();
        renglon.setDescartado(true);
        assertTrue(service.sugerenciasDePendiente(1L).isEmpty());
        renglon.setDescartado(false);
        renglon.setProducto(caja.getProducto());
        assertTrue(service.sugerenciasDePendiente(1L).isEmpty());
        assertTrue(service.sugerenciasDePendiente(99L).isEmpty());
    }

    @Test
    void sinSucursalDeEntregaNoCarga() {
        entregaEn();
        assertThrows(GraphQLException.class, () -> service.cargarRenglonEnPedido(1L, 30L, null, false, null));
        verifyNoInteractions(guardadoPedidoItemGraphQL);
    }
}
