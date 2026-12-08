package com.franco.dev.service.restaurant;

import com.franco.dev.domain.productos.Producto;
import com.franco.dev.domain.restaurant.PedidoItemRes;
import com.franco.dev.domain.restaurant.PedidoRes;
import com.franco.dev.repository.restaurant.PedidoItemResRepository;
import com.franco.dev.repository.restaurant.PedidoResRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.productos.IngredienteService;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@AllArgsConstructor
public class PedidoItemResService extends CrudService<PedidoItemRes, PedidoItemResRepository, Long> {

    @Autowired
    private final PedidoItemResRepository repository;
//    private final PersonaPublisher personaPublisher;

    @Autowired
    private final PedidoItemIngredienteResService pedidoItemIngredienteResService;



    @Override
    public PedidoItemResRepository getRepository() {
        return repository;
    }

    @Override
    public PedidoItemRes save(PedidoItemRes entity) {
        PedidoItemRes p = super.save(entity);
        return p;
    }

    public List<PedidoItemRes> findByPedidoResId(Long id){ return repository.findByPedidoResId(id);}

}
