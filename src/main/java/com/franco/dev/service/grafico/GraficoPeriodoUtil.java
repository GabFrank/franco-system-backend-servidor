package com.franco.dev.service.grafico;

import com.franco.dev.domain.grafico.DesgloseAnhoGrafico;
import com.franco.dev.domain.grafico.DesglosePeriodoGrafico;
import com.franco.dev.graphql.grafico.input.PeriodoGraficoInput;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public final class GraficoPeriodoUtil {

    private GraficoPeriodoUtil() {
    }

    public static List<Long> normalizarSucIds(List<Long> sucIds) {
        if (sucIds == null || sucIds.isEmpty()) {
            return Collections.singletonList(null);
        }
        List<Long> ids = sucIds.stream()
                .filter(id -> id != null && id > 0)
                .distinct()
                .collect(Collectors.toList());
        return ids.isEmpty() ? Collections.singletonList(null) : ids;
    }

    /**
     * Igual que {@link #normalizarSucIds(List)} pero acepta la <b>sucursal 0</b> (SERVIDOR) como
     * una sucursal mas.
     *
     * <p>En casi todo el sistema {@code sucursalId <= 0} es el centinela de "todas las sucursales"
     * ({@code VentaItemService}, {@code CobroDetalleService}, etc.), asi que dejar pasar el 0 ahi
     * convertiria un filtro en un total. Pero los gastos pagados desde la caja mayor viven
     * literalmente en la sucursal 0, y sin esto no se podrian mirar solos. Usar unicamente en los
     * reportes de gastos.</p>
     */
    public static List<Long> normalizarSucIdsConServidor(List<Long> sucIds) {
        if (sucIds == null || sucIds.isEmpty()) {
            return Collections.singletonList(null);
        }
        List<Long> ids = sucIds.stream()
                .filter(id -> id != null && id >= 0)
                .distinct()
                .collect(Collectors.toList());
        return ids.isEmpty() ? Collections.singletonList(null) : ids;
    }

    public static List<Long> normalizarUsuarioIds(List<Long> usuarioIds) {
        if (usuarioIds == null || usuarioIds.isEmpty()) {
            return Collections.emptyList();
        }
        return usuarioIds.stream()
                .filter(id -> id != null && id > 0)
                .distinct()
                .collect(Collectors.toList());
    }

    public static Integer extraerAnho(String inicio) {
        if (inicio == null || inicio.length() < 4) {
            return null;
        }
        String prefijo = inicio.substring(0, 4);
        if (!prefijo.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return Integer.parseInt(prefijo);
    }

    public static void agregarDesgloseAnho(
            List<DesgloseAnhoGrafico> desgloseAnhos,
            Integer anio,
            double total,
            Double cantidad) {
        if (anio == null || desgloseAnhos == null) {
            return;
        }
        DesgloseAnhoGrafico slice = desgloseAnhos.stream()
                .filter(d -> anio.equals(d.getAnio()))
                .findFirst()
                .orElseGet(() -> {
                    DesgloseAnhoGrafico d = new DesgloseAnhoGrafico();
                    d.setAnio(anio);
                    d.setTotal(0.0);
                    d.setCantidad(0.0);
                    desgloseAnhos.add(d);
                    return d;
                });
        slice.setTotal(slice.getTotal() + total);
        if (cantidad != null) {
            slice.setCantidad((slice.getCantidad() != null ? slice.getCantidad() : 0.0) + cantidad);
        }
    }

    public static void agregarDesglose(
            List<DesglosePeriodoGrafico> desglose,
            String etiqueta,
            double total,
            Double cantidad) {
        if (etiqueta == null) {
            return;
        }
        DesglosePeriodoGrafico slice = desglose.stream()
                .filter(d -> etiqueta.equals(d.getEtiqueta()))
                .findFirst()
                .orElseGet(() -> {
                    DesglosePeriodoGrafico d = new DesglosePeriodoGrafico();
                    d.setEtiqueta(etiqueta);
                    d.setTotal(0.0);
                    d.setCantidad(0.0);
                    desglose.add(d);
                    return d;
                });
        slice.setTotal(slice.getTotal() + total);
        if (cantidad != null) {
            slice.setCantidad((slice.getCantidad() != null ? slice.getCantidad() : 0.0) + cantidad);
        }
    }

    public static void fusionarSucursalesTexto(StringBuilder destino, String origen) {
        if (origen == null || origen.isBlank()) {
            return;
        }
        Set<String> nombres = new LinkedHashSet<>();
        if (destino.length() > 0) {
            for (String parte : destino.toString().split(",\\s*")) {
                if (!parte.isBlank()) {
                    nombres.add(parte.trim());
                }
            }
        }
        for (String parte : origen.split(",\\s*")) {
            if (!parte.isBlank()) {
                nombres.add(parte.trim());
            }
        }
        destino.setLength(0);
        destino.append(String.join(", ", nombres));
    }

    /**
     * Quita los períodos con el mismo inicio y fin (se queda con el primero). Consultar dos veces
     * el mismo rango duplica los totales y los atribuye a un solo año.
     */
    public static List<PeriodoGraficoInput> sinPeriodosRepetidos(List<PeriodoGraficoInput> periodos) {
        if (periodos == null || periodos.size() < 2) {
            return periodos;
        }
        Set<String> vistos = new LinkedHashSet<>();
        List<PeriodoGraficoInput> unicos = new ArrayList<>();
        for (PeriodoGraficoInput periodo : periodos) {
            if (periodo == null) {
                continue;
            }
            if (vistos.add(periodo.getInicio() + "|" + periodo.getFin())) {
                unicos.add(periodo);
            }
        }
        return unicos;
    }

    public static boolean esMultiPeriodo(List<PeriodoGraficoInput> periodos) {
        return periodos != null && periodos.size() > 1;
    }
}
