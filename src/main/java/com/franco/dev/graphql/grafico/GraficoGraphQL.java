package com.franco.dev.graphql.grafico;

import com.franco.dev.domain.financiero.GastoPorCategoria;
import com.franco.dev.domain.grafico.CompraPorProveedor;
import com.franco.dev.domain.grafico.CompraProveedorDetalle;
import com.franco.dev.domain.grafico.IngresoGastoSerieGrafico;
import com.franco.dev.domain.grafico.VentasPorHoraSerieGrafico;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.graphql.financiero.dto.FormaPagoEstadistica;
import com.franco.dev.graphql.grafico.dto.ConvenioSucursalIntegridad;
import com.franco.dev.graphql.grafico.input.GraficoExcelExportInput;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;
import com.franco.dev.graphql.operaciones.dto.ProductoVendidoEstadistica;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import com.franco.dev.service.grafico.CompraProveedorGraficoService;
import com.franco.dev.service.grafico.ConvenioIntegridadService;
import com.franco.dev.service.grafico.GraficoAggregationService;
import com.franco.dev.service.grafico.excel.GraficoExcelExportService;
import com.franco.dev.service.grafico.excel.GraficoExcelTipo;
import com.franco.dev.service.rrhh.RrhhSecurityService;
import graphql.kickstart.tools.GraphQLQueryResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Base64;
import java.util.List;

@Component
@RequiredArgsConstructor
public class GraficoGraphQL implements GraphQLQueryResolver {

    private final GraficoAggregationService graficoAggregationService;
    private final GraficoExcelExportService graficoExcelExportService;
    private final ConvenioIntegridadService convenioIntegridadService;
    private final CompraProveedorGraficoService compraProveedorGraficoService;
    private final RrhhSecurityService securityService;
    private final MonedaDeSalidaService monedaDeSalidaService;

    // #716: todas las consultas de esta clase son solo ADMIN, como el menú Gráficos.

    /** Solo ADMIN, como el menú Gráficos: abre conexiones a la base de cada filial. */
    public List<ConvenioSucursalIntegridad> convenioIntegridadPorSucursal(
            String fechaInicio,
            String fechaFin,
            EstadoVentaCredito estado,
            List<Long> sucIds) {
        securityService.requireAnyRole("ADMIN");
        return convenioIntegridadService.porSucursal(fechaInicio, fechaFin, estado, sucIds);
    }

    public List<VentaPorFuncionario> ventasPorFuncionarioMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            List<Long> usuarioIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.ventasPorFuncionarioMulti(periodos, sucIds, usuarioIds, salida(monedaSalidaId));
    }

    public List<FormaPagoEstadistica> formaPagoEstadisticasMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.formaPagoEstadisticasMulti(periodos, sucIds, salida(monedaSalidaId));
    }

    public List<GastoPorCategoria> gastosPorCategoriaMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.gastosPorCategoriaMulti(periodos, sucIds, salida(monedaSalidaId));
    }

    public List<VentaPorSucursal> ventasPorSucursalMulti(List<PeriodoGraficoInput> periodos, Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.ventasPorSucursalMulti(periodos, salida(monedaSalidaId));
    }

    public List<VentaPorSucursal> deliveryPorSucursalMulti(List<PeriodoGraficoInput> periodos, Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.deliveryPorSucursalMulti(periodos, salida(monedaSalidaId));
    }

    public List<VentaPorCiudad> ventasPorCiudadMulti(List<PeriodoGraficoInput> periodos, Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.ventasPorCiudadMulti(periodos, salida(monedaSalidaId));
    }

    public List<ProductoVendidoEstadistica> productosMasVendidosMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            Integer limit,
            Long familiaId,
            Long subfamiliaId,
            Boolean ascendente,
            List<Long> productoIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.productosMasVendidosMulti(
                periodos, sucIds, limit, familiaId, subfamiliaId, ascendente, productoIds, salida(monedaSalidaId));
    }

    public List<IngresoGastoSerieGrafico> ingresosGastosPorMesMulti(
            List<Integer> anios,
            List<Long> sucIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.ingresosGastosPorMesMulti(anios, sucIds, salida(monedaSalidaId));
    }

    public List<VentasPorHoraSerieGrafico> ventasPorHoraMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return graficoAggregationService.ventasPorHoraMulti(periodos, sucIds, salida(monedaSalidaId));
    }

    /** null = la moneda de la empresa: el gráfico de siempre (#807). */
    private MonedaDeSalida salida(Long monedaSalidaId) {
        return monedaDeSalidaService.resolver(monedaSalidaId).orElse(null);
    }

    public String exportarGraficoExcel(GraficoExcelTipo tipo, GraficoExcelExportInput input) {
        securityService.requireAnyRole("ADMIN");
        try {
            byte[] archivo = graficoExcelExportService.exportar(tipo, input);
            return Base64.getEncoder().encodeToString(archivo);
        } catch (Exception e) {
            throw new RuntimeException("Error al exportar gráfico a Excel: " + e.getMessage(), e);
        }
    }

    public List<CompraPorProveedor> comprasPorProveedorMulti(
            List<PeriodoGraficoInput> periodos,
            List<Long> sucIds,
            Integer limit,
            Long proveedorId,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return compraProveedorGraficoService.comprasPorProveedorMulti(periodos, sucIds, limit, proveedorId, salida(monedaSalidaId));
    }

    public CompraProveedorDetalle compraProveedorDetalle(
            Long proveedorId,
            String mes,
            List<Long> sucIds,
            Integer limit,
            Long monedaSalidaId) {
        securityService.requireAnyRole("ADMIN");
        return compraProveedorGraficoService.compraProveedorDetalle(proveedorId, mes, sucIds, limit, salida(monedaSalidaId));
    }
}
