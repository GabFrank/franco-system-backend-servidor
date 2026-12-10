package com.franco.dev.service.productos;

import com.franco.dev.domain.productos.ComboItem;
import com.franco.dev.repository.productos.ComboItemRepository;
import com.franco.dev.service.CrudService;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@AllArgsConstructor
public class ComboItemService extends CrudService<ComboItem, ComboItemRepository, Long> {

    private final ComboItemRepository repository;

    @Override
    public ComboItemRepository getRepository() {
        return repository;
    }

    public List<ComboItem> findByCombo(Long id) {
        return repository.findByComboIdOrderById(id);
    }
}
