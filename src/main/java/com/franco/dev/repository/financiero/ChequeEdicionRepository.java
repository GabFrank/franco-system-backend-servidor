package com.franco.dev.repository.financiero;

import com.franco.dev.domain.financiero.ChequeEdicion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChequeEdicionRepository extends JpaRepository<ChequeEdicion, Long> {

    /** El historial de un cheque, lo más nuevo primero. */
    List<ChequeEdicion> findByChequeIdOrderByIdDesc(Long chequeId);
}
