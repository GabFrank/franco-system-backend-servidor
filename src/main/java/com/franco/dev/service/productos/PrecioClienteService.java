package com.franco.dev.service.productos;

import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.PrecioCliente;
import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.repository.productos.PrecioClienteRepository;
import com.franco.dev.service.personas.ClienteService;
import graphql.GraphQLException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Reservar un precio para clientes y quitarlos (SPEC-PRECIO-RESERVADO-CLIENTE.md).
 * <p>
 * Un alta con varios clientes es todo o nada: se valida todo antes del primer save. Quitar deja la
 * fila inactiva (nunca DELETE); volver a reservar el mismo cliente reactiva esa fila, porque
 * (precio_id, cliente_id) es UNIQUE.
 * <p>
 * {@link #snapshot()} alimenta los campos {@code reservado} / {@code clientesReservadosIds}: una foto
 * de 60 s que reservar y quitar invalidan, para no hacer una consulta por cada precio de una lista.
 */
@Service
public class PrecioClienteService {

    private static final ZoneOffset ZONA = ZoneOffset.ofHours(-3);
    private static final Duration VIGENCIA = Duration.ofSeconds(60);

    private final PrecioClienteRepository repository;
    private final PrecioPorSucursalService precioService;
    private final ClienteService clienteService;

    private volatile Map<Long, Set<Long>> foto;
    private volatile Instant leidaEn;

    public PrecioClienteService(PrecioClienteRepository repository, PrecioPorSucursalService precioService,
                                ClienteService clienteService) {
        this.repository = repository;
        this.precioService = precioService;
        this.clienteService = clienteService;
    }

    public List<PrecioCliente> clientesDePrecio(Long precioId) {
        return repository.findByPrecioPorSucursalIdAndActivoTrueOrderByIdAsc(precioId);
    }

    @Transactional
    public List<PrecioCliente> reservar(Long precioId, List<Long> clienteIds, Usuario autor) {
        // findById(null) de CrudService devuelve null, no Optional.empty()
        PrecioPorSucursal precio = precioId == null ? null : precioService.findById(precioId).orElse(null);
        if (precio == null) throw new GraphQLException("El precio " + precioId + " no existe.");
        if (Boolean.TRUE.equals(precio.getPrincipal())) {
            throw new GraphQLException("Un precio principal no se puede reservar: elegí otro precio como principal primero.");
        }
        // El schema declara [Int]: graphql-java entrega Integer aunque la firma diga Long (borrado de tipos).
        Set<Long> ids = new LinkedHashSet<>();
        if (clienteIds != null) {
            for (Object id : clienteIds) {
                if (id instanceof Number) ids.add(((Number) id).longValue());
            }
        }
        if (ids.isEmpty()) throw new GraphQLException("Elegí al menos un cliente.");
        if (ids.contains(0L)) throw new GraphQLException("El consumidor final no puede tener precios reservados.");

        List<Cliente> clientes = new ArrayList<>();
        for (Long id : ids) {
            Cliente c = clienteService.findById(id).orElse(null);
            if (c == null) throw new GraphQLException("Cliente no encontrado: " + id);
            clientes.add(c);
        }

        for (Cliente c : clientes) {
            PrecioCliente pc = repository.findByPrecioPorSucursalIdAndClienteId(precio.getId(), c.getId()).orElse(null);
            if (pc != null && Boolean.TRUE.equals(pc.getActivo())) continue;
            if (pc == null) {
                pc = new PrecioCliente();
                pc.setPrecioPorSucursal(precio);
                pc.setCliente(c);
            }
            pc.setActivo(true);
            pc.setUsuario(autor);
            pc.setCreadoEn(LocalDateTime.now(ZONA));
            repository.save(pc);
        }
        invalidar();
        return clientesDePrecio(precio.getId());
    }

    @Transactional
    public PrecioCliente quitar(Long id) {
        PrecioCliente pc = id == null ? null : repository.findById(id).orElse(null);
        if (pc == null) throw new GraphQLException("La reserva " + id + " no existe.");
        pc.setActivo(false);
        PrecioCliente r = repository.save(pc);
        invalidar();
        return r;
    }

    /** precio_id -> clientes habilitados, solo reservas activas. */
    public Map<Long, Set<Long>> snapshot() {
        Instant ahora = Instant.now();
        Map<Long, Set<Long>> actual = foto;
        if (actual != null && leidaEn != null && Duration.between(leidaEn, ahora).compareTo(VIGENCIA) <= 0) {
            return actual;
        }
        Map<Long, Set<Long>> nueva = new HashMap<>();
        for (PrecioCliente pc : repository.findByActivoTrue()) {
            if (pc.getPrecioPorSucursal() == null || pc.getCliente() == null) continue;
            nueva.computeIfAbsent(pc.getPrecioPorSucursal().getId(), k -> new TreeSet<>()).add(pc.getCliente().getId());
        }
        foto = Collections.unmodifiableMap(nueva);
        leidaEn = ahora;
        return foto;
    }

    private void invalidar() {
        foto = null;
        leidaEn = null;
    }
}
