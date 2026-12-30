package com.franco.dev.graphql.operaciones;

import com.franco.dev.service.operaciones.InventarioSecurityService;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.dto.StockPorTipoMovimientoDto;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.operaciones.dto.CantidadSugeridaPorSucursalDto;
import com.franco.dev.domain.operaciones.MovimientoStock;
import com.franco.dev.domain.operaciones.enums.TipoMovimiento;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.fmc.model.PushNotificationRequest;
import com.franco.dev.fmc.service.NotificationTemplateService;
import com.franco.dev.fmc.service.PushNotificationService;
import com.franco.dev.fmc.service.NotificationRoleService;
import com.franco.dev.graphql.operaciones.input.MovimientoStockInput;
import com.franco.dev.repository.personas.UsuarioRepository;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.operaciones.MovimientoStockService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.productos.CodigoService;
import com.franco.dev.service.productos.ProductoService;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.franco.dev.utilitarios.Paginacion;
import org.springframework.stereotype.Component;

import java.text.DecimalFormat;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

@Component
public class MovimientoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    @Autowired
    private InventarioSecurityService seg;

    @Autowired
    private com.franco.dev.service.productos.StockComprasVisibilidad stockCompras;

    @Autowired
    private MovimientoStockService service;

    @Autowired
    private com.franco.dev.service.operaciones.ReporteMovimientosProductoService reporteMovimientosProducto;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private SucursalService sucursalService;

    @Autowired
    private ProductoService productoService;

    @Autowired
    private CodigoService codigoService;

    @Autowired
    private PushNotificationService pushNotificationService;

    @Autowired
    private NotificationTemplateService notificationTemplateService;

    @Autowired
    private NotificationRoleService notificationRoleService;

    @Autowired
    private UsuarioRepository usuarioRepository;

    private static final DecimalFormat df = new DecimalFormat("#,###.##");

    public Page<MovimientoStock> findMovimientoStockByFilters(String inicio,
            String fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId,
            Integer page, Integer size) {
        Pageable pageable = Paginacion.of(page, size);
        if (productoId == null || inicio == null || fin == null)
            return null;
        return service.findMovimientoStockWithFilters(stringToDate(inicio), stringToDate(fin), sucursalList, productoId,
                tipoMovimientoList, usuarioId, pageable);
    }

    /**
     * Insumos de la cantidad sugerida para todas las sucursales pedidas, en UN request.
     *
     * El diálogo de ítem de compra pedia esto con dos consultas encadenadas por sucursal
     * —{@code findMovimientoStockByFilters} con {@code size: 1000}, primero compras y en su
     * respuesta ventas—, escalonadas con {@code setTimeout}. Con 10 distribuciones eran 20 idas y
     * vueltas y decenas de miles de filas para terminar en cuatro numeros por sucursal.
     *
     * Devuelve solo las sucursales con movimientos en el rango; el cliente muestra el resto en
     * cero, igual que hace con {@code stockPorSucursales}.
     */
    public List<CantidadSugeridaPorSucursalDto> cantidadSugeridaPorSucursales(Long productoId,
            String inicio, String fin, List<Long> sucursalList) {
        if (productoId == null || inicio == null || fin == null) {
            return new ArrayList<>();
        }
        return service.cantidadSugeridaPorSucursales(productoId, stringToDate(inicio), stringToDate(fin),
                sucursalList);
    }

    public Optional<MovimientoStock> movimientoStock(Long id, Long sucId) {
        return service.findById(new EmbebedPrimaryKey(id, sucId));
    }

    public List<MovimientoStock> movimientosStock(int page, int size, Long sucId) {
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    public MovimientoStock saveMovimientoStock(MovimientoStockInput input) {
        seg.requireAnyRole(InventarioSecurityService.EDITAR_PRODUCTOS);
        try {
            MovimientoStock e = new MovimientoStock();
            if (input.getId() != null && input.getId() != 0) {
                e.setId(input.getId());
            }
            e.setSucursalId(input.getSucursalId());
            e.setTipoMovimiento(input.getTipoMovimiento());
            e.setReferencia(input.getReferencia() != null ? input.getReferencia().longValue() : null);
            e.setCantidad(input.getCantidad() != null ? input.getCantidad().doubleValue() : null);
            e.setEstado(input.getEstado());

            if (input.getUsuarioId() != null) {
                e.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
            }
            if (input.getProductoId() != null) {
                e.setProducto(productoService.findById(input.getProductoId()).orElse(null));
            }

            MovimientoStock saved = service.save(e);
            try {
                enviarNotificacionAjusteStock(saved);
            } catch (Throwable t) {
                // Silent notification error
            }

            return saved;
        } catch (Exception ex) {
            System.out.println("Error in saveMovimientoStock: " + ex.getMessage());
            ex.printStackTrace();
            throw ex;
        }
    }

    public Boolean deleteMovimientoStock(Long id, Long sucId) {
        seg.requireAnyRole();
        return service.deleteById(new EmbebedPrimaryKey(id, sucId));
    }

    public Long countMovimientoStock() {
        return service.count();
    }

    public List<MovimientoStock> movimientoStockByFecha(String inicio, String fin, Long sucId) {
        return service.findByDate(inicio, fin);
    }

    /**
     * Sin VER STOCK COMPRAS (#729): COMPRAS devuelve null, y el total (sin sucursal) no la incluye.
     */
    public Double stockPorProducto(Long id, Long sucId) {
        if (sucId == null) {
            if (stockCompras.ocultaCompras()) {
                return service.stockByProductoIdExcluyendoNombresSucursal(id,
                        java.util.Collections.singletonList(
                                com.franco.dev.service.productos.StockComprasVisibilidad.NOMBRE_COMPRAS));
            }
            return service.stockByProductoId(id);
        }
        if (stockCompras.ocultar(sucId)) return null;
        return service.stockByProductoIdAndSucursalId(id, sucId);
    }

    public Double stockByProductoIdExeptMovimientoId(Long productoId, Long movimientoId, Long sucursalId) {
        if (stockCompras.ocultar(sucursalId)) return null; // #729
        return service.stockByProductoIdExecptMovStockId(productoId, movimientoId, sucursalId);
    }

    public Double stockByProductoIdAntesDeFecha(Long productoId, Long sucursalId, String fecha) {
        if (stockCompras.ocultar(sucursalId)) return null; // #729
        LocalDateTime fechaDate = stringToDate(fecha);
        return service.stockByProductoIdAndSucursalIdAntesDeFecha(productoId, sucursalId, fechaDate);
    }

    public Double findStockWithFilters(String inicio,
            String fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId) {
        if (productoId == null || inicio == null || fin == null)
            return null;
        sucursalList = sucursalesVisibles(sucursalList);
        if (sucursalList != null && sucursalList.isEmpty()) return null;
        return service.findStockWithFilters(stringToDate(inicio), stringToDate(fin), sucursalList, productoId,
                tipoMovimientoList, usuarioId);
    }

    public List<StockPorTipoMovimientoDto> findStockPorTipoMovimiento(String inicio,
            String fin,
            List<Long> sucursalList,
            Long productoId,
            List<TipoMovimiento> tipoMovimientoList,
            Long usuarioId) {
        if (productoId == null || inicio == null || fin == null)
            return null;
        sucursalList = sucursalesVisibles(sucursalList);
        if (sucursalList != null && sucursalList.isEmpty()) return java.util.Collections.emptyList();
        return service.findStockPorTipoMovimiento(stringToDate(inicio), stringToDate(fin), sucursalList, productoId,
                tipoMovimientoList, usuarioId);
    }

    /** PDF (base64) de los movimientos de un producto. Una lista null, vacía o con null («Todas») no filtra. */
    public String reporteMovimientosProducto(String inicio, String fin, List<Long> sucursalList, Long productoId,
                                             List<TipoMovimiento> tipoMovimientoList, Long usuarioId) {
        List<Long> visibles = sucursalesVisibles(sinFiltroSiVacia(sucursalList));
        return reporteMovimientosProducto.generar(stringToDate(inicio), stringToDate(fin), visibles, productoId,
                sinFiltroSiVacia(tipoMovimientoList), usuarioId);
    }

    private static <T> List<T> sinFiltroSiVacia(List<T> lista) {
        return lista == null || lista.isEmpty() || lista.contains(null) ? null : lista;
    }

    /**
     * Sin VER STOCK COMPRAS se saca COMPRAS de la lista (#731). Una lista null significa "todas":
     * se reemplaza por todas menos COMPRAS. Puede quedar vacía si solo se pidió COMPRAS.
     */
    private List<Long> sucursalesVisibles(List<Long> sucursalList) {
        if (!stockCompras.ocultaCompras()) return sucursalList;
        java.util.Set<Long> compras = stockCompras.idsCompras();
        if (compras.isEmpty()) return sucursalList;
        List<Long> base = sucursalList;
        if (base == null) {
            base = new java.util.ArrayList<>();
            for (com.franco.dev.domain.empresarial.Sucursal suc : sucursalService.findAll2()) base.add(suc.getId());
        }
        List<Long> visibles = new java.util.ArrayList<>();
        for (Long id : base) if (id != null && !compras.contains(id)) visibles.add(id);
        return visibles;
    }

    private void enviarNotificacionAjusteStock(MovimientoStock saved) {
        if (saved == null || saved.getSucursalId() == null) {
            return;
        }

        try {
            List<Long> usuarioIds = notificationRoleService.getUserIdsParaTipo("AJUSTE_STOCK");

            if (usuarioIds.isEmpty()) {
                return;
            }

            // Recargar entidades para evitar LazyInitializationException
            Sucursal sucursal = null;
            if (sucursalService != null && saved.getSucursalId() != null) {
                try {
                    sucursal = sucursalService.findById(saved.getSucursalId()).orElse(null);
                } catch (Exception e) {
                }
            }

            if (saved.getUsuario() != null) {
                Usuario u = usuarioService.findById(saved.getUsuario().getId()).orElse(null);
                saved.setUsuario(u);
            }

            if (saved.getProducto() != null) {
                com.franco.dev.domain.productos.Producto p = productoService.findById(saved.getProducto().getId())
                        .orElse(null);
                saved.setProducto(p);
            }

            PushNotificationRequest request = notificationTemplateService.ajusteStock(saved, sucursal, df);
            if (request != null) {
                request.setUsuarioIds(usuarioIds);
                pushNotificationService.sendPushNotificationToToken(request);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

}
