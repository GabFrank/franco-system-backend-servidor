package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.VentaCreditoCuota;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository;
import com.franco.dev.repository.rrhh.LiquidacionItemRepository;
import com.franco.dev.service.financiero.VentaCreditoService;
import com.franco.dev.service.personas.ClienteService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Cobro en planilla de las compras a credito del funcionario (crédito por convenio).
 * Compartido por la liquidacion mensual (cuotas vencidas) y el finiquito (todas las
 * cuotas impagas). El saldo ya cobrado de cada cuota se rastrea en RRHH (suma de los
 * items de liquidacion no anulados), sin tocar el schema financiero (replicado).
 *
 * Puente: no crea Cobro ni movimiento de caja — ese asiento formal lo hara el modulo
 * de Tesoreria (Caja Mayor/Virtual). Aca solo se marca la cuota como cobrada-por-planilla
 * (via el item) y, cuando la venta queda 100% saldada, se la finaliza.
 */
@Service
public class CreditoConvenioService {

    @Autowired private VentaCreditoService ventaCreditoService;
    @Autowired private ClienteService clienteService;
    @Autowired private LiquidacionItemRepository mensualItemRepository;
    @Autowired private LiquidacionFinalItemRepository finalItemRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired(required = false) private com.franco.dev.convenio.VentaRedDescuentos ventaRed;

    /** Descuentos de la red de convenios venta por venta (#746 F4 v2); null en tests con mocks. */
    public com.franco.dev.convenio.VentaRedDescuentos ventaRed() {
        return ventaRed;
    }

    /** Una cuota a cobrar en la liquidacion, con el monto (posiblemente parcial). */
    public static class CobroCuota {
        public final VentaCreditoCuota cuota;
        public final VentaCredito ventaCredito;
        public final BigDecimal monto;
        public final boolean parcial;
        public CobroCuota(VentaCreditoCuota cuota, BigDecimal monto, boolean parcial) {
            this.cuota = cuota;
            this.ventaCredito = cuota != null ? cuota.getVentaCredito() : null;
            this.monto = monto;
            this.parcial = parcial;
        }
    }

    /**
     * Planifica el cobro de convenio hasta `disponible`, de la cuota mas vieja a la mas
     * nueva, cobrando el remanente de cada una (parcial si no alcanza). No emite items:
     * devuelve el plan para que el service llamador arme los items.
     *
     * @param personaId   persona del funcionario (se resuelve su Cliente).
     * @param hasta       solo cuotas vencidas hasta esta fecha (mensual); null = todas (finiquito).
     * @param disponible  tope del neto disponible; si <= 0 no se cobra nada.
     * @param exMensualId liquidacion mensual a excluir del saldo ya cobrado (la en curso).
     * @param exFinalId   liquidacion final a excluir del saldo ya cobrado (la en curso).
     */
    public List<CobroCuota> planificar(Long personaId, LocalDateTime hasta, BigDecimal disponible,
                                       Long exMensualId, Long exFinalId) {
        List<CobroCuota> plan = new ArrayList<>();
        if (personaId == null || disponible == null || disponible.signum() <= 0) return plan;
        Cliente cli = clienteService.findByPersonaId(personaId);
        if (cli == null) return plan;
        BigDecimal restante = disponible;
        for (VentaCreditoCuota c : ventaCreditoService.cuotasImpagasDeCliente(cli.getId(), hasta)) {
            if (restante.signum() <= 0) break;
            BigDecimal remanente = remanenteCuota(c, exMensualId, exFinalId);
            if (remanente.signum() <= 0) continue;
            BigDecimal aCobrar = remanente.min(restante);
            plan.add(new CobroCuota(c, aCobrar, aCobrar.compareTo(remanente) < 0));
            restante = restante.subtract(aCobrar);
        }
        return plan;
    }

    /**
     * Remanente de una cuota = valor − ya cobrado (mensual + finiquito, no anulados) − lo que la empresa del funcionario
     * ya descontó por la red de convenios (#746 F4 v2, DESCUENTO_APLICADO vigentes: repone el crédito).
     */
    public BigDecimal remanenteCuota(VentaCreditoCuota c, Long exMensualId, Long exFinalId) {
        if (c == null) return BigDecimal.ZERO;
        BigDecimal valor = c.getValor() != null ? BigDecimal.valueOf(c.getValor()) : BigDecimal.ZERO;
        BigDecimal cobrado = nz(mensualItemRepository.sumConvenioCobrado(c.getId(), c.getSucursalId(), exMensualId))
                .add(nz(finalItemRepository.sumConvenioCobrado(c.getId(), c.getSucursalId(), exFinalId)))
                .add(descontadoPorLaRed(c));
        return valor.subtract(cobrado);
    }

    /**
     * Lo descontado por la red sobre la venta de esta cuota, imputado a sus cuotas en orden (la venta viaja entera; el
     * descuento llega por venta). A esta cuota le toca lo que sobra después de cubrir las anteriores.
     * Si la venta se corrigió a un monto menor («Corregir monto»), la diferencia tampoco se cobra: deja de ocupar crédito.
     */
    private BigDecimal descontadoPorLaRed(VentaCreditoCuota c) {
        if (jdbc == null || c.getId() == null) return BigDecimal.ZERO;
        BigDecimal r = jdbc.queryForObject("select coalesce((with v as (select vr.venta_credito_id, vr.sucursal_id,"
                + "   coalesce((select sum(d.monto_descontado) from convenio.venta_red_descuento d where d.venta_red_id = vr.id"
                + "     and d.rol = 'VENDEDORA' and d.vigente), 0) + greatest(0, vr.monto_original - vr.monto) as descontado"
                + "   from convenio.venta_red vr join financiero.venta_credito_cuota q on q.venta_credito_id = vr.venta_credito_id"
                + "     and q.sucursal_id = vr.sucursal_id where vr.rol = 'VENDEDORA' and q.id = ? and q.sucursal_id = ?),"
                + " previas as (select coalesce(sum(q.valor), 0) as antes from financiero.venta_credito_cuota q, v"
                + "   where q.venta_credito_id = v.venta_credito_id and q.sucursal_id = v.sucursal_id and q.id < ?)"
                + " select greatest(0, least((select valor from financiero.venta_credito_cuota where id = ? and sucursal_id = ?),"
                + "   v.descontado - previas.antes)) from v, previas), 0)", BigDecimal.class,
                c.getId(), c.getSucursalId(), c.getId(), c.getId(), c.getSucursalId());
        return nz(r);
    }

    /**
     * Regla unificada de estado del VentaCredito tras pagar/anular:
     * - si no le queda remanente en ninguna cuota → FINALIZADO;
     * - si le queda y hay estado previo → se restaura (revierte el FINALIZADO).
     * En el pago se llama con estadoPrevio=null (solo puede finalizar). En la anulacion
     * se excluye la liquidacion que se esta anulando para recalcular el remanente real.
     */
    public void reconciliarEstado(VentaCredito vc, String estadoPrevio, Long exMensualId, Long exFinalId) {
        if (vc == null) return;
        boolean saldado = true;
        for (VentaCreditoCuota c : ventaCreditoService.cuotasDeVenta(vc)) {
            if (c.getCobro() != null) continue;                 // pagada en el POS
            if (Boolean.FALSE.equals(c.getActivo())) continue;
            if (remanenteCuota(c, exMensualId, exFinalId).signum() > 0) { saldado = false; break; }
        }
        if (saldado) {
            ventaCreditoService.finalizarPorCobro(vc);
        } else if (estadoPrevio != null) {
            ventaCreditoService.revertirFinalizacion(vc, EstadoVentaCredito.valueOf(estadoPrevio));
        }
    }

    /**
     * Resuelve la cuota (id + sucursal) → su VentaCredito y reconcilia su estado.
     * Lo usan los `aplicarEfectosCruzados` de la mensual y del finiquito.
     */
    public void reconciliarPorCuota(Long cuotaId, Long sucId, String estadoPrevio,
                                    Long exMensualId, Long exFinalId) {
        VentaCreditoCuota c = ventaCreditoService.cuota(cuotaId, sucId);
        if (c == null) return;
        reconciliarEstado(c.getVentaCredito(), estadoPrevio, exMensualId, exFinalId);
    }

    /**
     * Lo ya cobrado de verdad de las ventas a credito ABIERTAS del cliente: lo que deja de ocupar su credito.
     * Por cada cuota activa sin cobro en el POS (esa sigue contando entera, como siempre), con tope en su valor:
     * <ul>
     *   <li>el cobro parcial por banco ({@code monto_cobrado});</li>
     *   <li>lo descontado en liquidaciones mensuales APROBADAS o PAGADAS;</li>
     *   <li>lo descontado en finiquitos APROBADOS o PAGADOS.</li>
     * </ul>
     * Y por venta de la red de convenios en la que somos la vendedora, con tope en el valor de la venta: lo que la
     * empresa del funcionario avisó como descontado (DESCUENTO_APLICADO vigente, que manda al aprobar su
     * liquidacion) y lo que se corrigio a menos con «Corregir monto» (no se va a cobrar).
     * El borrador no cuenta: se rehace solo y devolver el credito ahi dejaba comprar el doble del limite (2026-12-16).
     * La aprobada si (decision de Gabriel, 16/12): entre aprobar y pagar pueden pasar dias; si vuelve a borrador o se
     * anula, deja de contar y el credito se vuelve a ocupar. Una sola consulta por cliente.
     */
    public BigDecimal cobradoDeVentasAbiertas(Long clienteId) {
        if (jdbc == null || clienteId == null) return BigDecimal.ZERO;
        BigDecimal r = jdbc.queryForObject("with q as (select vc.id as vid, vc.sucursal_id as vsuc, q.id, q.sucursal_id, q.valor,"
                + "   q.monto_cobrado from financiero.venta_credito vc join financiero.venta_credito_cuota q"
                + "     on q.venta_credito_id = vc.id and q.sucursal_id = vc.sucursal_id"
                + "   where vc.cliente_id = ? and vc.estado = 'ABIERTO' and q.cobro_id is null and q.activo is not false),"
                + " m as (select i.referencia_id as id, i.referencia_sucursal_id as suc, sum(coalesce(i.monto_moneda, i.monto)) as cobrado"
                + "   from rrhh.liquidacion_item i join rrhh.liquidacion_sueldo l on l.id = i.liquidacion_id and l.estado in ('APROBADA', 'PAGADA')"
                + "   join q on q.id = i.referencia_id and q.sucursal_id = i.referencia_sucursal_id"
                + "   where i.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' group by 1, 2),"
                + " f as (select i.referencia_id as id, i.referencia_sucursal_id as suc, sum(coalesce(i.monto_moneda, i.monto)) as cobrado"
                + "   from rrhh.liquidacion_final_item i join rrhh.liquidacion_final l on l.id = i.liquidacion_final_id and l.estado in ('APROBADA', 'PAGADA')"
                + "   join q on q.id = i.referencia_id and q.sucursal_id = i.referencia_sucursal_id"
                + "   where i.referencia_tipo = 'CREDITO_CONVENIO_CUOTA' group by 1, 2),"
                + " c as (select q.vid, q.vsuc, sum(coalesce(q.valor, 0)) as valor, sum(least(coalesce(q.valor, 0),"
                + "   coalesce(q.monto_cobrado, 0) + coalesce(m.cobrado, 0) + coalesce(f.cobrado, 0))) as cobrado"
                + "   from q left join m on m.id = q.id and m.suc = q.sucursal_id left join f on f.id = q.id and f.suc = q.sucursal_id"
                + "   group by 1, 2),"
                + " r as (select vr.venta_credito_id as vid, vr.sucursal_id as vsuc, sum(coalesce((select sum(d.monto_descontado)"
                + "   from convenio.venta_red_descuento d where d.venta_red_id = vr.id and d.rol = 'VENDEDORA' and d.vigente), 0)"
                + "   + greatest(0, vr.monto_original - vr.monto)) as red"
                + "   from convenio.venta_red vr join c on c.vid = vr.venta_credito_id and c.vsuc = vr.sucursal_id"
                + "   where vr.rol = 'VENDEDORA' group by 1, 2)"
                + " select coalesce(sum(least(c.valor, c.cobrado + coalesce(r.red, 0))), 0)"
                + " from c left join r on r.vid = c.vid and r.vsuc = c.vsuc",
                BigDecimal.class, clienteId);
        return nz(r).max(BigDecimal.ZERO);
    }

    private static BigDecimal nz(BigDecimal v) { return v != null ? v : BigDecimal.ZERO; }
}
