package com.franco.dev.repository.financiero;

import com.franco.dev.domain.financiero.ConteoCajaVirtual;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ConteoCajaVirtualRepository extends JpaRepository<ConteoCajaVirtual, Long> {

    @EntityGraph(attributePaths = {"moneda", "usuario", "movimiento"})
    Page<ConteoCajaVirtual> findByCajaVirtualIdAndMonedaIdOrderByIdDesc(Long cajaVirtualId, Long monedaId, Pageable pageable);
}
