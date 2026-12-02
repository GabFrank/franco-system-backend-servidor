package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.PrecioCliente;
import com.franco.dev.repository.HelperRepository;

import java.util.List;
import java.util.Optional;

public interface PrecioClienteRepository extends HelperRepository<PrecioCliente, Long> {

    default Class<PrecioCliente> getEntityClass() {
        return PrecioCliente.class;
    }

    List<PrecioCliente> findByPrecioPorSucursalIdAndActivoTrueOrderByIdAsc(Long precioId);

    boolean existsByPrecioPorSucursalIdAndActivoTrue(Long precioId);

    Optional<PrecioCliente> findByPrecioPorSucursalIdAndClienteId(Long precioId, Long clienteId);

    List<PrecioCliente> findByActivoTrue();
}
