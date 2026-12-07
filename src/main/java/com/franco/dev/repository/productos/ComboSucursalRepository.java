package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.ComboSucursal;
import com.franco.dev.repository.HelperRepository;

import java.util.List;

public interface ComboSucursalRepository extends HelperRepository<ComboSucursal, Long> {

    default Class<ComboSucursal> getEntityClass() {
        return ComboSucursal.class;
    }

    List<ComboSucursal> findByComboIdOrderById(Long id);
}
