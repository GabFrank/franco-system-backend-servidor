package com.franco.dev.graphql.operaciones;

import com.franco.dev.domain.operaciones.dto.LoteVentaItemDto;
import com.franco.dev.domain.operaciones.dto.ResultadoBusquedaLoteDto;
import com.franco.dev.service.operaciones.BusquedaLoteService;
import com.franco.dev.service.operaciones.InventarioSecurityService;
import com.franco.dev.domain.operaciones.dto.LoteAsignadoVentaDto;
import com.franco.dev.domain.operaciones.enums.OrigenAsignacionLote;
import com.franco.dev.utilitarios.DateUtils;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLQueryResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Buscar lote por numero (#429, fase 2, entrega 1).
 *
 * Muestra a quien se vendio y que cajero lo hizo, asi que pide lo mismo que el Historial del lote
 * en el desktop: VER PRODUCTOS y ademas ANALISIS DE CAJA o ANALISIS DE VENTA (ADMIN pasa siempre).
 * Se valida aca, con el usuario de la sesion, y no solo en el menu.
 */
@Component
public class BusquedaLoteGraphQL implements GraphQLQueryResolver {

    static final String VER_PRODUCTOS = "VER PRODUCTOS";
    static final int MAX_POR_PAGINA = 100;
    static final String[] ANALISIS = {"ANALISIS DE CAJA", "ANALISIS DE VENTA"};

    @Autowired
    private BusquedaLoteService service;

    @Autowired
    private InventarioSecurityService seguridad;

    public ResultadoBusquedaLoteDto buscarLotePorNumero(String numeroLote, Long productoId) {
        exigirPermisoConsultaLote();
        return service.buscarLotePorNumero(numeroLote, productoId);
    }

    /** De qué lote salió cada ítem de una venta (entrega 2). Mismo permiso que buscar lote. */
    public List<LoteVentaItemDto> lotesDeVenta(Long ventaId, Long sucursalId) {
        exigirPermisoConsultaLote();
        return service.lotesDeVenta(ventaId, sucursalId);
    }

    /** Ventas con lote por cajero y fecha, según quién decidió el lote (#798). Mismo permiso. */
    public Page<LoteAsignadoVentaDto> lotesAsignadosEnVentas(String fechaInicio, String fechaFin, Long sucursalId,
                                                             Long usuarioId, List<OrigenAsignacionLote> origenes,
                                                             int page, int size) {
        exigirPermisoConsultaLote();
        LocalDateTime desde = DateUtils.stringToDate(fechaInicio);
        LocalDateTime hasta = DateUtils.stringToFinDeRango(fechaFin);
        if (desde == null || hasta == null) {
            throw new GraphQLException("Indicá la fecha de inicio y la de fin.");
        }
        return service.lotesAsignadosEnVentas(desde, hasta, sucursalId, usuarioId, origenes,
                PageRequest.of(Math.max(page, 0), size > 0 ? Math.min(size, MAX_POR_PAGINA) : 20));
    }

    void exigirPermisoConsultaLote() {
        if (!seguridad.hasAnyRole(VER_PRODUCTOS) || !seguridad.hasAnyRole(ANALISIS)) {
            throw new GraphQLException("No autorizado: se requiere VER PRODUCTOS y ademas "
                    + "ANALISIS DE CAJA o ANALISIS DE VENTA para consultar lotes.");
        }
    }
}
