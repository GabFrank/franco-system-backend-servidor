package com.franco.dev.service.productos;

import com.franco.dev.domain.operaciones.dto.LucroPorProductosDto;
import com.franco.dev.repository.productos.ProductoRepository;
import com.franco.dev.service.financiero.MonedaDeSalida;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

/**
 * Reporte de lucro por producto (#611).
 *
 * <p>El cálculo es una sola consulta para todas las sucursales pedidas. La lista paginada, además,
 * guarda el resultado unos minutos: el desktop pide cada página por separado y, sin caché, cada
 * cambio de página recalculaba el período entero para devolver 20 filas.
 */
@Service
public class LucroPorProductoService {

    /** Cuánto vale un resultado guardado. Pasado ese tiempo, la página siguiente recalcula. */
    static final Duration VIGENCIA = Duration.ofMinutes(3);

    /** Combinaciones de filtros guardadas a la vez; cada una pesa del orden de 1 MB. */
    static final int MAXIMO_GUARDADOS = 10;

    /** Relleno para un {@code IN} que no filtra: Hibernate no acepta listas vacías. */
    private static final List<Long> SIN_FILTRO = Collections.singletonList(-1L);

    private final ProductoRepository repository;
    private final Clock reloj;

    /** Orden de inserción: al pasar el máximo se descarta el más viejo. */
    private final LinkedHashMap<List<Object>, Guardado> guardados = new LinkedHashMap<>();

    @Autowired
    public LucroPorProductoService(ProductoRepository repository) {
        this(repository, Clock.systemUTC());
    }

    LucroPorProductoService(ProductoRepository repository, Clock reloj) {
        this.repository = repository;
        this.reloj = reloj;
    }

    /**
     * Lucro por producto, ordenado por total de venta de mayor a menor. Siempre recalcula.
     *
     * <p>Una lista de sucursales nula, vacía o que solo trae {@code null} (lo que manda «Todas» en el
     * desktop) no filtra por sucursal.
     */
    public List<LucroPorProductosDto> calcular(String inicio, String fin, List<Long> sucursalIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId) {
        return calcular(inicio, fin, sucursalIdList, usuarioIdList, productoIdList, subfamiliaId, familiaId, null);
    }

    /**
     * Igual, en {@code salida} (#745). {@code null} = la moneda de la empresa: la consulta de siempre.
     * En otra moneda cada venta se convierte con su cotización y el costo es el real en esa moneda
     * (ver {@link com.franco.dev.repository.operaciones.LucroEnMonedaSql}).
     */
    public List<LucroPorProductosDto> calcular(String inicio, String fin, List<Long> sucursalIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId,
            MonedaDeSalida salida) {
        List<Long> sucursales = sinNulos(sucursalIdList);
        List<Long> usuarios = sinNulos(usuarioIdList);
        List<Long> productos = sinNulos(productoIdList);

        List<LucroPorProductosDto> result;
        if (salida == null) {
            result = new ArrayList<>(repository.findLucroPorProducto(
                    sucursales.isEmpty() ? SIN_FILTRO : sucursales,
                    stringToDate(inicio), stringToDate(fin),
                    usuarios.isEmpty() ? SIN_FILTRO : usuarios,
                    productos.isEmpty() ? SIN_FILTRO : productos,
                    subfamiliaId, familiaId,
                    !sucursales.isEmpty(), !usuarios.isEmpty(), !productos.isEmpty()));
        } else {
            List<Object[]> filas = repository.findLucroPorProductoEnMoneda(
                    salida.getMonedaId(), salida.getCosteoDesde(), salida.getPartida(),
                    sucursales.isEmpty() ? SIN_FILTRO : sucursales,
                    stringToDate(inicio), stringToDate(fin),
                    usuarios.isEmpty() ? SIN_FILTRO : usuarios,
                    productos.isEmpty() ? SIN_FILTRO : productos,
                    subfamiliaId, familiaId,
                    !sucursales.isEmpty(), !usuarios.isEmpty(), !productos.isEmpty());
            result = desdeFilasEnMoneda(filas, salida);
        }

        int decimales = salida != null ? salida.getDecimales() : 0;
        result.forEach(dto -> calcularDerivados(dto, decimales));
        result.sort((a, b) -> b.getTotalVenta().compareTo(a.getTotalVenta()));
        return result;
    }

    /**
     * Filas de {@link ProductoRepository#findLucroPorProductoEnMoneda}: producto_id, descripcion,
     * costo_total, cantidad, total_venta, total_descuento, total_aumento, sin_cotizacion. Corta si
     * alguna venta quedó sin cotización.
     */
    static List<LucroPorProductosDto> desdeFilasEnMoneda(List<Object[]> filas, MonedaDeSalida salida) {
        List<LucroPorProductosDto> result = new ArrayList<>();
        long sinCotizacion = 0;
        for (Object[] f : filas) {
            sinCotizacion = Math.max(sinCotizacion, entero(f[7]));
            result.add(new LucroPorProductosDto(entero(f[0]), f[1] != null ? f[1].toString() : "",
                    numero(f[2]), numero(f[3]), numero(f[4]), 0.0, 0.0, 0.0, 0.0, numero(f[5]), numero(f[6])));
        }
        // Una venta sin cotización aparece en cada producto que vendió: el máximo es una cota baja
        // del total, alcanza para avisar y no inventa un número mayor al real.
        salida.exigirCotizaciones(sinCotizacion);
        return result;
    }

    static double numero(Object o) {
        return o != null ? ((Number) o).doubleValue() : 0.0;
    }

    static long entero(Object o) {
        return o != null ? ((Number) o).longValue() : 0L;
    }

    /**
     * Igual que {@link #calcular}, pero reutiliza un resultado de hace menos de {@link #VIGENCIA} con
     * los mismos filtros. Con {@code refrescar} recalcula siempre y reemplaza lo guardado: es el caso
     * de la primera página, que el desktop pide al tocar «Filtrar».
     *
     * <p>La lista devuelta es de solo lectura y la comparten los pedidos con los mismos filtros.
     */
    public List<LucroPorProductosDto> calcularConCache(String inicio, String fin, List<Long> sucursalIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId,
            boolean refrescar) {
        return calcularConCache(inicio, fin, sucursalIdList, usuarioIdList, productoIdList, subfamiliaId, familiaId,
                null, refrescar);
    }

    /** Con moneda de salida: la moneda es parte de la clave de lo guardado. */
    public List<LucroPorProductosDto> calcularConCache(String inicio, String fin, List<Long> sucursalIdList,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId,
            MonedaDeSalida salida, boolean refrescar) {
        List<Object> clave = Arrays.asList(inicio, fin, ordenados(sucursalIdList), ordenados(usuarioIdList),
                ordenados(productoIdList), subfamiliaId, familiaId, salida != null ? salida.getMonedaId() : null);
        return obtener(clave, refrescar, () -> calcular(inicio, fin, sucursalIdList, usuarioIdList,
                productoIdList, subfamiliaId, familiaId, salida));
    }

    /**
     * El cálculo corre fuera del lock: tarda segundos y no debe frenar otros pedidos. Si dos pedidos
     * iguales llegan juntos, los dos calculan y queda el último.
     */
    List<LucroPorProductosDto> obtener(List<Object> clave, boolean refrescar,
            Supplier<List<LucroPorProductosDto>> calculo) {
        if (!refrescar) {
            synchronized (guardados) {
                Guardado g = guardados.get(clave);
                if (g != null && reloj.instant().isBefore(g.venceEn)) {
                    return g.lista;
                }
            }
        }
        List<LucroPorProductosDto> lista = Collections.unmodifiableList(calculo.get());
        synchronized (guardados) {
            Instant ahora = reloj.instant();
            guardados.values().removeIf(g -> !ahora.isBefore(g.venceEn));
            guardados.remove(clave);
            guardados.put(clave, new Guardado(lista, ahora.plus(VIGENCIA)));
            Iterator<List<Object>> masViejo = guardados.keySet().iterator();
            while (guardados.size() > MAXIMO_GUARDADOS) {
                masViejo.next();
                masViejo.remove();
            }
        }
        return lista;
    }

    int cantidadGuardados() {
        synchronized (guardados) {
            return guardados.size();
        }
    }

    /** Costo unitario, venta media, lucro, margen y porcentaje a partir de las sumas de la consulta. */
    static void calcularDerivados(LucroPorProductosDto dto) {
        calcularDerivados(dto, 0);
    }

    /**
     * Lo mismo, redondeando los montos a {@code decimales}: 0 en Gs (el {@code Math.round} de siempre),
     * los de la moneda en otra (#745).
     */
    static void calcularDerivados(LucroPorProductosDto dto, int decimales) {
        if (dto.getCantidad() == null || dto.getCantidad() <= 0) {
            dto.setCostoUnitario(0.0);
            dto.setVentaMedia(0.0);
            dto.setLucro(0.0);
            dto.setMargen(0.0);
            dto.setPercent(0.0);
            return;
        }
        dto.setCostoUnitario(dto.getCostoTotal() / dto.getCantidad());
        dto.setVentaMedia(dto.getTotalVenta() > 0 ? dto.getTotalVenta() / dto.getCantidad() : 0.0);

        if (dto.getTotalDescuento() != null) {
            dto.setTotalDescuento(MonedaDeSalida.redondear(dto.getTotalDescuento(), decimales));
        }
        if (dto.getTotalAumento() != null) {
            dto.setTotalAumento(MonedaDeSalida.redondear(dto.getTotalAumento(), decimales));
        }

        // Lucro = total venta - costo total - descuento + aumento.
        dto.setLucro(MonedaDeSalida.redondear(dto.getTotalVenta() - dto.getCostoTotal()
                - (dto.getTotalDescuento() != null ? dto.getTotalDescuento() : 0.0)
                + (dto.getTotalAumento() != null ? dto.getTotalAumento() : 0.0), decimales));

        // Margen: sobre el costo. Porcentaje: sobre la venta.
        dto.setMargen(dto.getCostoTotal() > 0 ? (dto.getLucro() / dto.getCostoTotal()) * 100 : 0.0);
        dto.setPercent(dto.getTotalVenta() > 0 ? (dto.getLucro() / dto.getTotalVenta()) * 100 : 0.0);
    }

    private static List<Long> sinNulos(List<Long> ids) {
        if (ids == null) {
            return Collections.emptyList();
        }
        return ids.stream().filter(Objects::nonNull).distinct().collect(Collectors.toList());
    }

    private static List<Long> ordenados(List<Long> ids) {
        List<Long> r = new ArrayList<>(sinNulos(ids));
        Collections.sort(r);
        return r;
    }

    private static final class Guardado {
        final List<LucroPorProductosDto> lista;
        final Instant venceEn;

        Guardado(List<LucroPorProductosDto> lista, Instant venceEn) {
            this.lista = lista;
            this.venceEn = venceEn;
        }
    }
}
