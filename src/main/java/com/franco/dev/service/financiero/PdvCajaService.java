package com.franco.dev.service.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.*;
import com.franco.dev.domain.administrativo.enums.Turno;
import com.franco.dev.domain.financiero.enums.EstadoRetiro;
import com.franco.dev.domain.financiero.enums.PdvCajaEstado;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.graphql.financiero.input.PdvCajaBalanceDto;
import com.franco.dev.graphql.financiero.input.PdvCajaSumarioDto;
import com.franco.dev.repository.financiero.PdvCajaRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.operaciones.CobroDetalleService;
import com.franco.dev.service.operaciones.CobroService;
import com.franco.dev.service.operaciones.VentaService;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.franco.dev.utilitarios.Paginacion;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import javax.persistence.criteria.Join;
import javax.persistence.criteria.JoinType;
import javax.persistence.criteria.Predicate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import com.franco.dev.domain.personas.Usuario;

import com.franco.dev.eventos.EventosCaja;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageImpl;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

@Service
@AllArgsConstructor
public class PdvCajaService extends CrudService<PdvCaja, PdvCajaRepository, Long> {

    private final PdvCajaRepository repository;
    @Autowired
    private MaletinService maletinService;
    @Autowired
    private ConteoMonedaService conteoMonedaService;
    @Autowired
    private MovimientoCajaService movimientoCajaService;
    @Autowired
    private ImpresionService impresionService;
    @Autowired
    private CobroDetalleService cobroDetalleService;
    @Autowired
    private RetiroDetalleService retiroDetalleService;
    @Autowired
    private GastoService gastoService;
    @Autowired
    private VentaService ventaService;
    @Autowired
    private CobroService cobroService;
    @Autowired
    private ConteoService conteoService;
    @Autowired
    private SucursalService sucursalService;
    @Autowired
    private CajaTurnos cajaTurnos;

    @Override
    public PdvCajaRepository getRepository() {
        return repository;
    }

    public PdvCaja findById(Long id, Long sucId) {
        return repository.findByIdAndSucursalId(id, sucId);
    }

    public List<PdvCaja> findByDate(String inicio, String fin, Long sucId) {
        if (sucId == null) return repository.findByCreadoEnBetween(stringToDate(inicio), stringToDate(fin));
        return repository.findBySucursalIdAndCreadoEnBetweenOrderByIdDesc(sucId, stringToDate(inicio), stringToDate(fin));
    }

    @Override
    public PdvCaja save(PdvCaja entity) {
        Maletin m = null;
        if (entity.getId() == null) entity.setCreadoEn(LocalDateTime.now());
        if (entity.getCreadoEn() == null) entity.setCreadoEn(LocalDateTime.now());
        if (entity.getMaletin() != null) {
            m = maletinService.findById(entity.getMaletin().getId()).orElse(null);
            if (entity.getActivo() == true) {
                if (m != null) {
                    m.setAbierto(true);
                }
            } else {
                if (m != null) {
                    m.setAbierto(false);
                }
            }
            maletinService.save(m);
        }

        PdvCaja e = super.save(entity);
        return e;
    }

    public List<PdvCaja> findByUsuarioIdAndAbierto(Long id) {
        return repository.findByUsuarioIdAndActivo(id, true);
    }

    public Boolean deleteById(EmbebedPrimaryKey id) {
        PdvCaja pdvCaja = repository.findByIdAndSucursalId(id.getId(), id.getSucursalId());
        maletinService.cerrarMaletin(pdvCaja.getMaletin().getId());
        return repository.deleteByIdAndSucursalId(id.getId(), id.getSucursalId());
    }

//    public PdvCajaBalanceDto generarBalance(PdvCaja pdvCaja){
//        PdvCajaBalanceDto balance = new PdvCajaBalanceDto();
//        if(pdvCaja!=null){
//            balance.setIdCaja(pdvCaja.getId());
//            List<ConteoMoneda> conteoMonedaAperList = conteoMonedaService.findByConteoId(pdvCaja.getConteoApertura().getId());
//            List<ConteoMoneda> conteoMonedaCierreList = conteoMonedaService.findByConteoId(pdvCaja.getConteoCierre().getId());
//            List<CobroDetalle> cobroDetalleList = cobroDetalleService.findByCajaId(pdvCaja.getId());
//            List<RetiroDetalle> retiroDetalleList = retiroDetalleService.findByCajId(pdvCaja.getId());
//            List<Gasto> gastoList = gastoService.findByCajaId(pdvCaja.getId());
//            if(!conteoMonedaAperList.isEmpty() && !conteoMonedaCierreList.isEmpty()){
//                Double totalGsAper = 0.0;
//                Double totalRsAper = 0.0;
//                Double totalDsAper = 0.0;
//                Double totalGsCierre = 0.0;
//                Double totalRsCierre = 0.0;
//                Double totalDsCierre = 0.0;
//                for(ConteoMoneda c: conteoMonedaAperList){
//                    if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("GUARANI")){
//                        totalGsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    } else if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("REAL")){
//                        totalRsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    } else if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("DOLAR")){
//                        totalDsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    }
//                }
//                for(ConteoMoneda c: conteoMonedaCierreList){
//                    if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("GUARANI")){
//                        totalGsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    } else if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("REAL")){
//                        totalRsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    } else if(c.getMonedaBilletes().getMoneda().getDenominacion().contains("DOLAR")){
//                        totalDsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
//                    }
//                }
//                balance.setTotalGsAper(totalGsAper);
//                balance.setTotalRsAper(totalRsAper);
//                balance.setTotalDsAper(totalDsAper);
//                balance.setTotalGsCierre(totalGsCierre);
//                balance.setTotalRsCierre(totalRsCierre);
//                balance.setTotalDsCierre(totalDsCierre);
//
//            }
////            List<MovimientoCaja> movimientoCajaList = movimientoCajaService.findByPdvCajaId(pdvCaja.getId());
//            Double totalVentaGs = 0.0;
//            Double totalVentaRs = 0.0;
//            Double totalVentaDs = 0.0;
//            Double totalRetiroGs = 0.0;
//            Double totalRetiroRs = 0.0;
//            Double totalRetiroDs = 0.0;
//            Double totalTarjeta = 0.0;
//            Double totalGastoGs = 0.0;
//            Double totalGastoRs = 0.0;
//            Double totalGastoDs = 0.0;
//            for(RetiroDetalle retiroDetalle: retiroDetalleList){
//                if(retiroDetalle.getMoneda().getDenominacion().contains("GUARANI")){
//                    totalRetiroGs += retiroDetalle.getCantidad();
//                }
//                else if(retiroDetalle.getMoneda().getDenominacion().contains("REAL")){
//                    totalRetiroRs += retiroDetalle.getCantidad();
//
//                }
//                else if(retiroDetalle.getMoneda().getDenominacion().contains("DOLAR")){
//                    totalRetiroDs += retiroDetalle.getCantidad();
//                }
//            }
//            for(Gasto gasto: gastoList){
//                totalGastoGs += gasto.getRetiroGs();
//                totalGastoRs += gasto.getRetiroRs();
//                totalGastoDs += gasto.getRetiroDs();
//            }
//            for(CobroDetalle cobroDetalle: cobroDetalleList){
//                if(cobroDetalle.getMoneda().getDenominacion().contains("GUARANI")){
//                    if(cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")){
//                        totalVentaGs += cobroDetalle.getValor();
//                    } else if(cobroDetalle.getFormaPago().getDescripcion().contains("TARJETA")){
//                        totalTarjeta += cobroDetalle.getValor();
//                    }
//                }
//                else if(cobroDetalle.getMoneda().getDenominacion().contains("REAL")){
//                    if(cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")){
//                        totalVentaRs += cobroDetalle.getValor();
//                    }
//                }
//                else if(cobroDetalle.getMoneda().getDenominacion().contains("DOLAR")){
//                    if(cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")){
//                        totalVentaDs += cobroDetalle.getValor();
//                    }
//                }
//            }
//            balance.setTotalRetiroGs(totalRetiroGs);
//            balance.setTotalRetiroRs(totalRetiroRs);
//            balance.setTotalRetiroDs(totalRetiroDs);
//            balance.setTotalGastoGs(totalGastoGs);
//            balance.setTotalGastoRs(totalGastoRs);
//            balance.setTotalGastoDs(totalGastoDs);
//            balance.setTotalTarjeta(totalTarjeta);
//            balance.setTotalVentaGs(totalVentaGs);
//            balance.setTotalVentaRs(totalVentaRs);
//            balance.setTotalVentaDs(totalVentaDs);
//            balance.setUsuario(pdvCaja.getUsuario());
//            balance.setFechaApertura(pdvCaja.getFechaApertura());
//            balance.setFechaCierre(pdvCaja.getFechaCierre());
//            balance.setDiferenciaGs(balance.getTotalGsCierre() - balance.getTotalGsAper() + balance.getTotalRetiroGs() + balance.getTotalGastoGs() - balance.getTotalVentaGs());
//            balance.setDiferenciaRs(balance.getTotalRsCierre() - balance.getTotalRsAper() + balance.getTotalRetiroRs() + balance.getTotalGastoRs() - balance.getTotalVentaRs());
//            balance.setDiferenciaDs(balance.getTotalDsCierre() - balance.getTotalDsAper() + balance.getTotalRetiroDs() + balance.getTotalGastoDs() - balance.getTotalVentaDs());
//        }
//        return balance;
//    }

    public PdvCajaBalanceDto generarBalance(PdvCaja pdvCaja) {
        PdvCajaBalanceDto balance = new PdvCajaBalanceDto();
        if (pdvCaja != null && pdvCaja.getConteoApertura() != null) {
            balance.setIdCaja(pdvCaja.getId());
            List<ConteoMoneda> conteoMonedaAperList = conteoMonedaService.findByConteoId(pdvCaja.getConteoApertura().getId(), pdvCaja.getSucursalId());
            List<ConteoMoneda> conteoMonedaCierreList = pdvCaja.getConteoCierre() != null ? conteoMonedaService.findByConteoId(pdvCaja.getConteoCierre().getId(), pdvCaja.getSucursalId()) : new ArrayList<>();
            List<RetiroDetalle> retiroDetalleList = retiroDetalleService.findByCajId(pdvCaja.getId(), pdvCaja.getSucursalId());
            List<Gasto> gastoList = gastoService.findByCajaId(pdvCaja.getId(), pdvCaja.getSucursalId());
//            List<Venta> ventaList = ventaService.findAllByCajaId(new EmbebedPrimaryKey(pdvCaja.getId(), pdvCaja.getSucursalId()));
            if (!conteoMonedaAperList.isEmpty()) {
                Double totalGsAper = 0.0;
                Double totalRsAper = 0.0;
                Double totalDsAper = 0.0;


                for (ConteoMoneda c : conteoMonedaAperList) {
                    if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("GUARANI")) {
                        totalGsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
                    } else if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("REAL")) {
                        totalRsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
                    } else if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("DOLAR")) {
                        totalDsAper += c.getCantidad() * c.getMonedaBilletes().getValor();
                    }
                }
                balance.setTotalGsAper(totalGsAper);
                balance.setTotalRsAper(totalRsAper);
                balance.setTotalDsAper(totalDsAper);

            }

            if (!conteoMonedaCierreList.isEmpty()) {
                Double totalGsCierre = 0.0;
                Double totalRsCierre = 0.0;
                Double totalDsCierre = 0.0;
                for (ConteoMoneda c : conteoMonedaCierreList) {
                    if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("GUARANI")) {
                        totalGsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
                    } else if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("REAL")) {
                        totalRsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
                    } else if (c.getMonedaBilletes().getMoneda().getDenominacion().contains("DOLAR")) {
                        totalDsCierre += c.getCantidad() * c.getMonedaBilletes().getValor();
                    }
                }
                balance.setTotalGsCierre(totalGsCierre);
                balance.setTotalRsCierre(totalRsCierre);
                balance.setTotalDsCierre(totalDsCierre);

            }
//            List<MovimientoCaja> movimientoCajaList = movimientoCajaService.findByPdvCajaId(pdvCaja.getId());
            Double totalGeneral = 0.0;
            Double totalVentaGs = 0.0;
            Double totalVentaRs = 0.0;
            Double totalVentaDs = 0.0;
            Double totalRetiroGs = 0.0;
            Double totalRetiroRs = 0.0;
            Double totalRetiroDs = 0.0;
            Double totalTarjeta = 0.0;
            Double totalConvenio = 0.0;
            Double totalGastoGs = 0.0;
            Double totalGastoRs = 0.0;
            Double totalGastoDs = 0.0;
            Double totalDescuento = 0.0;
            Double totalAumento = 0.0;
            Double totalCanceladasGs = 0.0;
            Double totalCanceladasRs = 0.0;
            Double totalCanceladasDs = 0.0;
            Double vueltoGs = 0.0;
            Double vueltoRs = 0.0;
            Double vueltoDs = 0.0;

            for (RetiroDetalle retiroDetalle : retiroDetalleList) {
                // Un retiro cancelado no descuenta de la caja: la plata volvio.
                // La comparacion va en Java y no en la query a proposito: en SQL un
                // "estado <> 'CANCELADO'" descartaria tambien las filas con estado
                // NULL, que son todos los retiros historicos.
                if (retiroDetalle.getRetiro() != null
                        && retiroDetalle.getRetiro().getEstado() == EstadoRetiro.CANCELADO) {
                    continue;
                }
                String moneda = retiroDetalle.getMoneda() != null ? retiroDetalle.getMoneda().getDenominacion() : null;
                if (moneda == null) {
                    continue;
                }
                if (moneda.contains("GUARANI")) {
                    totalRetiroGs += cero(retiroDetalle.getCantidad());
                } else if (moneda.contains("REAL")) {
                    totalRetiroRs += cero(retiroDetalle.getCantidad());
                } else if (moneda.contains("DOLAR")) {
                    totalRetiroDs += cero(retiroDetalle.getCantidad());
                }
            }
            for (Gasto gasto : gastoList) {
                // Un gasto cancelado no descuenta de la caja: la plata volvio. Mismo
                // mecanismo que el filtro de RetiroDetalle mas arriba en este metodo.
                // La comparacion va en Java y no en la query a proposito: en SQL un
                // "cancelado <> true" descartaria tambien las filas con cancelado NULL,
                // que son todos los gastos historicos.
                if (Boolean.TRUE.equals(gasto.getCancelado())) {
                    continue;
                }
                // Un monto nulo cuenta como 0.
                totalGastoGs += (cero(gasto.getRetiroGs()) - cero(gasto.getVueltoGs()));
                totalGastoRs += (cero(gasto.getRetiroRs()) - cero(gasto.getVueltoRs()));
                totalGastoDs += (cero(gasto.getRetiroDs()) - cero(gasto.getVueltoDs()));
            }

//            for (Venta venta : ventaList) {
//                Cobro cobro = venta.getCobro();
//                if (cobro != null) {
//                    List<CobroDetalle> cobroDetalleList = cobroDetalleService.findByCobroId(cobro.getId(), cobro.getSucursalId());
//                    if (venta.getEstado() == VentaEstado.CONCLUIDA || venta.getEstado() == VentaEstado.EN_VERIFICACION) {
//                        totalGeneral += venta.getTotalGs();
//                        for (CobroDetalle cobroDetalle : cobroDetalleList) {
//                            if (cobroDetalle.getMoneda().getDenominacion().contains("GUARANI")) {
//                                if (cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")) {
//                                    if (cobroDetalle.getDescuento()) {
//                                        totalDescuento += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getAumento()) {
//                                        totalAumento += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getVuelto()) {
//                                        vueltoGs += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getPago()) {
//                                        totalVentaGs += cobroDetalle.getValor();
//                                    }
//                                } else if (cobroDetalle.getFormaPago().getDescripcion().contains("TARJETA")) {
//                                    if(!cobroDetalle.getAumento()) totalTarjeta += cobroDetalle.getValor();
//                                } else if (cobroDetalle.getFormaPago().getDescripcion().contains("CONVENIO")) {
//                                    totalConvenio += cobroDetalle.getValor();
//                                }
//                            } else if (cobroDetalle.getMoneda().getDenominacion().contains("REAL")) {
//                                if (cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")) {
//                                    if (cobroDetalle.getAumento()) {
//                                        totalAumento += cobroDetalle.getValor() * cobroDetalle.getCambio();
//                                    } else if (cobroDetalle.getVuelto()) {
//                                        vueltoRs += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getPago()) {
//                                        totalVentaRs += cobroDetalle.getValor();
//                                    }
//                                }
//                            } else if (cobroDetalle.getMoneda().getDenominacion().contains("DOLAR")) {
//                                if (cobroDetalle.getFormaPago().getDescripcion().contains("EFECTIVO")) {
//                                    if (cobroDetalle.getAumento()) {
//                                        totalAumento += cobroDetalle.getValor() * cobroDetalle.getCambio();
//                                    } else if (cobroDetalle.getVuelto()) {
//                                        vueltoDs += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getPago()) {
//                                        totalVentaDs += cobroDetalle.getValor();
//                                    } else if (cobroDetalle.getPago()) {
//                                        totalVentaDs += cobroDetalle.getValor();
//                                    }
//                                }
//                            }
//                        }
//                    } else if (venta.getEstado() == VentaEstado.CANCELADA) {
//                        for (CobroDetalle cobroDetalle : cobroDetalleList) {
//                            if (cobroDetalle.getMoneda().getDenominacion().contains("GUARANI")) {
//                                if (cobroDetalle.getPago()) {
//                                    totalCanceladasGs += cobroDetalle.getValor();
//                                }
////                                else if (cobroDetalle.getVuelto()) {
////                                    vueltoGs -= Math.abs(cobroDetalle.getValor());
////                                } else if (cobroDetalle.getDescuento()) {
////                                    totalDescuento -= Math.abs(cobroDetalle.getValor());
////                                } else if (cobroDetalle.getAumento()) {
////                                    totalAumento -= Math.abs(cobroDetalle.getValor());
////                                }
//                            } else if (cobroDetalle.getMoneda().getDenominacion().contains("REAL")) {
//                                if (cobroDetalle.getPago()) {
//                                    totalCanceladasRs += cobroDetalle.getValor();
//                                }
////                                else if (cobroDetalle.getVuelto()) {
////                                    vueltoRs -= Math.abs(cobroDetalle.getValor());
////                                }
//                            } else if (cobroDetalle.getMoneda().getDenominacion().contains("DOLAR")) {
//                                if (cobroDetalle.getPago()) {
//                                    totalCanceladasDs += cobroDetalle.getValor();
//                                }
////                                else if (cobroDetalle.getVuelto()) {
////                                    vueltoDs -= Math.abs(cobroDetalle.getValor());
////                                }
//                            }
//                        }
//                    }
//                }
//            }
            List<Object[]> results = ventaService.getRepository().sumarioVentasPorCajaAndSurusal(pdvCaja.getId(), pdvCaja.getSucursalId());

            if (!results.isEmpty()) {
                Object[] result = results.get(0); // Since this is an aggregation query, we expect only one result

                PdvCajaSumarioDto aggregatedResults = new PdvCajaSumarioDto();
                aggregatedResults.setTotalVentaGs(result[0] != null ? ((Number) result[0]).doubleValue() : 0.0);
                aggregatedResults.setTotalVentaRs(result[1] != null ? ((Number) result[1]).doubleValue() : 0.0);
                aggregatedResults.setTotalVentaDs(result[2] != null ? ((Number) result[2]).doubleValue() : 0.0);
                aggregatedResults.setTotalTarjeta(result[3] != null ? ((Number) result[3]).doubleValue() : 0.0);
                aggregatedResults.setTotalTarjetaRs(result[4] != null ? ((Number) result[4]).doubleValue() : 0.0);
                aggregatedResults.setTotalTarjetaDs(result[5] != null ? ((Number) result[5]).doubleValue() : 0.0);
                aggregatedResults.setTotalTransferencia(result[6] != null ? ((Number) result[6]).doubleValue() : 0.0);
                aggregatedResults.setTotalTransferenciaRs(result[7] != null ? ((Number) result[7]).doubleValue() : 0.0);
                aggregatedResults.setTotalTransferenciaDs(result[8] != null ? ((Number) result[8]).doubleValue() : 0.0);
                aggregatedResults.setTotalConvenio(result[9] != null ? ((Number) result[9]).doubleValue() : 0.0);
                aggregatedResults.setTotalDescuento(result[10] != null ? ((Number) result[10]).doubleValue() : 0.0);
                aggregatedResults.setTotalAumento(result[11] != null ? ((Number) result[11]).doubleValue() : 0.0);
                aggregatedResults.setVueltoGs(result[12] != null ? ((Number) result[12]).doubleValue() : 0.0);
                aggregatedResults.setVueltoRs(result[13] != null ? ((Number) result[13]).doubleValue() : 0.0);
                aggregatedResults.setVueltoDs(result[14] != null ? ((Number) result[14]).doubleValue() : 0.0);
                aggregatedResults.setTotalGeneral(result[15] != null ? ((Number) result[15]).doubleValue() : 0.0);
                balance.setTotalVentaGs(aggregatedResults.getTotalVentaGs());
                balance.setTotalVentaRs(aggregatedResults.getTotalVentaRs());
                balance.setTotalVentaDs(aggregatedResults.getTotalVentaDs());
                balance.setTotalTarjeta(aggregatedResults.getTotalTarjeta());
                balance.setTotalTarjetaRs(aggregatedResults.getTotalTarjetaRs());
                balance.setTotalTarjetaDs(aggregatedResults.getTotalTarjetaDs());
                balance.setTotalTransferencia(aggregatedResults.getTotalTransferencia());
                balance.setTotalTransferenciaRs(aggregatedResults.getTotalTransferenciaRs());
                balance.setTotalTransferenciaDs(aggregatedResults.getTotalTransferenciaDs());
                balance.setTotalCredito(aggregatedResults.getTotalConvenio());
                balance.setTotalDescuento(aggregatedResults.getTotalDescuento());
                balance.setTotalAumento(aggregatedResults.getTotalAumento());
                balance.setTotalGeneral(aggregatedResults.getTotalGeneral() - totalDescuento);
                balance.setVueltoGs(aggregatedResults.getVueltoGs());
                balance.setVueltoRs(aggregatedResults.getVueltoRs());
                balance.setVueltoDs(aggregatedResults.getVueltoDs());
            }

            balance.setTotalCanceladasGs(totalCanceladasGs);
            balance.setTotalCanceladasRs(totalCanceladasRs);
            balance.setTotalCanceladasDs(totalCanceladasDs);
            balance.setTotalRetiroGs(totalRetiroGs);
            balance.setTotalRetiroRs(totalRetiroRs);
            balance.setTotalRetiroDs(totalRetiroDs);
            balance.setTotalGastoGs(totalGastoGs);
            balance.setTotalGastoRs(totalGastoRs);
            balance.setTotalGastoDs(totalGastoDs);
            balance.setUsuario(pdvCaja.getUsuario());
            balance.setFechaApertura(pdvCaja.getFechaApertura());
            balance.setFechaCierre(pdvCaja.getFechaCierre());
            balance.setDiferenciaGs(balance.getTotalGsCierre() - balance.getTotalGsAper() - balance.getTotalVentaGs() - balance.getVueltoGs() + totalRetiroGs + totalGastoGs);
            // Reales y dolares en centavos: la suma en double deja ruido (0,1+0,2) y los clientes comparan con 0 (#604).
            balance.setDiferenciaRs(centavos(balance.getTotalRsCierre() - balance.getTotalRsAper() - balance.getTotalVentaRs() - balance.getVueltoRs() + totalRetiroRs + totalGastoRs));
            balance.setDiferenciaDs(centavos(balance.getTotalDsCierre() - balance.getTotalDsAper() - balance.getTotalVentaDs() - balance.getVueltoDs() + totalRetiroDs + totalGastoDs));
            balance.setSucursal((Sucursal) sucursalService.findById(pdvCaja.getSucursalId()).orElse(null));
        }
        return balance;
    }

    public PdvCaja imprimirBalance(EmbebedPrimaryKey id, String printerName, String local) {
        PdvCaja pdvCaja = repository.findByIdAndSucursalId(id.getId(), id.getSucursalId());
        if (pdvCaja != null) {
            PdvCajaBalanceDto balanceDto = generarBalance(pdvCaja);
            if (!Boolean.TRUE.equals(impresionService.printBalance(balanceDto, printerName, local))) {
                throw new graphql.GraphQLException("No se pudo imprimir el balance");
            }
        }
        return pdvCaja;
    }

    public CajaBalance getBalance(EmbebedPrimaryKey id) {
        PdvCaja pdvCaja = repository.findByIdAndSucursalId(id.getId(), id.getSucursalId());
        CajaBalance balance = new CajaBalance();
        if (pdvCaja != null) {
            PdvCajaBalanceDto balanceDto = generarBalance(pdvCaja);
            balance.setCajaId(id.getId());
            balance.setTotalGeneral(balanceDto.getTotalGeneral());
            balance.setVueltoGs(balanceDto.getVueltoGs());
            balance.setVueltoRs(balanceDto.getVueltoRs());
            balance.setVueltoDs(balanceDto.getVueltoDs());
            balance.setTotalVentaGs(balanceDto.getTotalVentaGs());
            balance.setTotalVentaRs(balanceDto.getTotalVentaRs());
            balance.setTotalVentaDs(balanceDto.getTotalVentaDs());
            balance.setTotalTarjeta(balanceDto.getTotalTarjeta());
            balance.setTotalTarjetaRs(balanceDto.getTotalTarjetaRs());
            balance.setTotalTarjetaDs(balanceDto.getTotalTarjetaDs());
            balance.setTotalTransferencia(balanceDto.getTotalTransferencia());
            balance.setTotalTransferenciaRs(balanceDto.getTotalTransferenciaRs());
            balance.setTotalTransferenciaDs(balanceDto.getTotalTransferenciaDs());
            balance.setTotalCredito(balanceDto.getTotalCredito());
            balance.setTotalRetiroGs(balanceDto.getTotalRetiroGs());
            balance.setTotalRetiroRs(balanceDto.getTotalRetiroRs());
            balance.setTotalRetiroDs(balanceDto.getTotalRetiroDs());
            balance.setTotalGastoGs(balanceDto.getTotalGastoGs());
            balance.setTotalGastoRs(balanceDto.getTotalGastoRs());
            balance.setTotalGastoDs(balanceDto.getTotalGastoDs());
            balance.setTotalAperGs(balanceDto.getTotalGsAper());
            balance.setTotalAperRs(balanceDto.getTotalRsAper());
            balance.setTotalAperDs(balanceDto.getTotalDsAper());
            balance.setTotalCierreGs(balanceDto.getTotalGsCierre());
            balance.setTotalCierreRs(balanceDto.getTotalRsCierre());
            balance.setTotalCierreDs(balanceDto.getTotalDsCierre());
            balance.setTotalDescuento(balanceDto.getTotalDescuento());
            balance.setTotalAumento(balanceDto.getTotalAumento());
            balance.setTotalCanceladasGs(balanceDto.getTotalCanceladasGs());
            balance.setTotalCanceladasRs(balanceDto.getTotalCanceladasRs());
            balance.setTotalCanceladasDs(balanceDto.getTotalCanceladasDs());
            balance.setDiferenciaGs(balanceDto.getDiferenciaGs());
            balance.setDiferenciaRs(balanceDto.getDiferenciaRs());
            balance.setDiferenciaDs(balanceDto.getDiferenciaDs());
        }
        return balance;
    }

    public PdvCaja findLastByMaletinId(Long id) {
        PdvCaja caja = repository.findFirstByMaletinIdOrderByCreadoEnDesc(id).orElse(null);
        return caja;
    }

    public List<PdvCaja> findByUsuarioId(Long id, Integer page, Integer size) {
        Pageable pageable = Paginacion.of(page, size);
        return repository.findByUsuarioIdOrderByIdDescSucursalIdDesc(id, pageable);
    }

    /** pdv_caja.estado no lo escribe nadie (NULL en todas): filtrar por el daba 0 filas sin avisar (filial #148). */
    private static void rechazarFiltroPorEstado(PdvCajaEstado estado) {
        if (estado != null) {
            throw new graphql.GraphQLException("El filtro por estado de caja no esta soportado: use verificado.");
        }
    }

    public Page<PdvCaja> findAllWithFilters(Long cajaId, PdvCajaEstado estado, Long maletinId, Long cajeroId, String fechaInicio, String fechaFin, Long sucId, Boolean verificado, Boolean activo, Turno turno, Pageable pageable) {
        rechazarFiltroPorEstado(estado);
        int[] r = CajaTurnos.rango(turno);
        return repository.findAllWithFilters(cajaId, maletinId, cajeroId, fechaInicio != null ? stringToDate(fechaInicio) : null, fechaFin != null ? stringToDate(fechaFin) : null, sucId, verificado, activo,
                cajaTurnos.zona(), r[0], r[1], r[2], pageable);
    }

    public Page<PdvCaja> findAllForAnalisisDiferencias(
            Long cajaId,
            Long cajaAnteriorId,
            PdvCajaEstado estado,
            Long maletinId,
            String maletinDescripcion,
            Long cajeroId,
            String fechaInicio,
            String fechaFin,
            Long sucId,
            Boolean verificado,
            String difEstado,
            Pageable pageable) {
        rechazarFiltroPorEstado(estado);

        if (cajaAnteriorId != null && maletinDescripcion == null && sucId == null && fechaInicio == null && fechaFin == null) {
            return findCajasByAnteriorIdOptimized(cajaAnteriorId, sucId, difEstado, pageable);
        }

        final LocalDateTime inicio = fechaInicio != null ? stringToDate(fechaInicio) : null;
        final LocalDateTime fin = fechaFin != null ? stringToDate(fechaFin) : null;

        // Con filtro de estado o de caja anterior, el estado de todas las cajas se calcula en la base y
        // se pagina despues (#609): filtrar en memoria la pagina ya cortada perdia cajas y el total.
        if (difEstado != null || cajaAnteriorId != null) {
            return analisisDiferenciasFiltrado(cajaId, cajaAnteriorId, maletinId, maletinDescripcion, cajeroId,
                    inicio, fin, sucId, verificado, difEstado, pageable);
        }

        Specification<PdvCaja> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            
            if (sucId != null) {
                predicates.add(cb.equal(root.get("sucursalId"), sucId));
            }
            
            Join<PdvCaja, Maletin> maletinJoin = root.join("maletin", JoinType.LEFT);

            if (cajaId != null) {
                predicates.add(cb.equal(root.get("id"), cajaId));
            }
            if (maletinId != null) {
                predicates.add(cb.equal(maletinJoin.get("id"), maletinId));
            }
            if (maletinDescripcion != null) {
                predicates.add(cb.like(cb.lower(maletinJoin.get("descripcion")), "%" + maletinDescripcion.toLowerCase() + "%"));
            }
            if (cajeroId != null) {
                predicates.add(cb.equal(root.get("usuario").get("id"), cajeroId));
            }
            if (verificado != null) {
                // verificado NULL (cajas recien replicadas del filial) cuenta como no verificada.
                predicates.add(cb.equal(cb.coalesce(root.<Boolean>get("verificado"), false), verificado));
            }
            if (inicio != null && fin != null) {
                predicates.add(cb.between(root.get("creadoEn"), inicio, fin));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable sortedPageable = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("maletin.id", "creadoEn", "id", "sucursalId").descending());
        Page<PdvCaja> page = repository.findAll(spec, sortedPageable);

        List<PdvCaja> cajas = new ArrayList<>(page.getContent());
        cajas.forEach(this::enriquecerConCajaAnterior);
        return new PageImpl<PdvCaja>(cajas, page.getPageable(), page.getTotalElements());
    }

    private Page<PdvCaja> analisisDiferenciasFiltrado(Long cajaId, Long cajaAnteriorId, Long maletinId,
                                                      String maletinDescripcion, Long cajeroId, LocalDateTime inicio,
                                                      LocalDateTime fin, Long sucId, Boolean verificado, String difEstado,
                                                      Pageable pageable) {
        String desc = maletinDescripcion != null ? "%" + maletinDescripcion.toLowerCase() + "%" : null;
        java.util.function.LongFunction<List<Object[]>> pagina = desde -> repository.findAnalisisDiferencias(
                texto(sucId), texto(cajaId), texto(maletinId), desc,
                texto(cajeroId), texto(verificado), texto(inicio), texto(fin), texto(cajaAnteriorId), difEstado,
                pageable.getPageSize(), desde);
        List<Object[]> filas = pagina.apply(pageable.getOffset());
        long total;
        if (!filas.isEmpty()) {
            total = ((Number) filas.get(0)[2]).longValue();
        } else {
            // Pagina pasada del final: el total sale de la primera.
            List<Object[]> primera = pageable.getOffset() > 0 ? pagina.apply(0) : filas;
            total = primera.isEmpty() ? 0 : ((Number) primera.get(0)[2]).longValue();
        }
        List<PdvCaja> cajas = new ArrayList<>();
        for (Object[] f : filas) {
            PdvCaja c = repository.findByIdAndSucursalId(((Number) f[0]).longValue(), ((Number) f[1]).longValue());
            if (c != null) {
                enriquecerConCajaAnterior(c);
                cajas.add(c);
            }
        }
        return new PageImpl<>(cajas, pageable, total);
    }

    private static String texto(Object valor) {
        return valor != null ? valor.toString() : null;
    }

    /**
     * @param sucursalId
     * @return
     */
    public List<CajaBalance> getBalanceActiveCajasBySucursalId(Long sucursalId) {
        List<PdvCaja> activeCajas = repository.findBySucursalIdAndActivo(sucursalId, true);
        List<CajaBalance> balanceList = new ArrayList<>();
        
        if (activeCajas.isEmpty()) {
            return balanceList;
        }
        
        for (PdvCaja caja : activeCajas) {
            CajaBalance cajaBalance = getBalance(new EmbebedPrimaryKey(caja.getId(), sucursalId));
            if (cajaBalance != null) {
                cajaBalance.setPdvCaja(caja);
                balanceList.add(cajaBalance);
            }
        }
        
        return balanceList;
    }

    /**
     * @param sucursalId
     * @return
     */
    public List<PdvCaja> findActiveBySucursalId(Long sucursalId) {
        return repository.findBySucursalIdAndActivo(sucursalId, true);
    }

    /**
     * Los cajeros que hoy estan en caja en la sucursal, ya deduplicados: un mismo cajero puede
     * tener mas de una caja abierta. Ver el detalle del criterio en el repositorio.
     */
    public List<Usuario> findCajerosConCajaAbiertaBySucursalId(Long sucursalId) {
        return repository.findCajerosConCajaAbiertaBySucursalId(sucursalId);
    }

    public List<PdvCaja> findCajasWithVentaObservaciones() {
        return repository.findCajasWithVentaObservaciones();
    }

    /**
     * @param cajaActual
     */
    private void enriquecerConCajaAnterior(PdvCaja cajaActual) {
        if(cajaActual.getConteoApertura() == null || cajaActual.getMaletin() == null || cajaActual.getFechaApertura() == null){
            cajaActual.setEstadoDiferenciaConsecutiva("SIN_DATOS");
            return;
        }

        List<PdvCaja> cajasAnteriores = repository.findPreviousCajaByMaletinAndFecha(
            cajaActual.getMaletin().getId(), 
            cajaActual.getFechaApertura(), 
            PageRequest.of(0, 1)
        );

        if(!cajasAnteriores.isEmpty()){
            PdvCaja cajaAnterior = cajasAnteriores.get(0);
            cajaActual.setCajaAnteriorId(cajaAnterior.getId());
            cajaActual.setEstadoDiferenciaConsecutiva(calcularEstadoDiferenciaConsecutiva(cajaActual));
            
        } else {
            cajaActual.setEstadoDiferenciaConsecutiva("SIN_DATOS");
        }
    }
    
    /**
     * @param cajaActual
     * @return
     */
    private String calcularEstadoDiferenciaConsecutiva(PdvCaja cajaActual){
        if(cajaActual.getConteoApertura() == null || cajaActual.getMaletin() == null || cajaActual.getFechaApertura() == null){
            return "SIN_DATOS";
        }

        List<PdvCaja> cajasAnteriores = repository.findPreviousCajaByMaletinAndFecha(
            cajaActual.getMaletin().getId(), 
            cajaActual.getFechaApertura(), 
            PageRequest.of(0, 1)
        );

        if(cajasAnteriores.isEmpty()){
            return "SIN_DATOS";
        }

        PdvCaja cajaAnterior = cajasAnteriores.get(0);

        if(cajaAnterior.getConteoCierre() == null){
            return "SIN_DATOS";
        }

        return calcularEstadoDiferenciaConsecutivaConCajaAnterior(cajaAnterior, cajaActual);
    }

    /**
     * @param cajaAnterior
     * @param cajaActual
     * @return
     */
    private String calcularEstadoDiferenciaConsecutivaConCajaAnterior(PdvCaja cajaAnterior, PdvCaja cajaActual){
        if(cajaAnterior.getConteoCierre() == null || cajaActual.getConteoApertura() == null){
            return "SIN_DATOS";
        }

        List<ConteoMoneda> cierreAnteriorList = conteoMonedaService.findByConteoId(
            cajaAnterior.getConteoCierre().getId(),
            cajaAnterior.getSucursalId()
        );
        List<ConteoMoneda> aperturaActualList = conteoMonedaService.findByConteoId(
            cajaActual.getConteoApertura().getId(),
            cajaActual.getSucursalId()
        );
        return estadoPorMoneda(cierreAnteriorList, aperturaActualList);
    }

    /**
     * Cierre de la caja anterior contra apertura de esta, moneda por moneda (#607): sumar todas juntas
     * dejaba pasar 100 R$ que volvian como 100 US$. Medio centavo de tolerancia, como
     * EventosCaja.hayDiferencia: cantidad x valor en double deja ruido (3 x 0,1 != 0,3).
     */
    static String estadoPorMoneda(List<ConteoMoneda> cierreAnterior, List<ConteoMoneda> aperturaActual) {
        Map<String, Double> cierre = EventosCaja.totalesDeConteo(cierreAnterior, null);
        Map<String, Double> apertura = EventosCaja.totalesDeConteo(aperturaActual, null);
        Set<String> monedas = new HashSet<>(cierre.keySet());
        monedas.addAll(apertura.keySet());
        for (String m : monedas) {
            if (Math.abs(cierre.getOrDefault(m, 0.0) - apertura.getOrDefault(m, 0.0)) > 0.005) return "CON_DIFERENCIA";
        }
        return "SIN_DIFERENCIA";
    }

    /**
     * @param cajaAnteriorId 
     * @param sucId
     * @param pageable
     * @return
     */
    private Page<PdvCaja> findCajasByAnteriorIdOptimized(Long cajaAnteriorId, Long sucId, String difEstado, Pageable pageable) {
        final List<PdvCaja> posiblesCajasAnteriores = buscarCajasPorId(cajaAnteriorId, sucId);

        if (posiblesCajasAnteriores.isEmpty()) {
            return new PageImpl<>(new ArrayList<>(), pageable, 0);
        }

        List<PdvCaja> resultadosTotales = new ArrayList<>();

        for (PdvCaja cajaAnterior : posiblesCajasAnteriores) {
            if (cajaAnterior.getMaletin() == null || cajaAnterior.getFechaCierre() == null) {
                continue;
            }

            Specification<PdvCaja> specSucesores = (root, query, cb) -> {
                List<Predicate> predicates = new ArrayList<>();
                predicates.add(cb.equal(root.get("maletin").get("id"), cajaAnterior.getMaletin().getId()));
                predicates.add(cb.isNotNull(root.get("conteoApertura")));
                predicates.add(cb.greaterThan(root.get("fechaApertura"), cajaAnterior.getFechaCierre()));
                query.orderBy(cb.asc(root.get("fechaApertura")));
                return cb.and(predicates.toArray(new Predicate[0]));
            };

            repository.findAll(specSucesores).stream()
                .peek(this::enriquecerConCajaAnterior)
                .filter(c -> cajaAnterior.getId().equals(c.getCajaAnteriorId()))
                .findFirst()
                .ifPresent(resultadosTotales::add);
        }
        
        if (difEstado != null) {
            resultadosTotales.removeIf(c -> !difEstado.equals(c.getEstadoDiferenciaConsecutiva()));
        }
        resultadosTotales.sort((a, b) -> b.getFechaApertura().compareTo(a.getFechaApertura()));

        int start = (int) pageable.getOffset();
        int end = Math.min((start + pageable.getPageSize()), resultadosTotales.size());
        List<PdvCaja> pageContent = start <= end ? resultadosTotales.subList(start, end) : new ArrayList<>();

        return new PageImpl<>(pageContent, pageable, resultadosTotales.size());
    }

    private List<PdvCaja> buscarCajasPorId(Long cajaId, Long sucId) {
        Specification<PdvCaja> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("id"), cajaId));
            if (sucId != null) {
                predicates.add(cb.equal(root.get("sucursalId"), sucId));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
        List<PdvCaja> cajas = repository.findAll(spec);
        return cajas;
    }

    /** A 2 decimales (HALF_UP); null, NaN e infinito pasan tal cual: BigDecimal.valueOf los rechaza. */
    static Double centavos(Double valor) {
        if (valor == null || valor.isNaN() || valor.isInfinite()) return valor;
        return java.math.BigDecimal.valueOf(valor).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
    }

    /** Un monto nulo cuenta como 0. */
    static double cero(Double valor) {
        return valor != null ? valor : 0.0;
    }
}
