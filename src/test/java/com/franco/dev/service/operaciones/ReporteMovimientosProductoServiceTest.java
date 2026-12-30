package com.franco.dev.service.operaciones;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.dto.StockPorSucursalDto;
import com.franco.dev.domain.operaciones.enums.TipoMovimiento;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.repository.operaciones.MovimientoStockRepository;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.productos.ProductoService;
import com.franco.dev.service.utils.ImageService;
import graphql.GraphQLException;
import net.sf.jasperreports.engine.JRPrintFrame;
import net.sf.jasperreports.engine.JRPrintImage;
import net.sf.jasperreports.engine.JRPrintPage;
import net.sf.jasperreports.engine.JRPrintText;
import net.sf.jasperreports.engine.JasperPrint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReporteMovimientosProductoServiceTest {

    private static final LocalDateTime INICIO = LocalDateTime.of(2026, 12, 1, 0, 0);
    private static final LocalDateTime FIN = LocalDateTime.of(2026, 12, 28, 23, 59);

    private final MovimientoStockRepository repository = mock(MovimientoStockRepository.class);
    private final ProductoService productos = mock(ProductoService.class);
    private final SucursalService sucursales = mock(SucursalService.class);
    private final UsuarioService usuarios = mock(UsuarioService.class);
    private final TesoreriaSecurityService seguridad = mock(TesoreriaSecurityService.class);
    private final ImageService imagenes = mock(ImageService.class);
    private final ReporteMovimientosProductoService service =
            new ReporteMovimientosProductoService(repository, productos, sucursales, usuarios, seguridad, imagenes);

    @BeforeEach
    void preparar() {
        Producto p = new Producto();
        p.setId(917L);
        p.setDescripcion("CERVEZA DE PRUEBA");
        when(productos.findById(917L)).thenReturn(Optional.of(p));
        when(sucursales.findAll2()).thenReturn(Arrays.asList(sucursal(1L, "CENTRAL"), sucursal(24L, "KM2")));
        Usuario u = new Usuario();
        u.setNickname("GENERADOR");
        when(seguridad.currentUsuario()).thenReturn(u);
        when(repository.stockPorSucursales(917L)).thenReturn(Arrays.asList(
                new StockPorSucursalDto(1L, 70.0), new StockPorSucursalDto(24L, 1000.5), new StockPorSucursalDto(999L, 5000.0)));
    }

    @Test
    void imprimeSaldoTotalesYStockDeLasSucursalesPedidas() throws Exception {
        devolver(fila(1L, "COMPRA", "100", "100", true), fila(1L, "VENTA", "-99", "100", false),
                fila(1L, "VENTA", "-30", "70", true), fila(24L, "AJUSTE", "1000.5", "1000.5", true));

        String t = textos(service.llenar(INICIO, FIN, null, 917L, null, null));

        assertTrue(t.contains("| 917 - CERVEZA DE PRUEBA |"), t);
        assertTrue(t.contains("| CENTRAL |") && t.contains("| KM2 |"), t);
        assertTrue(t.contains("| Compra | +100 | 100 | CAJERO | Activo |"), t);
        assertTrue(t.contains("| Venta | -99 | 100 | CAJERO | Inactivo |"), t);
        assertTrue(t.contains("| Venta | -30 | 70 | CAJERO | Activo |"), t);
        // El inactivo (-99) no suma en el total del período.
        assertTrue(t.contains("| Ajuste: 1.000,5  |  Compra: 100  |  Venta: -30  |  Total: 1.070,5 |"), t);
        // Stock actual sin la sucursal 999, que no se pidió.
        assertTrue(t.contains("| Stock actual: | 1.070,5 |"), t);
        assertTrue(t.contains("| GENERADOR |"), t);
        for (String rotulo : new String[]{"Fecha", "Tipo", "Cantidad", "Saldo", "Usuario", "Estado", "Filtros aplicados", "Resumen"}) {
            assertTrue(t.contains("| " + rotulo + " |"), rotulo + " en " + t);
        }
        assertTrue(t.contains("contando también los que el filtro no muestra."), t);
    }

    @Test
    void unResiduoDecimalDelStockNoSaleComoMenosCero() throws Exception {
        when(repository.stockPorSucursales(917L)).thenReturn(Arrays.asList(
                new StockPorSucursalDto(1L, 0.3), new StockPorSucursalDto(24L, -0.1 - 0.2)));
        devolver(fila(1L, "VENTA", "-1", "0.3", true));
        String t = textos(service.llenar(INICIO, FIN, null, 917L, null, null));
        assertTrue(t.contains("| Stock actual: | 0 |"), t);
    }

    @Test
    void llevaElLogoSoloSiElServidorLoTiene() throws Exception {
        devolver(fila(1L, "VENTA", "-1", "9", true));
        assertEquals(0, logos(service.llenar(INICIO, FIN, null, 917L, null, null)));
        when(imagenes.getLogoReporte()).thenReturn(new BufferedImage(200, 116, BufferedImage.TYPE_INT_RGB));
        assertEquals(1, logos(service.llenar(INICIO, FIN, null, 917L, null, null)));
    }

    @Test
    void sinMovimientosRechazaConMotivo() {
        devolver();
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.generar(INICIO, FIN, null, 917L, null, null));
        assertEquals("No hay movimientos para los filtros aplicados", e.getMessage());
    }

    @Test
    void sinSucursalesVisiblesNoConsulta() {
        assertThrows(GraphQLException.class,
                () -> service.generar(INICIO, FIN, Collections.emptyList(), 917L, null, null));
        verify(repository, never()).movimientosConSaldo(anyLong(), any(), any(), any(), any(), anyLong(), anyInt());
    }

    @Test
    void pasadoElTopeRechazaEnVezDeRecortar() {
        Object[] m = fila(1L, "VENTA", "-1", "1", true);
        when(repository.movimientosConSaldo(anyLong(), any(), any(), any(), any(), anyLong(),
                eq(ReporteMovimientosProductoService.MAXIMO + 1)))
                .thenReturn(Collections.nCopies(ReporteMovimientosProductoService.MAXIMO + 1, m));
        GraphQLException e = assertThrows(GraphQLException.class, () -> service.generar(INICIO, FIN, null, 917L, null, null));
        assertTrue(e.getMessage().startsWith("Son más de 10.000 movimientos"), e.getMessage());
    }

    @Test
    void pasaLosFiltrosALaConsulta() throws Exception {
        devolver(fila(24L, "VENTA", "-1", "9", true));
        service.llenar(INICIO, FIN, Collections.singletonList(24L), 917L, Collections.singletonList(TipoMovimiento.VENTA), 5L);
        verify(repository).movimientosConSaldo(917L, INICIO, FIN, Collections.singletonList(24L),
                Collections.singletonList("VENTA"), 5L, ReporteMovimientosProductoService.MAXIMO + 1);
    }

    private void devolver(Object[]... filas) {
        List<Object[]> lista = Arrays.asList(filas);
        when(repository.movimientosConSaldo(anyLong(), any(), any(), any(), any(), anyLong(), anyInt())).thenReturn(lista);
    }

    private static Object[] fila(Long sucursal, String tipo, String cantidad, String saldo, boolean activo) {
        return new Object[]{java.math.BigInteger.valueOf(sucursal), Timestamp.valueOf(LocalDateTime.of(2026, 12, 5, 10, 15)),
                tipo, new BigDecimal(cantidad), new BigDecimal(saldo), "CAJERO", activo};
    }

    private static Sucursal sucursal(Long id, String nombre) {
        Sucursal s = new Sucursal();
        s.setId(id);
        s.setNombre(nombre);
        return s;
    }

    private static long logos(JasperPrint print) {
        return print.getPages().stream().flatMap(p -> p.getElements().stream()).filter(e -> e instanceof JRPrintImage).count();
    }

    private static String textos(JasperPrint print) {
        StringBuilder sb = new StringBuilder();
        for (JRPrintPage page : print.getPages()) juntar(page.getElements(), sb);
        return sb.toString();
    }

    /** Lo que efectivamente se imprime: un texto que Jasper cortó cuenta solo hasta el corte. */
    private static void juntar(List<?> elementos, StringBuilder sb) {
        for (Object o : elementos) {
            if (o instanceof JRPrintText) {
                JRPrintText t = (JRPrintText) o;
                String texto = t.getFullText() != null ? t.getFullText() : "";
                Integer corte = t.getTextTruncateIndex();
                sb.append("| ").append(corte != null && corte < texto.length() ? texto.substring(0, corte) : texto).append(" ");
            } else if (o instanceof JRPrintFrame) {
                juntar(((JRPrintFrame) o).getElements(), sb);
            }
        }
        sb.append("|");
    }
}
