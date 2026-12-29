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
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * PDF de los movimientos de un producto, con el saldo de la sucursal después de cada uno. Sin {@code @Transactional} a
 * propósito: las lecturas son cortas y el PDF se arma sin retener una conexión de la base.
 */
@Service
@RequiredArgsConstructor
public class ReporteMovimientosProductoService {

    private static final Logger log = LoggerFactory.getLogger(ReporteMovimientosProductoService.class);

    /** Hay productos con más de 100.000 movimientos en un año: pasado el tope se rechaza, no se recorta. */
    static final int MAXIMO = 10_000;

    private static final DateTimeFormatter FMT_FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final MovimientoStockRepository repository;
    private final ProductoService productoService;
    private final SucursalService sucursalService;
    private final UsuarioService usuarioService;
    private final TesoreriaSecurityService seguridad;
    private final ImageService imageService;

    private volatile JasperReport plantilla;

    /** Fila de la tabla: todo pre-formateado, la plantilla solo lo ubica. */
    @Data
    @AllArgsConstructor
    public static class Fila {
        private String sucursal;
        private String fecha;
        private String tipo;
        private String cantidad;
        private String saldo;
        private String usuario;
        private String estado;
        private Boolean inactivo;
    }

    /** {@code sucursales}, {@code tipos} y {@code usuarioId} null no filtran. */
    public String generar(LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales, Long productoId,
                          List<TipoMovimiento> tipos, Long usuarioId) {
        try {
            return Base64.getEncoder().encodeToString(
                    JasperExportManager.exportReportToPdf(llenar(inicio, fin, sucursales, productoId, tipos, usuarioId)));
        } catch (JRException e) {
            log.error("Error generando el reporte de movimientos del producto {}", productoId, e);
            throw new GraphQLException("No se pudo generar el reporte de movimientos");
        }
    }

    JasperPrint llenar(LocalDateTime inicio, LocalDateTime fin, List<Long> sucursales, Long productoId,
                       List<TipoMovimiento> tipos, Long usuarioId) throws JRException {
        if (inicio == null || fin == null) throw new GraphQLException("Falta el rango de fechas");
        Producto producto = productoService.findById(productoId)
                .orElseThrow(() -> new GraphQLException("Producto no encontrado: " + productoId));
        Map<Long, String> nombres = new HashMap<>();
        for (Sucursal s : sucursalService.findAll2()) nombres.put(s.getId(), s.getNombre());
        List<Long> ids = sucursales != null ? sucursales : new ArrayList<>(nombres.keySet());
        List<String> nombresTipo = (tipos != null ? tipos : Arrays.asList(TipoMovimiento.values())).stream()
                .map(Enum::name).collect(Collectors.toList());

        List<Object[]> movimientos = ids.isEmpty() ? new ArrayList<>() : repository.movimientosConSaldo(productoId, inicio,
                fin, ids, nombresTipo, usuarioId != null ? usuarioId : 0L, MAXIMO + 1);
        if (movimientos.isEmpty()) {
            throw new GraphQLException("No hay movimientos para los filtros aplicados");
        }
        if (movimientos.size() > MAXIMO) {
            throw new GraphQLException("Son más de " + numero(BigDecimal.valueOf(MAXIMO))
                    + " movimientos: elegí un rango de fechas más corto o menos sucursales");
        }

        List<Fila> filas = new ArrayList<>(movimientos.size());
        Map<String, BigDecimal> totales = new TreeMap<>();
        BigDecimal totalPeriodo = BigDecimal.ZERO;
        for (Object[] m : movimientos) {
            Long sucursalId = ((Number) m[0]).longValue();
            String tipo = etiqueta((String) m[2]);
            BigDecimal cantidad = (BigDecimal) m[3];
            boolean activo = Boolean.TRUE.equals(m[6]);
            filas.add(new Fila(nombres.getOrDefault(sucursalId, "Sucursal " + sucursalId),
                    FMT_FECHA.format(((Timestamp) m[1]).toLocalDateTime()), tipo,
                    (cantidad.signum() > 0 ? "+" : "") + numero(cantidad), numero((BigDecimal) m[4]),
                    m[5] != null ? (String) m[5] : "-", activo ? "Activo" : "Inactivo", !activo));
            if (activo) {
                totales.merge(tipo, cantidad, BigDecimal::add);
                totalPeriodo = totalPeriodo.add(cantidad);
            }
        }

        double stockActual = repository.stockPorSucursales(productoId).stream()
                .filter(s -> ids.contains(s.getSucursalId()) && s.getCantidad() != null)
                .mapToDouble(StockPorSucursalDto::getCantidad).sum();

        Map<String, Object> p = new HashMap<>();
        p.put("logo", imageService.getLogoReporte());
        p.put("producto", producto.getId() + " - " + producto.getDescripcion());
        p.put("desdeFiltro", FMT_FECHA.format(inicio));
        p.put("hastaFiltro", FMT_FECHA.format(fin));
        p.put("sucursalesFiltro", ids.size() <= 3
                ? ids.stream().map(id -> nombres.getOrDefault(id, "Sucursal " + id)).collect(Collectors.joining(", "))
                : ids.size() + " sucursales");
        p.put("tipoFiltro", tipos == null ? "Todos"
                : nombresTipo.stream().map(ReporteMovimientosProductoService::etiqueta).collect(Collectors.joining(", ")));
        p.put("usuarioFiltro", usuarioId == null ? "Todos"
                : usuarioService.findById(usuarioId).map(Usuario::getNickname).orElse("Usuario " + usuarioId));
        Usuario generadoPor = seguridad.currentUsuario();
        p.put("usuario", generadoPor != null ? generadoPor.getNickname() : "-");
        p.put("fechaGeneracion", FMT_FECHA.format(LocalDateTime.now()));
        p.put("cantidad", numero(BigDecimal.valueOf(filas.size())));
        p.put("stockActual", numero(BigDecimal.valueOf(stockActual)));
        p.put("totales", totales.entrySet().stream().map(e -> e.getKey() + ": " + numero(e.getValue()))
                .collect(Collectors.joining("  |  ")) + (totales.isEmpty() ? "" : "  |  ") + "Total: " + numero(totalPeriodo));
        return JasperFillManager.fillReport(plantilla(), p, new JRBeanCollectionDataSource(filas));
    }

    private JasperReport plantilla() throws JRException {
        JasperReport compilada = plantilla;
        if (compilada == null) {
            try (InputStream is = new ClassPathResource("reports/movimientos-producto.jrxml").getInputStream()) {
                compilada = JasperCompileManager.compileReport(is);
            } catch (IOException e) {
                throw new JRException("No se encontró la plantilla de movimientos de producto", e);
            }
            plantilla = compilada;
        }
        return compilada;
    }

    /** VENTA → Venta. */
    private static String etiqueta(String tipo) {
        return tipo.charAt(0) + tipo.substring(1).toLowerCase(Locale.ROOT);
    }

    /** Separadores paraguayos y hasta 3 decimales (pesables en gramos). Redondea antes: un residuo daría «-0». */
    private static String numero(BigDecimal valor) {
        return new DecimalFormat("#,##0.###", new DecimalFormatSymbols(Locale.GERMANY))
                .format(valor.setScale(3, RoundingMode.HALF_UP));
    }
}
