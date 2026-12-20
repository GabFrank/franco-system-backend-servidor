package com.franco.dev.repository.rrhh;

import com.franco.dev.domain.rrhh.LiquidacionItem;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface LiquidacionItemRepository extends HelperRepository<LiquidacionItem, Long> {

    default Class<LiquidacionItem> getEntityClass() {
        return LiquidacionItem.class;
    }

    List<LiquidacionItem> findByLiquidacionIdOrderByIdAsc(Long liquidacionId);

    List<LiquidacionItem> findByLiquidacionIdAndManualFalse(Long liquidacionId);

    /**
     * Items ya emitidos que usan un codigo del catalogo. {@code liquidacion_item.codigo}
     * es un String, no una FK, asi que la base no impide borrar un concepto en uso: los
     * recibos historicos se quedarian sin etiqueta y el codigo dejaria de resolver a
     * remunerativo/no remunerativo. Lo chequea LiquidacionConceptoGraphQL antes de borrar.
     */
    Long countByCodigo(String codigo);

    /**
     * Suma ya cobrada de una cuota de venta a credito (CREDITO_CONVENIO_CUOTA) por las
     * liquidaciones mensuales no ANULADAS, excluyendo la liquidacion en curso. En guaranies, la moneda
     * de la cuota: monto_moneda (V283.1); los items anteriores no la tienen y estan en Gs.
     */
    @Query("select coalesce(sum(coalesce(i.montoMoneda, i.monto)), 0) from LiquidacionItem i " +
            "where i.referenciaTipo = 'CREDITO_CONVENIO_CUOTA' " +
            "and i.referenciaId = :cuotaId and i.referenciaSucursalId = :sucId " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacion.id <> :excludeLiqId)")
    BigDecimal sumConvenioCobrado(@Param("cuotaId") Long cuotaId,
                                  @Param("sucId") Long sucId,
                                  @Param("excludeLiqId") Long excludeLiqId);

    /**
     * Lo percibido por el funcionario en el anio, agregado por periodo, contando solo los
     * items HABER cuyo concepto es remunerativo.
     *
     * <p>Devuelve {@code [periodo, monto]} por mes. Una sola query: la version por item
     * haria un SELECT al catalogo por fila, que es el N+1 que ya se corrigio en el
     * recibo.</p>
     *
     * <p>El join al catalogo es por codigo (es un String, no una FK) y va por izquierda a
     * proposito: un item con un codigo que no esta en el catalogo cuenta como
     * remunerativo, igual que el DEFAULT TRUE de la columna. Asi los items historicos no
     * desaparecen de la base por no estar seedeados.</p>
     */
    @Query("select l.periodo, coalesce(sum(i.monto), 0) " +
            "from LiquidacionItem i " +
            "join i.liquidacion l " +
            "left join com.franco.dev.domain.rrhh.LiquidacionConcepto c on c.codigo = i.codigo " +
            "where l.funcionario.id = :funcionarioId " +
            "and l.periodo like concat(cast(:anio as string), '-%') " +
            "and (l.estado = com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.APROBADA " +
            "  or l.estado = com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.PAGADA) " +
            "and i.tipo = com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo.HABER " +
            "and (c.id is null or c.esRemunerativo is null or c.esRemunerativo = true) " +
            "group by l.periodo order by l.periodo")
    List<Object[]> percibidoPorPeriodo(@Param("funcionarioId") Long funcionarioId,
                                       @Param("anio") Integer anio);

    /**
     * Lo mismo que {@link #percibidoPorPeriodo}, pero sin filtro de anio y del mas
     * reciente al mas viejo. Lo usa el salario promedio del finiquito, que mira los
     * ultimos N meses aunque crucen el fin de anio.
     */
    @Query("select l.periodo, coalesce(sum(i.monto), 0) " +
            "from LiquidacionItem i " +
            "join i.liquidacion l " +
            "left join com.franco.dev.domain.rrhh.LiquidacionConcepto c on c.codigo = i.codigo " +
            "where l.funcionario.id = :funcionarioId " +
            "and (l.estado = com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.APROBADA " +
            "  or l.estado = com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.PAGADA) " +
            "and i.tipo = com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo.HABER " +
            "and (c.id is null or c.esRemunerativo is null or c.esRemunerativo = true) " +
            "group by l.periodo order by l.periodo desc")
    List<Object[]> percibidoPorPeriodoDesc(@Param("funcionarioId") Long funcionarioId);

    /**
     * Indica si un bono ya esta referenciado por un item de una liquidacion APROBADA o
     * PAGADA. A diferencia de {@code bono.liquidacionId} (que solo se estampa al pagar,
     * en {@code aplicarEfectosCruzados}), esto cubre tambien la ventana entre aprobar y
     * pagar, donde el snapshot de la liquidacion ya esta congelado pero el bono todavia
     * no tiene liquidacionId.
     */
    @Query("select case when count(i) > 0 then true else false end from LiquidacionItem i " +
            "where i.referenciaTipo = 'BONO' and i.referenciaId = :bonoId " +
            "and i.liquidacion.estado in (com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.APROBADA, " +
            "com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.PAGADA)")
    boolean existeEnLiquidacionCerrada(@Param("bonoId") Long bonoId);

    /**
     * Liquidaciones no ANULADAS con un item de alguna de estas cuotas de vale (VALE_CUOTA). Una cuota que
     * esta en un documento vivo no se puede regenerar ni anular, y no se vuelve a meter en otro borrador.
     */
    @Query("select distinct i.liquidacion.id from LiquidacionItem i " +
            "where i.referenciaTipo = 'VALE_CUOTA' and i.referenciaId in :cuotaIds " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA")
    List<Long> findLiquidacionesVivasConCuotasDeVale(@Param("cuotaIds") Collection<Long> cuotaIds);

    /** De estas cuotas de vale, las que ya estan en una liquidacion no ANULADA distinta de la indicada. */
    @Query("select distinct i.referenciaId from LiquidacionItem i " +
            "where i.referenciaTipo = 'VALE_CUOTA' and i.referenciaId in :cuotaIds " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacion.id <> :excludeLiqId)")
    List<Long> findCuotasDeValeEnOtrasLiquidaciones(@Param("cuotaIds") Collection<Long> cuotaIds,
                                                    @Param("excludeLiqId") Long excludeLiqId);

    /** Las liquidaciones no ANULADAS que tienen el ítem de un programado (ITEM_PROGRAMADO). */
    @Query("select distinct i.liquidacion from LiquidacionItem i " +
            "where i.referenciaTipo = 'ITEM_PROGRAMADO' and i.referenciaId = :programadoId " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA")
    List<com.franco.dev.domain.rrhh.LiquidacionSueldo> findLiquidacionesVivasConProgramado(
            @Param("programadoId") Long programadoId);

    /** De estas referencias de un tipo, las que ya estan en una liquidacion no ANULADA distinta de la indicada. */
    @Query("select distinct i.referenciaId from LiquidacionItem i " +
            "where i.referenciaTipo = :tipo and i.referenciaId in :ids " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacion.id <> :excludeLiqId)")
    List<Long> findReferenciasEnOtrasLiquidaciones(@Param("tipo") String tipo,
                                                   @Param("ids") Collection<Long> ids,
                                                   @Param("excludeLiqId") Long excludeLiqId);

    /** Liquidaciones no ANULADAS que descuentan este vale entero (VALE o ADELANTO). */
    @Query("select distinct i.liquidacion.id from LiquidacionItem i " +
            "where i.referenciaTipo in ('VALE', 'ADELANTO') and i.referenciaId = :valeId " +
            "and i.liquidacion.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado.ANULADA")
    List<Long> findLiquidacionesVivasConVale(@Param("valeId") Long valeId);
}
