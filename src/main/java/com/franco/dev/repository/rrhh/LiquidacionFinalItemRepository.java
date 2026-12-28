package com.franco.dev.repository.rrhh;

import com.franco.dev.domain.rrhh.LiquidacionFinalItem;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface LiquidacionFinalItemRepository extends HelperRepository<LiquidacionFinalItem, Long> {

    default Class<LiquidacionFinalItem> getEntityClass() {
        return LiquidacionFinalItem.class;
    }

    List<LiquidacionFinalItem> findByLiquidacionFinalIdOrderByIdAsc(Long liquidacionFinalId);

    /**
     * Suma ya cobrada de una cuota de venta a credito (CREDITO_CONVENIO_CUOTA) por los
     * finiquitos no ANULADOS, excluyendo la liquidacion final en curso. En guaranies, la moneda de la
     * cuota: monto_moneda (V283.1); los items anteriores no la tienen y estan en Gs.
     */
    @Query("select coalesce(sum(coalesce(i.montoMoneda, i.monto)), 0) from LiquidacionFinalItem i " +
            "where i.referenciaTipo = 'CREDITO_CONVENIO_CUOTA' " +
            "and i.referenciaId = :cuotaId and i.referenciaSucursalId = :sucId " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacionFinal.id <> :excludeLiqId)")
    BigDecimal sumConvenioCobrado(@Param("cuotaId") Long cuotaId,
                                  @Param("sucId") Long sucId,
                                  @Param("excludeLiqId") Long excludeLiqId);

    /** Finiquitos no ANULADOS con un item de alguna de estas cuotas de vale (VALE_CUOTA). */
    @Query("select distinct i.liquidacionFinal.id from LiquidacionFinalItem i " +
            "where i.referenciaTipo = 'VALE_CUOTA' and i.referenciaId in :cuotaIds " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA")
    List<Long> findFiniquitosVivosConCuotasDeVale(@Param("cuotaIds") Collection<Long> cuotaIds);

    /** De estas cuotas de vale, las que ya estan en un finiquito no ANULADO distinto del indicado. */
    @Query("select distinct i.referenciaId from LiquidacionFinalItem i " +
            "where i.referenciaTipo = 'VALE_CUOTA' and i.referenciaId in :cuotaIds " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacionFinal.id <> :excludeLiqId)")
    List<Long> findCuotasDeValeEnOtrosFiniquitos(@Param("cuotaIds") Collection<Long> cuotaIds,
                                                 @Param("excludeLiqId") Long excludeLiqId);

    /** Los finiquitos no ANULADOS que tienen el ítem de un programado (ITEM_PROGRAMADO). */
    @Query("select distinct i.liquidacionFinal.id from LiquidacionFinalItem i " +
            "where i.referenciaTipo = 'ITEM_PROGRAMADO' and i.referenciaId = :programadoId " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA")
    List<Long> findFiniquitosVivosConProgramado(@Param("programadoId") Long programadoId);

    /** De estas referencias de un tipo, las que ya estan en un finiquito no ANULADO distinto del indicado. */
    @Query("select distinct i.referenciaId from LiquidacionFinalItem i " +
            "where i.referenciaTipo = :tipo and i.referenciaId in :ids " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA " +
            "and (:excludeLiqId is null or i.liquidacionFinal.id <> :excludeLiqId)")
    List<Long> findReferenciasEnOtrosFiniquitos(@Param("tipo") String tipo,
                                                @Param("ids") Collection<Long> ids,
                                                @Param("excludeLiqId") Long excludeLiqId);

    /** Finiquitos no ANULADOS que descuentan este vale entero (VALE o ADELANTO). */
    @Query("select distinct i.liquidacionFinal.id from LiquidacionFinalItem i " +
            "where i.referenciaTipo in ('VALE', 'ADELANTO') and i.referenciaId = :valeId " +
            "and i.liquidacionFinal.estado <> com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado.ANULADA")
    List<Long> findFiniquitosVivosConVale(@Param("valeId") Long valeId);
}
