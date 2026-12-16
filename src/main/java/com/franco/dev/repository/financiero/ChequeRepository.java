package com.franco.dev.repository.financiero;

import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import javax.persistence.LockModeType;
import java.util.Optional;
import com.franco.dev.domain.financiero.Cheque;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ChequeRepository extends HelperRepository<Cheque, Long> {
    default Class<Cheque> getEntityClass() {
        return Cheque.class;
    }

    /** Vocales acentuadas, ñ y ç en minúscula y mayúscula, y su letra sin marca (mismo criterio que V257.3). */
    String ACENTOS = "áéíóúüñÁÉÍÓÚÜÑàèìòùÀÈÌÒÙâêîôûÂÊÎÔÛäëïöÄËÏÖçÇ";
    String SIN_ACENTOS = "aeiouunAEIOUUNaeiouAEIOUaeiouAEIOUaeioAEIOcC";

    @Query("select c from Cheque c " +
            "where UPPER(CAST(id as text)) like %?1% or UPPER(CAST(numero as text)) like %?1% or UPPER(orden) like %?1% or UPPER(concepto) like %?1%")
    public List<Cheque> findByAll(String texto);
    
    List<Cheque> findByChequeraId(Long chequeraId);
    
    Cheque findByPagoDetalleCuotaId(Long pagoDetalleCuotaId);

    java.util.List<com.franco.dev.domain.financiero.Cheque> findByEstado(com.franco.dev.domain.financiero.enums.EstadoCheque estado);

    /** Cheques por FECHA DE PAGO en un rango, con filtros opcionales (cuenta, chequera, estado). */
    @Query("select c from Cheque c " +
            "where c.fechaPago between :desde and :hasta " +
            "and (:cuentaId is null or c.cuentaBancaria.id = :cuentaId) " +
            "and (:chequeraId is null or c.chequera.id = :chequeraId) " +
            "and (:estado is null or c.estado = :estado) " +
            "order by c.fechaPago asc")
    List<Cheque> filtrarPorFechaPago(@Param("desde") java.time.LocalDateTime desde,
                                     @Param("hasta") java.time.LocalDateTime hasta,
                                     @Param("cuentaId") Long cuentaId,
                                     @Param("chequeraId") Long chequeraId,
                                     @Param("estado") com.franco.dev.domain.financiero.enums.EstadoCheque estado);

    /**
     * Tablero de cheques (issue #601): por fecha de EMISION ({@code coalesce(fechaEntrega, creadoEn)}), de PAGO o de
     * COBRO; estados como lista (vacía no se puede: quien llama pasa {@code todosLosEstados}); texto contra número,
     * beneficiario y concepto, sin acentos (desk #767: el texto llega ya normalizado). El tope lo pone el
     * {@code Pageable}; el cheque con el número exacto ({@code exacto}, '' si el texto no es un número) va primero
     * para que el tope no lo deje afuera.
     */
    /** El filtro del tablero (sin el {@code from}): lo comparten la lista con tope y la paginada. */
    String WHERE_TABLERO =
            "where (case when :tipoFecha = 'EMISION' then coalesce(c.fechaEntrega, c.creadoEn) " +
            "            when :tipoFecha = 'COBRO' then c.fechaCobro else c.fechaPago end) between :desde and :hasta " +
            "and (:cuentaId is null or c.cuentaBancaria.id = :cuentaId) " +
            "and (:chequeraId is null or c.chequera.id = :chequeraId) " +
            "and (:todosLosEstados = true or c.estado in :estados) " +
            "and (:proveedorId is null or c.proveedor.id = :proveedorId) " +
            "and (:texto is null or str(c.numero) like :texto " +
            "     or upper(translate(c.beneficiario, '" + ACENTOS + "', '" + SIN_ACENTOS + "')) like :texto " +
            "     or upper(translate(c.concepto, '" + ACENTOS + "', '" + SIN_ACENTOS + "')) like :texto) ";

    /** El cheque con el Nº exacto primero (desk #767). */
    String EXACTO_PRIMERO = "order by case when str(c.numero) = :exacto then 0 else 1 end";

    @Query("select c from Cheque c " + WHERE_TABLERO + EXACTO_PRIMERO + ", c.id desc")
    List<Cheque> filtrarTablero(@Param("tipoFecha") String tipoFecha,
                                @Param("desde") java.time.LocalDateTime desde,
                                @Param("hasta") java.time.LocalDateTime hasta,
                                @Param("cuentaId") Long cuentaId,
                                @Param("chequeraId") Long chequeraId,
                                @Param("todosLosEstados") boolean todosLosEstados,
                                @Param("estados") java.util.Collection<com.franco.dev.domain.financiero.enums.EstadoCheque> estados,
                                @Param("proveedorId") Long proveedorId,
                                @Param("texto") String texto,
                                @Param("exacto") String exacto,
                                org.springframework.data.domain.Pageable tope);

    /**
     * El tablero paginado: el mismo filtro, sin {@code order by}: todo el orden (Nº exacto primero, columna, id) lo pone
     * el {@code Sort} del {@code Pageable}. Spring no reconoce un {@code order by case …} ya escrito y agregaba otro.
     * Los joins son para ordenar por chequera y beneficiario (alias {@code ch} y {@code pe}); son N a 1 y {@code left}:
     * no duplican ni pierden cheques.
     */
    @Query(value = "select c from Cheque c left join c.chequera ch left join c.proveedor pr left join pr.persona pe "
            + WHERE_TABLERO,
            countQuery = "select count(c) from Cheque c " + WHERE_TABLERO)
    org.springframework.data.domain.Page<Cheque> paginarTablero(@Param("tipoFecha") String tipoFecha,
                                                               @Param("desde") java.time.LocalDateTime desde,
                                                               @Param("hasta") java.time.LocalDateTime hasta,
                                                               @Param("cuentaId") Long cuentaId,
                                                               @Param("chequeraId") Long chequeraId,
                                                               @Param("todosLosEstados") boolean todosLosEstados,
                                                               @Param("estados") java.util.Collection<com.franco.dev.domain.financiero.enums.EstadoCheque> estados,
                                                               @Param("proveedorId") Long proveedorId,
                                                               @Param("texto") String texto,
                                                               org.springframework.data.domain.Pageable pagina);

    /** Números con cheque de una chequera desde {@code desde} (un cheque renumerado puede ocupar uno futuro). */
    /** Sin los anulados que liberaron su número (issue #786). */
    @Query("select c.numero from Cheque c where c.chequera.id = :chequeraId and c.numero >= :desde"
            + " and (c.numeroLiberado is null or c.numeroLiberado = false)")
    List<Double> numerosDesde(@Param("chequeraId") Long chequeraId, @Param("desde") Double desde);

    /** El cheque que tiene un número en una chequera, si hay. Puede devolver un anulado que liberó el número. */
    java.util.Optional<Cheque> findFirstByChequeraIdAndNumero(Long chequeraId, Double numero);

    /**
     * El cheque que OCUPA un número en una chequera (issue #786): no cuenta los anulados que lo liberaron. A lo sumo uno
     * por el índice único; lista para no romper si faltara el índice.
     */
    @Query("select c from Cheque c where c.chequera.id = :chequeraId and c.numero = :numero"
            + " and (c.numeroLiberado is null or c.numeroLiberado = false) order by c.id")
    List<Cheque> ocupantesDelNumero(@Param("chequeraId") Long chequeraId, @Param("numero") Double numero);

    /** Los cheques de una emisión en cuotas, por número. */
    List<Cheque> findByLoteIdOrderByNumeroAsc(Long loteId);

    /** Primer y último número emitido por una chequera (anulados incluidos); nulo si no emitió ninguno. */
    @Query("select min(c.numero) from Cheque c where c.chequera.id = :chequeraId")
    Double minNumeroPorChequera(@Param("chequeraId") Long chequeraId);

    @Query("select max(c.numero) from Cheque c where c.chequera.id = :chequeraId")
    Double maxNumeroPorChequera(@Param("chequeraId") Long chequeraId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Cheque e where e.id = :id")
    Optional<Cheque> lockById(@Param("id") Long id);

}
