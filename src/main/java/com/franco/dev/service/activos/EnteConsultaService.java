package com.franco.dev.service.activos;

import com.franco.dev.config.multitenant.CustomPageImpl;
import com.franco.dev.domain.activos.Ente;
import com.franco.dev.domain.activos.EnteSucursal;
import com.franco.dev.domain.activos.Inmueble;
import com.franco.dev.domain.activos.Mueble;
import com.franco.dev.domain.activos.Vehiculo;
import com.franco.dev.domain.activos.enums.TipoEnte;
import com.franco.dev.domain.equipos.Equipo;
import com.franco.dev.domain.financiero.EnteCuota;
import com.franco.dev.domain.financiero.EnteFinanciero;
import com.franco.dev.domain.personas.Proveedor;
import com.franco.dev.graphql.activos.dto.EnteDashboardSummary;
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
import com.franco.dev.service.financiero.ResumenFinancieroEnte;
import com.franco.dev.service.financiero.dto.EnteFinancialSummaryDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Vista de los entes para pantalla: cada Ente con sus campos de resumen financiero (descripcion,
 * montos, cuotas, proveedor) y sus sucursales.
 *
 * Estaba dentro de {@link EnteService}; se separo para cortar un ciclo de beans (issue #651).
 *
 * El resumen se arma para una lista entera de entes con un numero fijo de consultas: una por cada cosa
 * que lee (financieros, cada tipo de bien, cuotas pendientes, proveedores y sucursales), no por ente
 * (issue #652). La cuenta es la de {@link ResumenFinancieroEnte}, la misma de
 * PreGastoService.getFinancialSummary. Los filtros por situacion de pago y estado de cuota siguen en
 * memoria: el estado de cuota depende del dia de hoy y de esa cuenta, y llevarlos al SQL la duplicaba.
 */
@Service
public class EnteConsultaService {

    private final EnteRepository repository;
    private final EnteFinancieroRepository enteFinancieroRepository;
    private final EnteCuotaRepository enteCuotaRepository;
    private final MuebleRepository muebleRepository;
    private final InmuebleRepository inmuebleRepository;
    private final VehiculoRepository vehiculoRepository;
    private final EquipoRepository equipoRepository;
    private final ProveedorRepository proveedorRepository;
    private final EnteSucursalRepository enteSucursalRepository;

    public EnteConsultaService(EnteRepository repository, EnteFinancieroRepository enteFinancieroRepository,
            EnteCuotaRepository enteCuotaRepository, MuebleRepository muebleRepository,
            InmuebleRepository inmuebleRepository, VehiculoRepository vehiculoRepository,
            EquipoRepository equipoRepository, ProveedorRepository proveedorRepository,
            EnteSucursalRepository enteSucursalRepository) {
        this.repository = repository;
        this.enteFinancieroRepository = enteFinancieroRepository;
        this.enteCuotaRepository = enteCuotaRepository;
        this.muebleRepository = muebleRepository;
        this.inmuebleRepository = inmuebleRepository;
        this.vehiculoRepository = vehiculoRepository;
        this.equipoRepository = equipoRepository;
        this.proveedorRepository = proveedorRepository;
        this.enteSucursalRepository = enteSucursalRepository;
    }

    public Page<Ente> findAllWithFilters(String texto, Long sucursalId, int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        String formattedText = (texto != null && !texto.trim().isEmpty()) ? "%" + texto.trim().toLowerCase() + "%" : null;
        Page<Ente> res = repository.findAllWithFilters(formattedText, sucursalId, pageable);
        populateTransientFields(res.getContent());
        return res;
    }

    public EnteSearchResponse searchWithSummary(String texto, Long sucursalId, TipoEnte tipoEnte, String situacionPago,
            String estadoCuota, int page, int size) {
        // Obtenemos todos los candidatos básicos de la DB (filtramos por texto,
        // sucursal y tipo si se provee)
        // Usamos una lista completa para poder calcular el resumen total
        String formattedText = (texto != null && !texto.trim().isEmpty()) ? "%" + texto.trim().toLowerCase() + "%" : null;
        List<Ente> allCandidates = repository.findAllWithFiltersList(formattedText, sucursalId);
        populateTransientFields(allCandidates);

        // Filtramos en Java: situacion de pago y estado de cuota salen del resumen
        List<Ente> filtered = allCandidates.stream()
                .filter(e -> tipoEnte == null || e.getTipoEnte() == tipoEnte)
                .filter(e -> situacionPago == null || situacionPago.isEmpty()
                        || (e.getSituacionPago() != null && e.getSituacionPago().equalsIgnoreCase(situacionPago)))
                .filter(e -> estadoCuota == null || estadoCuota.isEmpty()
                        || (e.getEstadoCuota() != null && e.getEstadoCuota().equalsIgnoreCase(estadoCuota)))
                .collect(Collectors.toList());

        // Calculamos el resumen sobre el set filtrado completo
        EnteDashboardSummary summary = calcularResumen(filtered);

        // Pagínación manual sobre la lista filtrada
        int start = Math.min(page * size, filtered.size());
        int end = Math.min((page + 1) * size, filtered.size());
        List<Ente> pagedList = filtered.subList(start, end);

        Pageable pageable = PageRequest.of(page, size);
        return new EnteSearchResponse(
                new CustomPageImpl<>(pagedList, pageable, (long) filtered.size(), null),
                summary);
    }

    private EnteDashboardSummary calcularResumen(List<Ente> rows) {
        EnteDashboardSummary summary = new EnteDashboardSummary();
        summary.setTotalBienes(rows.size());
        summary.setPagados(0);
        summary.setEnPago(0);
        summary.setCuotasFaltantes(0);
        summary.setTotalGastado(0.0);
        summary.setTotalComprometido(0.0);
        summary.setTotalPendiente(0.0);

        Map<String, Integer> monedaCounts = new HashMap<>();

        for (Ente row : rows) {
            boolean pagado = "PAGADO".equalsIgnoreCase(row.getSituacionPago())
                    || (row.getMontoPendiente() != null && row.getMontoPendiente() <= 0);
            if (pagado)
                summary.setPagados(summary.getPagados() + 1);
            else
                summary.setEnPago(summary.getEnPago() + 1);

            if (row.getCuotasFaltantes() != null)
                summary.setCuotasFaltantes(summary.getCuotasFaltantes() + row.getCuotasFaltantes());
            if (row.getMontoYaPagado() != null)
                summary.setTotalGastado(summary.getTotalGastado() + row.getMontoYaPagado());
            if (row.getMontoTotal() != null)
                summary.setTotalComprometido(summary.getTotalComprometido() + row.getMontoTotal());
            if (row.getMontoPendiente() != null)
                summary.setTotalPendiente(summary.getTotalPendiente() + row.getMontoPendiente());

            String mon = row.getMonedaSimbolo() != null ? row.getMonedaSimbolo() : "Gs.";
            monedaCounts.put(mon, monedaCounts.getOrDefault(mon, 0) + 1);
        }

        String monedaP = monedaCounts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("Gs.");
        summary.setMonedaPrincipal(monedaP);

        return summary;
    }

    /** Un Ente con su resumen. Para varios, {@link #populateTransientFields(Collection)}: lee todo de una vez. */
    public Ente populateTransientFields(Ente ente) {
        if (ente == null)
            return null;
        populateTransientFields(Collections.singletonList(ente));
        return ente;
    }

    /**
     * Completa el resumen de todos los entes con un numero fijo de consultas, sin importar cuantos sean.
     * Acepta repetidos (el mismo ente en dos asignaciones) y nulls.
     */
    public void populateTransientFields(Collection<Ente> entes) {
        if (entes == null || entes.isEmpty())
            return;
        List<Ente> lista = entes.stream().filter(e -> e != null && e.getId() != null).collect(Collectors.toList());
        if (lista.isEmpty())
            return;
        Set<Long> enteIds = lista.stream().map(Ente::getId).collect(Collectors.toCollection(LinkedHashSet::new));

        Map<Long, EnteFinanciero> financieroPorEnte = new HashMap<>();
        for (EnteFinanciero f : enteFinancieroRepository.findParaResumen(enteIds)) {
            financieroPorEnte.putIfAbsent(f.getEnte().getId(), f);
        }

        Map<Long, Mueble> muebles = porId(referencias(lista, TipoEnte.MUEBLE), muebleRepository::findParaResumen, Mueble::getId);
        Map<Long, Inmueble> inmuebles = porId(referencias(lista, TipoEnte.INMUEBLE), inmuebleRepository::findParaResumen, Inmueble::getId);
        Map<Long, Vehiculo> vehiculos = porId(referencias(lista, TipoEnte.VEHICULO), vehiculoRepository::findParaResumen, Vehiculo::getId);
        Map<Long, Equipo> equipos = porId(referencias(lista, TipoEnte.EQUIPO), equipoRepository::findParaResumen, Equipo::getId);

        Map<Long, List<EnteCuota>> cuotasPorFinanciero = new HashMap<>();
        if (!financieroPorEnte.isEmpty()) {
            Set<Long> financieroIds = financieroPorEnte.values().stream().map(EnteFinanciero::getId)
                    .collect(Collectors.toSet());
            for (EnteCuota c : enteCuotaRepository.findPendientesParaResumen(financieroIds)) {
                cuotasPorFinanciero.computeIfAbsent(c.getEnteFinanciero().getId(), k -> new ArrayList<>()).add(c);
            }
        }

        // Proveedor por persona: el del financiero y el del alquiler de un inmueble, cuando hacen falta.
        Set<Long> personaIds = new LinkedHashSet<>();
        financieroPorEnte.values().stream().map(EnteFinanciero::getProveedor).filter(Objects::nonNull)
                .forEach(p -> personaIds.add(p.getId()));
        inmuebles.values().stream().map(Inmueble::getAlquilerProveedor).filter(Objects::nonNull)
                .forEach(p -> personaIds.add(p.getId()));
        Map<Long, Proveedor> proveedorPorPersona = new HashMap<>();
        if (!personaIds.isEmpty()) {
            for (Proveedor p : proveedorRepository.findParaResumenByPersonaIds(personaIds)) {
                proveedorPorPersona.putIfAbsent(p.getPersona().getId(), p);
            }
        }

        Map<Long, List<EnteSucursal>> asignacionesPorEnte = new HashMap<>();
        for (EnteSucursal a : enteSucursalRepository.findParaResumen(enteIds)) {
            asignacionesPorEnte.computeIfAbsent(a.getEnte().getId(), k -> new ArrayList<>()).add(a);
        }

        for (Ente ente : lista) {
            ResumenFinancieroEnte.Datos d = new ResumenFinancieroEnte.Datos();
            d.enteId = ente.getId();
            d.tipoEnte = ente.getTipoEnte();
            d.referenciaId = ente.getReferenciaId();
            d.financiero = financieroPorEnte.get(ente.getId());
            if (d.tipoEnte != null && d.referenciaId != null) {
                d.mueble = d.tipoEnte == TipoEnte.MUEBLE ? muebles.get(d.referenciaId) : null;
                d.inmueble = d.tipoEnte == TipoEnte.INMUEBLE ? inmuebles.get(d.referenciaId) : null;
                d.vehiculo = d.tipoEnte == TipoEnte.VEHICULO ? vehiculos.get(d.referenciaId) : null;
                d.equipo = d.tipoEnte == TipoEnte.EQUIPO ? equipos.get(d.referenciaId) : null;
                d.equipoFinanciero = d.equipo != null ? d.equipo.getFinanciero() : null;
            }
            if (d.financiero != null) {
                d.cuotasPendientes = cuotasPorFinanciero.getOrDefault(d.financiero.getId(), Collections.emptyList());
            }
            d.proveedorPorPersona = proveedorPorPersona::get;
            aplicarResumen(ente, ResumenFinancieroEnte.armar(d), asignacionesPorEnte.get(ente.getId()));
        }
    }

    private static Set<Long> referencias(List<Ente> entes, TipoEnte tipo) {
        return entes.stream().filter(e -> e.getTipoEnte() == tipo && e.getReferenciaId() != null)
                .map(Ente::getReferenciaId).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Una consulta por tipo de bien, y ninguna si no hay de ese tipo: un IN vacio no es SQL valido. */
    private static <T> Map<Long, T> porId(Set<Long> ids, Function<Collection<Long>, List<T>> buscar,
            Function<T, Long> id) {
        if (ids.isEmpty())
            return Collections.emptyMap();
        Map<Long, T> res = new LinkedHashMap<>();
        for (T t : buscar.apply(ids)) {
            res.putIfAbsent(id.apply(t), t);
        }
        return res;
    }

    private static void aplicarResumen(Ente ente, EnteFinancialSummaryDTO summary, List<EnteSucursal> asignaciones) {
        if (summary != null) {
            ente.setDescripcion(summary.getDescripcion());
            ente.setMontoTotal(summary.getMontoTotal() != null ? summary.getMontoTotal().doubleValue() : null);
            ente.setMontoYaPagado(summary.getMontoYaPagado() != null ? summary.getMontoYaPagado().doubleValue() : null);
            ente.setMontoPendiente(
                    summary.getMontoPendiente() != null ? summary.getMontoPendiente().doubleValue() : null);
            ente.setCuotasTotales(summary.getCuotasTotales());
            ente.setCuotasPagadas(summary.getCuotasPagadas());
            ente.setCuotasFaltantes(summary.getCuotasFaltantes());
            ente.setDiaVencimiento(summary.getDiaVencimiento());
            ente.setDiasParaVencer(summary.getDiasParaVencer());
            ente.setEstadoCuota(summary.getEstadoCuota());
            ente.setSituacionPago(summary.getSituacionPago());
            ente.setMonedaSimbolo(summary.getMonedaSimbolo());
            ente.setProveedorNombre(summary.getProveedorNombre());
        }
        if (asignaciones != null && !asignaciones.isEmpty()) {
            ente.setSucursalesConcatenadas(asignaciones.stream()
                    .map(a -> a.getSucursal().getNombre())
                    .collect(Collectors.joining(", ")));
            ente.setSucursalIds(asignaciones.stream()
                    .map(a -> a.getSucursal().getId())
                    .collect(Collectors.toList()));
        } else {
            ente.setSucursalesConcatenadas("Sin sucursal");
        }
    }
}
