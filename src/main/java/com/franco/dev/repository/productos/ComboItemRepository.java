package com.franco.dev.repository.productos;

import com.franco.dev.domain.productos.ComboItem;
import com.franco.dev.repository.HelperRepository;

import java.util.List;

public interface ComboItemRepository extends HelperRepository<ComboItem, Long> {

    default Class<ComboItem> getEntityClass() {
        return ComboItem.class;
    }

    List<ComboItem> findByComboIdOrderById(Long id);
}
