package com.franco.dev.repository.financiero;

import com.franco.dev.domain.financiero.OperacionFinanciera;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import javax.persistence.LockModeType;
import java.util.Optional;

public interface OperacionFinancieraRepository extends JpaRepository<OperacionFinanciera, Long> {
    Page<OperacionFinanciera> findAllByOrderByCreadoEnDescIdDesc(Pageable pageable);

    /**
     * Las que tocan alguna de esas cajas, más las solo bancarias (sin caja en ninguna punta). Siempre por
     * {@code .id}: navegar a otro atributo de la caja mete un inner join y se perderían las bancarias.
     */
    @Query("select o from OperacionFinanciera o where o.cajaMayorOrigen.id in :cajaIds "
            + "or o.cajaMayorDestino.id in :cajaIds "
            + "or (o.cajaMayorOrigen.id is null and o.cajaMayorDestino.id is null) "
            + "order by o.creadoEn desc, o.id desc")
    Page<OperacionFinanciera> findVisibles(@Param("cajaIds") java.util.List<Long> cajaIds, Pageable pageable);

    /** Toma la operacion con lock pesimista: serializa dos anulaciones simultaneas de la misma. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OperacionFinanciera o where o.id = :id")
    Optional<OperacionFinanciera> lockById(@Param("id") Long id);

    /**
     * Solo si esta anulada, leido de la base: {@link #lockById} devuelve la instancia que ya estuviera
     * cargada, sin refrescar. Se llama <b>despues</b> del lock.
     */
    @Query("select coalesce(o.anulado, false) from OperacionFinanciera o where o.id = :id")
    Optional<Boolean> findAnuladoById(@Param("id") Long id);

    /**
     * ¿Otro documento no anulado ya tiene este comprobante? {@code numero} llega normalizado (sin espacios,
     * en mayúsculas); la columna se compara igual porque los datos anteriores no lo están. Ignora los
     * comprobantes nulos o vacíos, y un {@code anulado} nulo cuenta como no anulado.
     */
    @Query("select count(x) > 0 from OperacionFinanciera x where upper(trim(x.numeroComprobante)) = :numero "
            + "and coalesce(x.anulado, false) = false")
    boolean existeComprobante(@Param("numero") String numero);
}
