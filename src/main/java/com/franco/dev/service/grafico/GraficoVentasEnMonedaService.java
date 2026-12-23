package com.franco.dev.service.grafico;

import com.franco.dev.domain.operaciones.VentaPorCiudad;
import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorHora;
import com.franco.dev.domain.operaciones.VentaPorMes;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.repository.operaciones.DeliveryRepository;
import com.franco.dev.repository.operaciones.VentaRepository;
import com.franco.dev.service.financiero.MonedaDeSalida;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static com.franco.dev.utilitarios.DateUtils.ajustarFinRangoGrafico;
import static com.franco.dev.utilitarios.DateUtils.stringToDate;

/**
 * Los gráficos de ventas en otra moneda que la de la empresa (#807), con la regla de #745: cada venta con su
 * propia cotización. En guaraníes no se pasa por acá.
 */
@Service
@RequiredArgsConstructor
public class GraficoVentasEnMonedaService {

    /** El mismo tope por consulta que {@code VentaService.ventasPorFuncionario}. */
    private static final int MAX_FUNCIONARIOS = 100;
    /** Para el IN de un filtro apagado, que no puede ir vacío. */
    private static final List<Long> SIN_FILTRO = Collections.singletonList(-1L);

    private final VentaRepository ventaRepository;
    private final DeliveryRepository deliveryRepository;

    public List<VentaPorSucursal> porSucursal(String inicio, String fin, MonedaDeSalida salida) {
        return sucursales(ventaRepository.totalPorSucursalEnMoneda(
                salida.getMonedaId(), stringToDate(inicio), finDeRango(fin), false, SIN_FILTRO, false, SIN_FILTRO), salida);
    }

    public List<VentaPorCiudad> porCiudad(String inicio, String fin, MonedaDeSalida salida) {
        List<Object[]> filas = ventaRepository.totalPorCiudadEnMoneda(
                salida.getMonedaId(), stringToDate(inicio), finDeRango(fin), false, SIN_FILTRO, false, SIN_FILTRO);
        exigirCotizaciones(filas, 4, salida);
        return filas.stream().map(f -> {
            VentaPorCiudad v = new VentaPorCiudad();
            v.setCiudadId(entero(f[0]));
            v.setNombre(f[1] != null ? texto(f[1]) : "Sin Ciudad");
            v.setTotal(salida.redondear(decimal(f[2])));
            v.setCantidadVentas(decimal(f[3]));
            return v;
        }).collect(Collectors.toList());
    }

    public List<VentaPorSucursal> deliveryPorSucursal(String inicio, String fin, MonedaDeSalida salida) {
        return sucursales(deliveryRepository.totalDeliveryPorSucursalEnMoneda(
                salida.getMonedaId(), stringToDate(inicio), finDeRango(fin)), salida);
    }

    /** Filas [sucursalId, nombre, total, cantidad, sin cotización]. */
    private static List<VentaPorSucursal> sucursales(List<Object[]> filas, MonedaDeSalida salida) {
        exigirCotizaciones(filas, 4, salida);
        return filas.stream().map(f -> {
            VentaPorSucursal v = new VentaPorSucursal();
            v.setSucId(entero(f[0]));
            v.setNombre(texto(f[1]));
            v.setTotal(salida.redondear(decimal(f[2])));
            v.setCantidadVentas(decimal(f[3]));
            return v;
        }).collect(Collectors.toList());
    }

    /** {@code sucId} null = todas las sucursales; {@code usuarioIds} vacía = todos. */
    public List<VentaPorFuncionario> porFuncionario(String inicio, String fin, Long sucId, List<Long> usuarioIds,
                                                    MonedaDeSalida salida) {
        boolean filtrarUsuario = usuarioIds != null && !usuarioIds.isEmpty();
        List<Object[]> filas = ventaRepository.totalPorFuncionarioEnMoneda(
                salida.getMonedaId(), stringToDate(inicio), stringToDate(fin),
                sucId != null, sucursales(sucId), filtrarUsuario, filtrarUsuario ? usuarioIds : SIN_FILTRO);
        exigirCotizaciones(filas, 5, salida);
        return filas.stream().limit(MAX_FUNCIONARIOS).map(f -> {
            VentaPorFuncionario v = new VentaPorFuncionario();
            v.setId(entero(f[0]));
            v.setFuncionario(texto(f[1]));
            v.setTotal(salida.redondear(decimal(f[2])));
            v.setCantidad(entero(f[3]));
            v.setSucursales(texto(f[4]));
            return v;
        }).collect(Collectors.toList());
    }

    /** {@code fecha} yyyy-MM-dd: el gráfico por hora es siempre de un día. */
    public List<VentaPorHora> porHora(String fecha, Long sucId, MonedaDeSalida salida) {
        LocalDate dia = LocalDate.parse(fecha);
        List<Object[]> filas = ventaRepository.totalPorHoraEnMoneda(
                salida.getMonedaId(), dia.atStartOfDay(), dia.atTime(LocalTime.MAX),
                sucId != null, sucursales(sucId), false, SIN_FILTRO);
        exigirCotizaciones(filas, 3, salida);
        return filas.stream().map(f -> {
            VentaPorHora v = new VentaPorHora();
            v.setHora(((Number) f[0]).intValue());
            v.setTotal(salida.redondear(decimal(f[1])));
            v.setCantidad(entero(f[2]));
            return v;
        }).collect(Collectors.toList());
    }

    /** Los ingresos del gráfico Ingresos vs Gastos: lo cobrado en cada mes del año. {@code sucId} null = todas. */
    public List<VentaPorMes> ingresosPorMes(Integer anio, Long sucId, MonedaDeSalida salida) {
        List<Object[]> filas = ventaRepository.ventasPorMesEnMoneda(
                salida.getMonedaId(), LocalDateTime.of(anio, 1, 1, 0, 0), LocalDateTime.of(anio, 12, 31, 23, 59, 59),
                sucId != null, sucId != null ? sucId : -1L);
        exigirCotizaciones(filas, 6, salida);
        return filas.stream().map(f -> {
            VentaPorMes v = new VentaPorMes();
            v.setMes(((Number) f[0]).intValue());
            v.setTotal(salida.redondear(decimal(f[1])));
            v.setCantidad(entero(f[2]));
            v.setEfvo(salida.redondear(decimal(f[3])));
            v.setTarjeta(salida.redondear(decimal(f[4])));
            v.setOtros(salida.redondear(decimal(f[5])));
            return v;
        }).collect(Collectors.toList());
    }

    private static void exigirCotizaciones(List<Object[]> filas, int columna, MonedaDeSalida salida) {
        salida.exigirCotizaciones(filas.stream().mapToLong(f -> ((Number) f[columna]).longValue()).sum());
    }

    private static LocalDateTime finDeRango(String fin) {
        return ajustarFinRangoGrafico(fin, stringToDate(fin));
    }

    private static List<Long> sucursales(Long sucId) {
        return sucId != null ? Collections.singletonList(sucId) : SIN_FILTRO;
    }

    private static Long entero(Object o) {
        return o != null ? ((Number) o).longValue() : null;
    }

    private static double decimal(Object o) {
        return o != null ? ((Number) o).doubleValue() : 0.0;
    }

    private static String texto(Object o) {
        return o != null ? o.toString() : "";
    }
}
