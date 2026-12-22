package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.rrhh.*;
import com.franco.dev.domain.rrhh.enums.*;
import com.franco.dev.repository.rrhh.*;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.financiero.CajaVirtualService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.MovimientoCajaVirtualService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.builder.LiquidacionCalculator;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
@AllArgsConstructor
public class LiquidacionSueldoService extends CrudService<LiquidacionSueldo, LiquidacionSueldoRepository, Long> {

    /**
     * Liquidaciones de un funcionario en un estado, paginadas.
     *
     * El estado se filtra en la consulta y no despues: paginar y filtrar
     * luego devuelve paginas incompletas sin forma de distinguirlas del fin
     * de la lista.
     */
    public java.util.List<com.franco.dev.domain.rrhh.LiquidacionSueldo> findByFuncionarioIdAndEstado(
            Long funcionarioId,
            com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado estado,
            Integer page, Integer size) {
        int pagina = page != null && page >= 0 ? page : 0;
        int tamano = size != null && size > 0 ? size : 12;
        return repository.findByFuncionarioIdAndEstadoOrderByPeriodoDescIdDesc(
                funcionarioId, estado, org.springframework.data.domain.PageRequest.of(pagina, tamano));
    }


    private final LiquidacionSueldoRepository repository;
    private final LiquidacionItemRepository itemRepository;
    private final FuncionarioService funcionarioService;
    private final MonedaService monedaService;
    private final ConfiguracionRrhhService configuracionRrhhService;
    private final HoraExtraRepository horaExtraRepository;
    private final PenalizacionRepository penalizacionRepository;
    private final JustificativoRepository justificativoRepository;
    private final ValeRepository valeRepository;
    private final BonoRepository bonoRepository;
    private final AguinaldoRepository aguinaldoRepository;
    private final VacacionRepository vacacionRepository;
    private final VacacionVentaRepository vacacionVentaRepository;
    private final PrestamoRepository prestamoRepository;
    private final PrestamoCuotaRepository prestamoCuotaRepository;
    private final CajaVirtualService cajaVirtualService;
    private final MovimientoCajaVirtualService movimientoCajaVirtualService;
    private final UsuarioService usuarioService;
    private final com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository pagoSolicitudDetalleRepository;
    private final com.franco.dev.service.administrativo.JornadaService jornadaService;
    private final CreditoConvenioService creditoConvenioService;
    private final LiquidacionConceptoService liquidacionConceptoService;
    private final PlatformTransactionManager transactionManager;
    private final PrestamoCuotaDescuentoService prestamoCuotaDescuentoService;
    private final ValeCuotaDescuentoService valeCuotaDescuentoService;
    private final ItemProgramadoAplicacionService itemProgramadoAplicacionService;

    /**
     * Inyectado por campo a proposito: @AllArgsConstructor solo toma los final, y este no
     * puede serlo. Se usa en generarLote para vaciar el cache de primer nivel entre
     * funcionarios — ver el comentario ahi.
     */
    @javax.persistence.PersistenceContext
    private javax.persistence.EntityManager entityManager;

    private final com.franco.dev.service.financiero.ConversorMoneda conversorMoneda;

    @Override
    public LiquidacionSueldoRepository getRepository() {
        return repository;
    }

    /**
     * Autoservicio: el recibo es de una liquidacion PAGADA del funcionario de esa persona.
     *
     * ⚠️ Tiene que aceptar exactamente lo que lista RrhhMobileService.misRecibos (funcionario
     * por persona + PAGADA). Si uno cambia sin el otro, el mobile lista recibos que despues
     * no puede abrir.
     */
    public boolean esReciboPagadoDe(Long liquidacionId, Long personaId) {
        if (liquidacionId == null || personaId == null) return false;
        return repository.existsByIdAndEstadoAndFuncionarioPersonaId(
                liquidacionId, LiquidacionSueldoEstado.PAGADA, personaId);
    }

    public List<LiquidacionSueldo> findByFuncionarioId(Long funcionarioId) {
        return repository.findByFuncionarioIdOrderByPeriodoDesc(funcionarioId);
    }

    public List<LiquidacionSueldo> findByPeriodo(String periodo) {
        return repository.findByPeriodoOrderByIdAsc(periodo);
    }

    /** Padron del SaaS: toda lista paginada y filtrada en el backend. */
    public Page<LiquidacionSueldo> findPage(Long funcionarioId, String funcionarioNombre, String periodo,
                                            LiquidacionSueldoEstado estado, Pageable pageable) {
        return repository.findPage(funcionarioId, funcionarioNombre, periodo, estado, pageable);
    }

    /** Igual que {@link #findPage}, solo con funcionarios de las sucursales dadas (rol acotado). */
    public Page<LiquidacionSueldo> findPageEnSucursales(List<Long> sucursalIds, Long funcionarioId,
                                                        String funcionarioNombre, String periodo,
                                                        LiquidacionSueldoEstado estado, Pageable pageable) {
        return repository.findPageEnSucursales(sucursalIds, funcionarioId, funcionarioNombre, periodo, estado, pageable);
    }

    public List<LiquidacionItem> findItems(Long liquidacionId) {
        return itemRepository.findByLiquidacionIdOrderByIdAsc(liquidacionId);
    }

    // =====================================================================
    // Generacion del borrador (motor)
    // =====================================================================

    /**
     * Genera (o regenera) el borrador de la liquidacion de un funcionario para
     * un periodo 'YYYY-MM'. Preserva los items manuales; recalcula los
     * automaticos. Espejo del algoritmo de FRC Gourmet.
     */
    // OJO: esta anotacion solo aplica cuando el metodo se invoca desde afuera (por el
    // proxy de Spring). generarLote lo llama desde la misma clase, asi que ahi no rige:
    // el aislamiento por funcionario lo pone el TransactionTemplate de aquel metodo.
    @Transactional
    public LiquidacionSueldo generarBorrador(Long funcionarioId, String periodo, Long monedaId) {
        Funcionario f = funcionarioService.findById(funcionarioId).orElse(null);
        if (f == null) throw new GraphQLException("Funcionario no encontrado");
        if (periodo == null || !periodo.matches("\\d{4}-\\d{2}")) {
            throw new GraphQLException("Periodo invalido, se espera 'YYYY-MM'");
        }
        int anio = Integer.parseInt(periodo.substring(0, 4));
        int mes = Integer.parseInt(periodo.substring(5, 7));
        int diaCierre = configuracionRrhhService.getNumber("DIA_CIERRE_MES", new BigDecimal("31")).intValue();
        LocalDate[] rango = calcularRangoPeriodo(anio, mes, diaCierre);
        LocalDate inicio = rango[0];
        LocalDate fin = rango[1];

        LiquidacionSueldo liq = repository.findByFuncionarioIdAndPeriodo(funcionarioId, periodo).orElse(null);
        if (liq != null && (liq.getEstado() == LiquidacionSueldoEstado.APROBADA
                || liq.getEstado() == LiquidacionSueldoEstado.PAGADA)) {
            throw new GraphQLException("La liquidacion ya esta " + liq.getEstado() + ", no se puede regenerar");
        }
        List<LiquidacionItem> manuales = new ArrayList<>();
        if (liq == null) {
            liq = new LiquidacionSueldo();
            liq.setFuncionario(f);
            liq.setPeriodo(periodo);
            liq.setCreadoEn(LocalDateTime.now());
        } else {
            // preservar items manuales, borrar automaticos
            for (LiquidacionItem it : itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId())) {
                if (Boolean.TRUE.equals(it.getManual())) manuales.add(it);
                else itemRepository.deleteById(it.getId());
            }
        }
        liq.setFechaInicio(inicio);
        liq.setFechaFin(fin);
        liq.setEstado(LiquidacionSueldoEstado.BORRADOR);
        // Los pagos de RRHH son siempre en guaranies (Franco, 15/11): el monedaId del cliente se ignora.
        liq.setMoneda(monedaService.guarani());
        MonedaItemRrhh m = monedas(liq);
        BigDecimal salarioBase = calcularSalarioBase(f, inicio, fin);
        // salario_base sigue siendo el sueldo del funcionario, sin convertir: lo lee el resumen IPS.
        liq.setSalarioBase(salarioBase);
        liq = repository.save(liq);

        List<LiquidacionItem> items = new ArrayList<>(manuales);
        items.addAll(construirItemsAutomaticos(m, liq, f, salarioBase, inicio, fin, mes));
        // CREDITO_CONVENIO_CUOTA (DESC) — cuotas VENCIDAS de compras a credito del
        // funcionario, cobradas hasta donde alcanza el neto (tope por disponible; el
        // remanente cae al mes siguiente). Se arma AL FINAL, con los manuales ya sumados:
        // el convenio es el descuento elastico y no debe dejar el neto en negativo.
        items.addAll(itemsConvenio(m, liq, f, fin, items));

        // persistir items automaticos y recomputar totales
        for (LiquidacionItem it : items) {
            if (it.getId() == null) {
                it.setLiquidacion(liq);
                itemRepository.save(it);
            }
        }
        aplicarTotales(liq, items);
        liq = repository.save(liq);
        sincronizarRed(liq);
        return liq;
    }

    /**
     * Rango de fechas del período según el día de cierre de nómina configurado
     * (DIA_CIERRE_MES). Si el día de cierre es fin de mes (>=28) el período es el
     * mes calendario. Con un día menor (ej. 25) el período va del día siguiente
     * al cierre del mes anterior (26) al día de cierre del mes actual (25).
     */
    private LocalDate[] calcularRangoPeriodo(int anio, int mes, int diaCierre) {
        java.time.YearMonth ym = java.time.YearMonth.of(anio, mes);
        if (diaCierre >= 28) {
            return new LocalDate[]{ ym.atDay(1), ym.atEndOfMonth() };
        }
        LocalDate fin = ym.atDay(Math.min(diaCierre, ym.lengthOfMonth()));
        java.time.YearMonth prev = ym.minusMonths(1);
        LocalDate inicio = prev.atDay(Math.min(diaCierre + 1, prev.lengthOfMonth()));
        return new LocalDate[]{ inicio, fin };
    }

    /**
     * Salario base del período. Para jornaleros/diaristas: valor_jornal × días
     * trabajados (de las jornadas del período). Para mensuales: el sueldo fijo.
     */
    private BigDecimal calcularSalarioBase(Funcionario f, LocalDate inicio, LocalDate fin) {
        if (Boolean.TRUE.equals(f.getDiarista())) {
            // Las jornadas se registran contra la cuenta de LOGIN del empleado. Ese
            // login se resuelve por la persona compartida, NO por f.getUsuario()
            // (funcionario.usuario_id = "creado_por"), que apuntaria a las jornadas
            // de quien creo el registro y daria un salario base equivocado.
            Usuario login = f.getPersona() != null
                    ? usuarioService.findByPersonaId(f.getPersona().getId()) : null;
            int diasTrabajados = login != null
                    ? jornadaService.findByUsuarioIdAndFechaRange(login.getId(), inicio.toString(), fin.toString()).size()
                    : 0;
            BigDecimal valorJornal = f.getValorJornal() != null ? new BigDecimal(f.getValorJornal().toString()) : BigDecimal.ZERO;
            return com.franco.dev.service.rrhh.builder.JornaleroCalculator.calcularSalarioBase(valorJornal, diasTrabajados);
        }
        return f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
    }

    /**
     * {@code salarioBase} va en la moneda del funcionario, como todo lo que sale del sueldo (IPS, horas
     * extra, justificativos, aguinaldo, venta de vacaciones); {@code item} lo pasa a la de la liquidacion.
     */
    private List<LiquidacionItem> construirItemsAutomaticos(MonedaItemRrhh m, LiquidacionSueldo liq, Funcionario f,
                                                            BigDecimal salarioBase, LocalDate inicio,
                                                            LocalDate fin, int mes) {
        List<LiquidacionItem> items = new ArrayList<>();
        Long fid = f.getId();
        com.franco.dev.domain.financiero.Moneda mf = origen(f.getMoneda());

        // SALARIO_BASE (HABER)
        items.add(item(m, mf, liq, "SALARIO_BASE", "SALARIO BASE", salarioBase, LiquidacionItemTipo.HABER, null, null));

        // IPS_DESCUENTO (DESC) — solo si el funcionario aporta. El null se trata como
        // activo (mismo criterio que LiquidacionFinalService): solo un false explicito
        // en el legajo desactiva el descuento.
        if (!Boolean.FALSE.equals(f.getIpsActivo())) {
            BigDecimal ipsPct = configuracionRrhhService.getNumber("IPS_PORCENTAJE_FUNCIONARIO", new BigDecimal("9"));
            BigDecimal ips = salarioBase.multiply(ipsPct).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
            if (ips.signum() > 0) items.add(item(m, mf, liq, "IPS_DESCUENTO", "DESCUENTO IPS", ips, LiquidacionItemTipo.DESCUENTO, null, null));
        }

        // HORA_EXTRA (HABER)
        BigDecimal he = BigDecimal.ZERO;
        for (HoraExtra x : horaExtraRepository.findByFuncionarioIdAndFechaBetweenAndAnuladaFalse(fid, inicio, fin)) {
            if (x.getMontoCalculado() != null) he = he.add(x.getMontoCalculado());
        }
        if (he.signum() > 0) items.add(item(m, mf, liq, "HORA_EXTRA", "HORAS EXTRA", he, LiquidacionItemTipo.HABER, null, null));

        // PENALIZACION (DESC) — un item por penalizacion, no uno consolidado. Con un solo
        // item de "PENALIZACIONES" el funcionario recibe un monto sin poder saber de que
        // se le descuenta, y sin referenciaId el item no se puede rastrear hasta su origen.
        // La descripcion lleva "TIPO: descripcion" para que el recibo lo explique solo.
        for (Penalizacion p : penalizacionRepository.findByFuncionarioIdAndFechaBetweenAndAnuladaFalse(fid, inicio, fin)) {
            // Las amonestaciones no son plata: se registran y se cuentan, no se descuentan.
            if (p.getTipo() == PenalizacionTipo.ADVERTENCIA) continue;
            if (p.getMonto() == null || p.getMonto().signum() <= 0) continue;
            String desc = p.getTipo() != null ? p.getTipo().name() : "PENALIZACION";
            if (p.getDescripcion() != null && !p.getDescripcion().trim().isEmpty()) {
                desc = desc + ": " + p.getDescripcion().trim();
            }
            items.add(item(m, null, liq, "PENALIZACION", desc, p.getMonto(),
                    LiquidacionItemTipo.DESCUENTO, p.getId(), "PENALIZACION"));
        }

        // JUSTIFICATIVO_DESCUENTO (DESC) — dias justificados cuyo TIPO descuenta salario.
        // Cuanto descuenta cada tipo lo define el catalogo (MEDIO_DIA / DIA_COMPLETO),
        // asi que agregar un tipo nuevo no requiere tocar este calculo.
        BigDecimal diasMes = configuracionRrhhService.getNumber("DIAS_MES_PROMEDIO", new BigDecimal("30"));
        double diasDescontados = 0.0;
        for (Justificativo x : justificativoRepository
                .findByFuncionarioIdAndFechaBetweenOrderByFechaAsc(fid, inicio, fin)) {
            if (x.getTipo() == null || x.getTipo().getDescuentaSalario() == null) continue;
            diasDescontados += x.getTipo().getDescuentaSalario().factor();
        }
        if (diasDescontados > 0 && diasMes.signum() > 0) {
            BigDecimal salarioDiario = salarioBase.divide(diasMes, 2, RoundingMode.HALF_UP);
            BigDecimal descJust = salarioDiario
                    .multiply(BigDecimal.valueOf(diasDescontados))
                    .setScale(2, RoundingMode.HALF_UP);
            if (descJust.signum() > 0) {
                String detalle = "JUSTIFICATIVOS (" + (diasDescontados == Math.floor(diasDescontados)
                        ? String.valueOf((long) diasDescontados) : String.valueOf(diasDescontados)) + " DIA/S)";
                items.add(item(m, mf, liq, "JUSTIFICATIVO_DESCUENTO", detalle, descJust, LiquidacionItemTipo.DESCUENTO, null, null));
            }
        }

        // BONO_MANUAL (HABER) — bonos no anulados, sin liquidar, en el periodo
        for (Bono b : bonoRepository.findByFuncionarioIdOrderByFechaDesc(fid)) {
            if (Boolean.TRUE.equals(b.getAnulado())) continue;
            if (b.getLiquidacionId() != null) continue;
            if (b.getFecha() == null || b.getFecha().isBefore(inicio) || b.getFecha().isAfter(fin)) continue;
            items.add(item(m, null, liq, "BONO_MANUAL", "BONO " + (b.getTipo() != null ? b.getTipo() : ""),
                    b.getMonto() != null ? b.getMonto() : BigDecimal.ZERO, LiquidacionItemTipo.HABER, b.getId(), "BONO"));
        }

        // VALE_DESCUENTO / ADELANTO_DESCUENTO — vales CONFIRMADO sin liquidar
        for (Vale v : valeRepository.findByFuncionarioIdAndEstado(fid, ValeEstado.CONFIRMADO)) {
            if (v.getLiquidacionId() != null) continue;
            if (ValeService.tieneCuotas(v)) {
                // Vale en cuotas: una por periodo (las atrasadas tambien), nunca el vale entero.
                String codigo = Boolean.TRUE.equals(v.getEsAdelanto()) ? "ADELANTO_DESCUENTO" : "VALE_DESCUENTO";
                for (com.franco.dev.domain.rrhh.ValeCuota c
                        : valeCuotaDescuentoService.cuotasParaLiquidacion(v, fin, liq.getId())) {
                    items.add(item(m, origen(v.getMoneda()), liq, codigo, ValeCuotaDescuentoService.descripcion(v, c), c.getMonto(),
                            LiquidacionItemTipo.DESCUENTO, c.getId(), ValeService.REFERENCIA_CUOTA));
                }
                continue;
            }
            BigDecimal monto = v.getMonto() != null ? v.getMonto() : BigDecimal.ZERO;
            if (Boolean.TRUE.equals(v.getEsAdelanto())) {
                items.add(item(m, origen(v.getMoneda()), liq, "ADELANTO_DESCUENTO", "ADELANTO DE SUELDO", monto, LiquidacionItemTipo.DESCUENTO, v.getId(), "ADELANTO"));
            } else {
                items.add(item(m, origen(v.getMoneda()), liq, "VALE_DESCUENTO", "VALE", monto, LiquidacionItemTipo.DESCUENTO, v.getId(), "VALE"));
            }
        }

        // PRESTAMO_CUOTA (DESC) — cuotas pendientes con vencimiento <= fin
        for (Prestamo pr : prestamoRepository.findByFuncionarioIdOrderByFechaInicioDesc(fid)) {
            for (PrestamoCuota c : prestamoCuotaRepository.findByPrestamoIdOrderByNumeroAsc(pr.getId())) {
                boolean pendiente = c.getEstado() == PrestamoCuotaEstado.PENDIENTE
                        || c.getEstado() == PrestamoCuotaEstado.PARCIAL
                        || c.getEstado() == PrestamoCuotaEstado.VENCIDA;
                if (!pendiente) continue;
                if (c.getFechaVencimiento() == null || c.getFechaVencimiento().isAfter(fin)) continue;
                BigDecimal pend = (c.getMonto() != null ? c.getMonto() : BigDecimal.ZERO)
                        .subtract(c.getMontoPagado() != null ? c.getMontoPagado() : BigDecimal.ZERO);
                if (pend.signum() <= 0) continue;
                items.add(item(m, origen(pr.getMoneda()), liq, "PRESTAMO_CUOTA", "CUOTA #" + c.getNumero() + " PRESTAMO #" + pr.getId(),
                        pend, LiquidacionItemTipo.DESCUENTO, c.getId(), "CPP_CUOTA"));
            }
        }

        // AGUINALDO (HABER) — si es el mes de aguinaldo y esta APROBADO
        int mesAguinaldo = configuracionRrhhService.getNumber("MES_AGUINALDO", new BigDecimal("12")).intValue();
        if (mes == mesAguinaldo) {
            Optional<Aguinaldo> ag = aguinaldoRepository.findByFuncionarioIdAndAnio(fid, inicio.getYear());
            if (ag.isPresent() && ag.get().getEstado() == AguinaldoEstado.APROBADO && ag.get().getLiquidacionId() == null) {
                // Sin centavos: el mismo monto que se pagaría por tesorería (PagoRrhhTesoreriaService.montoAguinaldo).
                items.add(item(m, mf, liq, "AGUINALDO", "AGUINALDO",
                        com.franco.dev.service.financiero.PagoRrhhTesoreriaService.redondearAMoneda(ag.get().getMontoCalculado(), mf), LiquidacionItemTipo.HABER, ag.get().getId(), "AGUINALDO"));
            }
        }

        // VACACION_VENTA (HABER) — ventas de dias PENDIENTE
        for (Vacacion vac : vacacionRepository.findByFuncionarioIdOrderByAnioServicioDesc(fid)) {
            for (VacacionVenta venta : vacacionVentaRepository.findByVacacionIdOrderByFechaDesc(vac.getId())) {
                if (venta.getEstado() == VacacionVentaEstado.PENDIENTE && venta.getLiquidacionId() == null) {
                    items.add(item(m, mf, liq, "VACACION_VENTA", "VENTA DE VACACIONES", venta.getMonto(), LiquidacionItemTipo.HABER, venta.getId(), "VACACION_VENTA"));
                }
            }
        }

        // ITEM_PROGRAMADO — items cargados desde otra liquidacion para este periodo. Antes del convenio:
        // el tope del credito tiene que verlos, si no el neto podria quedar negativo.
        for (LiquidacionItemProgramado p : itemProgramadoAplicacionService.paraLiquidacion(fid, liq.getPeriodo(), liq.getId())) {
            items.add(itemProgramado(m, liq, p));
        }
        // El convenio no se arma aca: va en generarBorrador, despues de sumar los manuales.
        return items;
    }

    /** Las cuotas de convenio que entran con el neto que dejan {@code items} (tope por disponible). */
    private List<LiquidacionItem> itemsConvenio(MonedaItemRrhh m, LiquidacionSueldo liq, Funcionario f, LocalDate fin,
                                                List<LiquidacionItem> items) {
        List<LiquidacionItem> out = new ArrayList<>();
        BigDecimal disponible = disponibleParaConvenio(items);
        Long personaId = f.getPersona() != null ? f.getPersona().getId() : null;
        LocalDateTime finVenc = fin.atTime(23, 59, 59);
        for (CreditoConvenioService.CobroCuota cc :
                creditoConvenioService.planificar(personaId, finVenc, disponible, liq.getId(), null)) {
            String desc = "CUOTA CREDITO - venta #" + (cc.ventaCredito != null ? cc.ventaCredito.getId() : "?")
                    + (cc.parcial ? " (parcial)" : "");
            // Las cuotas de venta a credito son en guaranies.
            LiquidacionItem it = item(m, monedaService.guarani(), liq, "CREDITO_CONVENIO_CUOTA", desc, cc.monto,
                    LiquidacionItemTipo.DESCUENTO, cc.cuota.getId(), "CREDITO_CONVENIO_CUOTA");
            it.setReferenciaSucursalId(cc.cuota.getSucursalId());
            it.setReferenciaEstadoPrevio(cc.ventaCredito != null && cc.ventaCredito.getEstado() != null
                    ? cc.ventaCredito.getEstado().name() : null);
            out.add(it);
            disponible = disponible.subtract(cc.monto);
        }
        // #746 F4 v2: consumos en otras empresas de la red (ventas VIGENTE), después de las cuotas propias. Un renglón por par.
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null) {
            // Reintegros (HABER) de ventas ya descontadas que se anularon o bajaron: suman al neto antes de descontar.
            for (com.franco.dev.convenio.VentaRedDescuentos.Linea l : red.reintegros(f.getId(), "MENSUAL", liq.getId())) {
                out.add(item(m, monedaService.guarani(), liq, com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO_REINTEGRO,
                        l.descripcion, l.monto, LiquidacionItemTipo.HABER, l.parId, com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO_REINTEGRO));
                disponible = disponible.add(l.monto);
            }
            for (com.franco.dev.convenio.VentaRedDescuentos.Linea l :
                    red.planificar(f.getId(), liq.getPeriodo(), disponible, "MENSUAL", liq.getId())) {
                out.add(item(m, monedaService.guarani(), liq, com.franco.dev.convenio.VentaRedDescuentos.CODIGO,
                        l.descripcion, l.monto, LiquidacionItemTipo.DESCUENTO, l.parId, com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO));
            }
        }
        return out;
    }

    /**
     * Vuelve a armar solo las cuotas de convenio de un BORRADOR despues de cambiarle un item sin regenerarlo
     * (agregar o quitar un programado): el convenio es el descuento elastico y su tope depende del neto. Sin
     * esto, un descuento nuevo podia dejar el neto negativo. No toca el resto de los items (ni sus ediciones).
     */
    private void rearmarConvenio(MonedaItemRrhh m, LiquidacionSueldo liq) {
        List<LiquidacionItem> resto = new ArrayList<>();
        for (LiquidacionItem it : itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId())) {
            if ("CREDITO_CONVENIO_CUOTA".equals(it.getReferenciaTipo())
                    || com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO.equals(it.getReferenciaTipo())
                    || com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO_REINTEGRO.equals(it.getReferenciaTipo())) itemRepository.deleteById(it.getId());
            else resto.add(it);
        }
        if (liq.getFuncionario() == null || liq.getFechaFin() == null) return;
        for (LiquidacionItem it : itemsConvenio(m, liq, liq.getFuncionario(), liq.getFechaFin(), resto)) {
            itemRepository.save(it);
        }
        sincronizarRed(liq);
    }

    /** #746 F4 v2: deja los descuentos de la red (anexo, DESCUENTO_APLICADO/REVERTIDO) iguales a los ítems guardados. */
    private void sincronizarRed(LiquidacionSueldo liq) {
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red == null || liq.getFuncionario() == null) return;
        List<java.util.Map<String, Object>> renglones = new ArrayList<>();
        boolean reintegro = false;
        for (LiquidacionItem it : itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId())) {
            if (com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO_REINTEGRO.equals(it.getReferenciaTipo())) reintegro = true;
            if (!com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO.equals(it.getReferenciaTipo())) continue;
            java.util.Map<String, Object> r = new java.util.HashMap<>();
            r.put("par_id", it.getReferenciaId());
            r.put("monto", it.getMonto());
            r.put("item_id", it.getId());
            renglones.add(r);
        }
        red.sincronizar("MENSUAL", liq.getId(), liq.getFuncionario().getId(), liq.getPeriodo(), renglones, reintegro);
    }

    /** #746 F4 v2: al anular, la empresa del funcionario avisa que esos descuentos ya no valen (vuelve a ocupar crédito). */
    private void revertirRed(LiquidacionSueldo liq) {
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null) red.revertir("MENSUAL", liq.getId(), "LIQUIDACION_ANULADA");
    }

    /** Neto disponible para cobrar convenio = Σ HABER − Σ DESCUENTO de los items ya armados. */
    private BigDecimal disponibleParaConvenio(List<LiquidacionItem> items) {
        BigDecimal haberes = BigDecimal.ZERO;
        BigDecimal descuentos = BigDecimal.ZERO;
        for (LiquidacionItem it : items) {
            BigDecimal m = it.getMonto() != null ? it.getMonto() : BigDecimal.ZERO;
            if (it.getTipo() == LiquidacionItemTipo.HABER) haberes = haberes.add(m);
            else if (it.getTipo() == LiquidacionItemTipo.DESCUENTO) descuentos = descuentos.add(m);
        }
        BigDecimal disp = haberes.subtract(descuentos);
        return disp.signum() > 0 ? disp : BigDecimal.ZERO;
    }

    /** Item con {@code monto} en {@code origen} (null = la moneda de la liquidacion), ya convertido. */
    private LiquidacionItem item(MonedaItemRrhh m, com.franco.dev.domain.financiero.Moneda origen,
                                 LiquidacionSueldo liq, String codigo, String desc, BigDecimal monto,
                                 LiquidacionItemTipo tipo, Long refId, String refTipo) {
        LiquidacionItem it = item(liq, codigo, desc, monto, tipo, refId, refTipo);
        aplicar(it, m.cotizar(it.getMonto(), origen, RoundingMode.HALF_UP));
        return it;
    }

    private static void aplicar(LiquidacionItem it, MonedaItemRrhh.Cotizado c) {
        it.setMoneda(c.moneda);
        it.setMontoMoneda(c.montoMoneda);
        it.setCotizacion(c.cotizacion);
        it.setMonto(c.monto);
    }

    /**
     * La conversion de los items de {@code liq}. Una liquidacion sin moneda (las hay viejas) toma la de la
     * empresa, el mismo respaldo que tesoreria al pagarla, y queda guardada asi.
     */
    /**
     * Moneda de un origen que TIENE campo de moneda (funcionario, vale, prestamo, liquidacion de origen) pero
     * lo dejo vacio: nacio en la de la empresa, el mismo respaldo que tesoreria. No es lo mismo que un origen
     * sin moneda propia (bono, penalizacion, manual), que va en la del documento (null en cotizar).
     */
    private com.franco.dev.domain.financiero.Moneda origen(com.franco.dev.domain.financiero.Moneda m) {
        return m != null ? m : monedaService.empresa();
    }

    private MonedaItemRrhh monedas(LiquidacionSueldo liq) {
        if (liq.getMoneda() == null) liq.setMoneda(monedaService.guarani());
        return new MonedaItemRrhh(conversorMoneda, liq.getMoneda(), LocalDateTime.now());
    }

    private LiquidacionItem item(LiquidacionSueldo liq, String codigo, String desc, BigDecimal monto,
                                 LiquidacionItemTipo tipo, Long refId, String refTipo) {
        LiquidacionItem it = new LiquidacionItem();
        it.setLiquidacion(liq);
        it.setCodigo(codigo);
        it.setDescripcion(desc);
        it.setMonto(monto != null ? monto : BigDecimal.ZERO);
        it.setTipo(tipo);
        it.setReferenciaId(refId);
        it.setReferenciaTipo(refTipo);
        it.setManual(false);
        return it;
    }

    private void aplicarTotales(LiquidacionSueldo liq, List<LiquidacionItem> items) {
        LiquidacionCalculator.Totales t = LiquidacionCalculator.calcular(items);
        liq.setTotalHaberes(t.getTotalHaberes());
        liq.setTotalDescuentos(t.getTotalDescuentos());
        liq.setTotalNeto(t.getTotalNeto());
    }

    // =====================================================================
    // Items manuales
    // =====================================================================

    /**
     * Agrega un item cargado a mano.
     *
     * <p>El concepto sale del catalogo {@code rrhh.liquidacion_concepto} y define tanto el
     * codigo (que el recibo usa para la columna Operacion) como el signo. El {@code tipo}
     * que mande el cliente se IGNORA cuando hay concepto: si el signo se pudiera mandar
     * aparte, un bug de UI o una llamada GraphQL directa podria crear un descuento
     * marcado como haber. La unica fuente de verdad es {@code esHaber} del catalogo.</p>
     *
     * <p>Sin concepto se mantiene el camino viejo (HABER_MANUAL / DESCUENTO_MANUAL segun
     * el tipo recibido), para no romper clientes que todavia no mandan el concepto.</p>
     */
    @Transactional
    public LiquidacionItem agregarItemManual(Long liquidacionId, String descripcion, BigDecimal monto,
                                             LiquidacionItemTipo tipo, Long liquidacionConceptoId) {
        LiquidacionSueldo liq = repository.findById(liquidacionId)
                .orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) {
            throw new GraphQLException("Solo se pueden agregar items en estado BORRADOR");
        }

        ItemManualResuelto r = resolverItemManual(descripcion, tipo, liquidacionConceptoId);

        LiquidacionItem it = new LiquidacionItem();
        it.setLiquidacion(liq);
        it.setCodigo(r.codigo);
        it.setDescripcion(r.descripcion);
        it.setMonto(monto != null ? monto : BigDecimal.ZERO);
        it.setTipo(r.tipo);
        it.setManual(true);
        aplicar(it, monedas(liq).cotizar(it.getMonto(), null, RoundingMode.HALF_UP));
        it = itemRepository.save(it);
        aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liquidacionId));
        repository.save(liq);
        return it;
    }

    /** Código, signo y descripción de un ítem cargado a mano (o programado para otro periodo). */
    public static final class ItemManualResuelto {
        public final String codigo;
        public final LiquidacionItemTipo tipo;
        public final String descripcion;

        ItemManualResuelto(String codigo, LiquidacionItemTipo tipo, String descripcion) {
            this.codigo = codigo;
            this.tipo = tipo;
            this.descripcion = descripcion;
        }
    }

    /**
     * Con concepto del catálogo, el signo sale de {@code esHaber} e ignora el {@code tipo} recibido; sin
     * concepto, el camino viejo (HABER_MANUAL / DESCUENTO_MANUAL según el tipo).
     */
    public ItemManualResuelto resolverItemManual(String descripcion, LiquidacionItemTipo tipo,
                                                 Long liquidacionConceptoId) {
        String desc = descripcion != null ? descripcion.toUpperCase().trim() : null;
        if (liquidacionConceptoId != null) {
            LiquidacionConcepto concepto = liquidacionConceptoService.findById(liquidacionConceptoId)
                    .orElseThrow(() -> new GraphQLException("Concepto de liquidacion no encontrado"));
            if (Boolean.FALSE.equals(concepto.getActivo())) {
                throw new GraphQLException("El concepto " + concepto.getCodigo() + " esta inactivo");
            }
            LiquidacionItemTipo signo = Boolean.FALSE.equals(concepto.getEsHaber())
                    ? LiquidacionItemTipo.DESCUENTO : LiquidacionItemTipo.HABER;
            // Sin texto libre, la descripcion del catalogo alcanza para que el recibo se explique.
            if (desc == null || desc.isEmpty()) desc = concepto.getDescripcion();
            return new ItemManualResuelto(concepto.getCodigo(), signo, desc);
        }
        LiquidacionItemTipo signo = tipo != null ? tipo : LiquidacionItemTipo.DESCUENTO;
        return new ItemManualResuelto(signo == LiquidacionItemTipo.HABER ? "HABER_MANUAL" : "DESCUENTO_MANUAL",
                signo, desc);
    }

    /**
     * El ítem de un programado no se edita ni se elimina desde la liquidación: eliminado, el programado
     * quedaría PENDIENTE con un periodo que ya pasó; editado, el pago se rechazaría por monto distinto.
     */
    private static void exigirNoProgramado(LiquidacionItem it) {
        if (LiquidacionItemProgramado.REFERENCIA_TIPO.equals(it.getReferenciaTipo())) {
            throw new GraphQLException("Este item viene de un item programado: anulalo desde Items programados"
                    + " (y volvé a programarlo si cambia el monto)");
        }
    }

    /** El ítem automático que aplica un programado en la liquidación de su periodo. */
    private LiquidacionItem itemProgramado(MonedaItemRrhh m, LiquidacionSueldo liq, LiquidacionItemProgramado p) {
        // El programado no tiene moneda: esta en la de la liquidacion donde se programo.
        com.franco.dev.domain.financiero.Moneda origen = p.getOrigenLiquidacionId() == null ? null
                : repository.findById(p.getOrigenLiquidacionId()).map(l -> origen(l.getMoneda())).orElse(null);
        return item(m, origen, liq, p.getCodigo(), p.getDescripcion(), p.getMonto(), p.getTipo(), p.getId(),
                LiquidacionItemProgramado.REFERENCIA_TIPO);
    }

    /**
     * Agrega en el acto un programado a la liquidación BORRADOR de su periodo, que ya existía cuando se
     * programó. Mismo ítem que arma {@code construirItemsAutomaticos} ({@code manual=false}): si fuera
     * manual, regenerar el borrador lo conservaría y además lo volvería a construir.
     */
    @Transactional
    public void agregarItemProgramado(LiquidacionSueldo liq, LiquidacionItemProgramado p) {
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) {
            throw new GraphQLException("La liquidacion de " + liq.getPeriodo() + " ya esta " + liq.getEstado());
        }
        List<LiquidacionItem> items = itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId());
        boolean yaEsta = items.stream().anyMatch(it -> LiquidacionItemProgramado.REFERENCIA_TIPO.equals(it.getReferenciaTipo())
                && p.getId().equals(it.getReferenciaId()));
        if (yaEsta) return;
        MonedaItemRrhh m = monedas(liq);
        itemRepository.save(itemProgramado(m, liq, p));
        rearmarConvenio(m, liq);
        aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId()));
        repository.save(liq);
    }

    /** Saca de un BORRADOR el ítem de un programado que se anula, y recalcula los totales. */
    @Transactional
    public void quitarItemProgramado(Long liquidacionId, Long programadoId) {
        LiquidacionSueldo liq = repository.findById(liquidacionId)
                .orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) {
            throw new GraphQLException("La liquidacion #" + liquidacionId + " ya esta " + liq.getEstado());
        }
        for (LiquidacionItem it : itemRepository.findByLiquidacionIdOrderByIdAsc(liquidacionId)) {
            if (LiquidacionItemProgramado.REFERENCIA_TIPO.equals(it.getReferenciaTipo())
                    && programadoId.equals(it.getReferenciaId())) {
                itemRepository.deleteById(it.getId());
            }
        }
        rearmarConvenio(monedas(liq), liq);
        aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liquidacionId));
        repository.save(liq);
    }

    @Transactional
    public Boolean eliminarItem(Long itemId) {
        LiquidacionItem it = itemRepository.findById(itemId).orElse(null);
        if (it == null) return false;
        LiquidacionSueldo liq = it.getLiquidacion();
        if (liq != null && liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) {
            throw new GraphQLException("Solo se pueden eliminar items en estado BORRADOR");
        }
        exigirNoProgramado(it);
        itemRepository.deleteById(itemId);
        if (liq != null) {
            aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId()));
            repository.save(liq);
        }
        return true;
    }

    /**
     * Edita cualquier item (auto o manual) en BORRADOR — "todo es negociable".
     * Registra auditoría (editado/quién/cuándo) y guarda el monto original en la
     * primera edición. El total se recalcula desde los items.
     */
    @Transactional
    public LiquidacionItem editarItem(Long itemId, String descripcion, BigDecimal monto, LiquidacionItemTipo tipo, Long usuarioId) {
        LiquidacionItem it = itemRepository.findById(itemId)
                .orElseThrow(() -> new GraphQLException("Item no encontrado"));
        LiquidacionSueldo liq = it.getLiquidacion();
        if (liq == null) throw new GraphQLException("Item sin liquidación asociada");
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) {
            throw new GraphQLException("Solo se pueden editar items en estado BORRADOR");
        }
        exigirNoProgramado(it);
        if (!Boolean.TRUE.equals(it.getEditado())) it.setMontoOriginal(it.getMonto());
        if (descripcion != null) it.setDescripcion(descripcion.toUpperCase());
        // El cliente manda el monto aunque solo cambie la descripcion: recalcular el del origen desde un monto
        // ya redondeado lo correria (Gs 100.000 -> R$ 68,97 -> Gs 100.007) y trabaria el pago de la cuota.
        if (monto != null && (it.getMonto() == null || monto.compareTo(it.getMonto()) != 0)) {
            it.setMonto(monto);
            if (it.getMontoMoneda() != null) {
                it.setMontoMoneda(MonedaItemRrhh.aOrigen(monto, it.getCotizacion(), it.getMoneda()));
            }
        }
        if (tipo != null) it.setTipo(tipo);
        it.setEditado(true);
        it.setEditadoEn(LocalDateTime.now());
        if (usuarioId != null) it.setEditadoPor(usuarioService.findById(usuarioId).orElse(null));
        it = itemRepository.save(it);
        aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId()));
        repository.save(liq);
        return it;
    }

    // =====================================================================
    // Estados
    // =====================================================================

    @Transactional
    public LiquidacionSueldo aprobar(Long id, Long aprobadoPorId) {
        return aprobar(id, aprobadoPorId, false);
    }

    /** La aprobación del día 1: sin persona que apruebe, queda marcada y pide «Revisado» para pagarse. */
    @Transactional
    public LiquidacionSueldo aprobarAutomatica(Long id) {
        return aprobar(id, null, true);
    }

    private LiquidacionSueldo aprobar(Long id, Long aprobadoPorId, boolean automatica) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) throw new GraphQLException("Solo se aprueba desde BORRADOR");
        // Aprobada con neto negativo no se puede pagar ni cerrar: sus vales no se marcan
        // DESCONTADO y el borrador del mes siguiente los vuelve a descontar (issue #515).
        exigirNetoNoNegativo(liq);
        liq.setEstado(LiquidacionSueldoEstado.APROBADA);
        liq.setFechaAprobacion(LocalDateTime.now());
        liq.setAprobacionAutomatica(automatica);
        if (aprobadoPorId != null) liq.setAprobadoPor(usuarioService.findById(aprobadoPorId).orElse(null));
        // Red de convenios (16/12): el descuento se avisa al aprobar; la vendedora devuelve el crédito ahí.
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null) red.avisarAprobacion("MENSUAL", liq.getId());
        return repository.save(liq);
    }

    /**
     * Neto negativo = los descuentos superan a los haberes: el funcionario le debe a la empresa y
     * no hay nada que pagarle. Lo comparten aprobar, pagar y el pago por tesoreria.
     */
    public static void exigirNetoNoNegativo(LiquidacionSueldo liq) {
        BigDecimal neto = liq.getTotalNeto() != null ? liq.getTotalNeto() : BigDecimal.ZERO;
        if (neto.signum() < 0) {
            throw new GraphQLException("La liquidacion #" + liq.getId() + " tiene neto negativo ("
                    + neto.toPlainString() + "): los descuentos superan a los haberes, no hay nada que pagar."
                    + " Corrija los items o pase el saldo al mes siguiente con un item programado.");
        }
    }

    /**
     * Sin la marca de RRHH no se paga la que aprobó el sistema (16/12/2026): el día 1 se aprueban todas solas para
     * liberar el crédito, y la revisión queda como este paso aparte. La aprobada a mano ya la revisó quien la aprobó.
     * Lo comparten pagar y el pago por tesorería.
     */
    public static void exigirRevisada(LiquidacionSueldo liq) {
        if (Boolean.TRUE.equals(liq.getAprobacionAutomatica()) && liq.getRevisadoEn() == null) {
            throw new GraphQLException("La liquidacion #" + liq.getId() + " no esta revisada por RRHH:"
                    + " falta marcarla como revisada antes de pagarla.");
        }
    }

    /** RRHH marca la liquidación APROBADA como revisada (queda quién y cuándo). */
    @Transactional
    public LiquidacionSueldo marcarRevisada(Long id, Usuario usuario) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.APROBADA) throw new GraphQLException("Solo se marca como revisada una APROBADA");
        liq.setRevisadoEn(LocalDateTime.now());
        liq.setRevisadoPor(usuario);
        return repository.save(liq);
    }

    @Transactional
    public LiquidacionSueldo desmarcarRevisada(Long id) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.APROBADA) throw new GraphQLException("Solo se desmarca una APROBADA");
        liq.setRevisadoEn(null);
        liq.setRevisadoPor(null);
        return repository.save(liq);
    }

    /**
     * Vuelve a armar las cuotas de convenio y la red de un BORRADOR (lo usa la aprobación automática del día 1: un
     * borrador armado a mitad de mes no tiene las compras posteriores). No toca los demás ítems.
     */
    @Transactional
    public LiquidacionSueldo rearmarConvenioDe(Long id) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.BORRADOR) throw new GraphQLException("Solo se rearma un BORRADOR");
        rearmarConvenio(monedas(liq), liq);
        aplicarTotales(liq, itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId()));
        return repository.save(liq);
    }

    @Transactional
    public LiquidacionSueldo volverBorrador(Long id) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.APROBADA) throw new GraphQLException("Solo se retrocede desde APROBADA");
        liq.setEstado(LiquidacionSueldoEstado.BORRADOR);
        liq.setFechaAprobacion(null);
        liq.setAprobadoPor(null);
        liq.setAprobacionAutomatica(false);
        liq.setRevisadoEn(null);
        liq.setRevisadoPor(null);
        // Vuelve a borrador: se retira el aviso y la vendedora vuelve a ocupar el crédito.
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null) red.retirarAviso("MENSUAL", liq.getId(), "VUELTA_A_BORRADOR");
        return repository.save(liq);
    }

    /**
     * Paga una liquidacion APROBADA: egreso real del neto en la Caja Mayor +
     * y aplica los efectos cruzados de cada
     * item (vale DESCONTADO, cuota PAGADA, aguinaldo/venta PAGADO, bono ligado).
     */
    @Transactional
    public LiquidacionSueldo pagar(Long id, Long cajaVirtualId) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.APROBADA) throw new GraphQLException("Solo se paga una liquidacion APROBADA");
        // Sin este corte el egreso se postea con la cantidad negada (EGRESO entra por
        // abs().negate()) y termina sacando de la caja justamente la plata que habria que cobrar.
        exigirNetoNoNegativo(liq);
        exigirRevisada(liq);

        // Antes de mover plata: si una cuota descontada se cobro por caja despues de generar el borrador,
        // el neto ya la trae descontada y pagar la cobraria dos veces (issue #300). Toma las cuotas con
        // lock antes que el saldo de caja.
        prestamoCuotaDescuentoService.validarLiquidacion(liq.getId());
        valeCuotaDescuentoService.validarLiquidacion(liq.getId());
        itemProgramadoAplicacionService.validarLiquidacion(liq.getId());

        CajaVirtual caja = cajaVirtualService.findById(cajaVirtualId)
                .orElseThrow(() -> new GraphQLException("Caja Mayor no encontrada"));
        MovimientoCajaVirtual mov = new MovimientoCajaVirtual();
        mov.setCajaVirtual(caja);
        mov.setTipoMovimiento(CajaVirtualTipoMovimiento.EGRESO);
        mov.setCantidad(liq.getTotalNeto() != null ? liq.getTotalNeto().doubleValue() : 0.0);
        mov.setMoneda(liq.getMoneda());
        mov.setReferenciaId(liq.getId());
        mov.setOrigenTipo(OrigenMovimientoTipo.RRHH_LIQUIDACION_SUELDO);
        mov.setOrigenId(liq.getId());
        mov.setDescripcion("PAGO SALARIO " + liq.getPeriodo() + " - LIQ #" + liq.getId());
        mov.setActivo(true);
        mov = movimientoCajaVirtualService.registrarMovimiento(mov);
        liq.setCajaVirtualId(cajaVirtualId);
        liq.setMovimientoCajaVirtualId(mov.getId());

        // Hasta 2026-07 aca se escribia un MovimientoPersonas. Se desvinculo: la tabla
        // resulto write-only (nadie la lee) y mezclaba criterios de signo. Ver issue #159.

        aplicarEfectosCruzados(liq, true);

        liq.setEstado(LiquidacionSueldoEstado.PAGADA);
        liq.setFechaPago(LocalDateTime.now());
        return repository.save(liq);
    }

    /**
     * Anula una liquidacion PAGADA: contra-asiento AJUSTE en la caja y
     * reversion total de los efectos cruzados.
     */
    @Transactional
    public LiquidacionSueldo anular(Long id) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() == LiquidacionSueldoEstado.ANULADA) return liq;
        // Pagada desde el hub de tesoreria: la plata salio por un evento de pago (caja, banco o cheque)
        // y la caja que tiene linkeada es la del movimiento consolidado de ese evento. Revertirla aca
        // dejaba el pago vivo (y anularlo despues revertia dos veces), y sin caja (banco/cheque) no
        // revertia nada. Se anula junto con su pago, en AnulacionPagoRrhhService.
        if (liq.getEstado() == LiquidacionSueldoEstado.PAGADA && liq.getSolicitudPagoId() != null) {
            throw new GraphQLException("La liquidacion #" + liq.getId() + " se pago desde tesoreria:"
                    + " hay que anularla junto con su pago");
        }
        if (liq.getEstado() == LiquidacionSueldoEstado.PAGADA && liq.getCajaVirtualId() != null) {
            if (liq.getMovimientoCajaVirtualId() == null) {
                throw new GraphQLException("La liquidacion #" + liq.getId() + " esta pagada contra una caja"
                        + " pero no tiene movimiento asociado: no se puede revertir sin dejar la caja descuadrada.");
            }
            // La reversa la arma tesoreria, que recalcula el efecto del movimiento original y lo
            // niega. Armar el AJUSTE a mano copiando el neto solo revierte cuando el neto es
            // positivo: con neto negativo vuelve a descontar en vez de devolver.
            movimientoCajaVirtualService.revertirMovimiento(liq.getMovimientoCajaVirtualId(),
                    "ANULACION LIQUIDACION #" + liq.getId(), liq.getUsuario());
            aplicarEfectosCruzados(liq, false);
        }
        revertirRed(liq);
        liq.setRevisadoEn(null);
        liq.setRevisadoPor(null);
        liq.setEstado(LiquidacionSueldoEstado.ANULADA);
        return repository.save(liq);
    }


    /**
     * true si esta obligacion de pago pertenece a un liquidacionsueldo. Lo usa el motor de pago para
     * saber que concepto esta pagando y etiquetar el movimiento de caja con su origen real.
     */
    @Transactional(readOnly = true)
    public boolean tieneSolicitud(Long solicitudPagoId) {
        return solicitudPagoId != null && repository.findBySolicitudPagoId(solicitudPagoId) != null;
    }

    /**
     * Espejo de {@code ValeService.sincronizarDesdeSolicitudPago}: lo llama el motor de pago
     * tanto al pagar como al anular un evento, cuando la liquidacion se paga desde el hub de
     * la caja en vez de con {@link #pagar}.
     *
     * <p>Solicitud CONCLUIDA ⇒ la liquidacion queda PAGADA, se linkean caja + movimiento y se
     * aplican los efectos cruzados de los items (vale DESCONTADO, cuota PAGADA, aguinaldo
     * PAGADO...). <b>No postea nada en caja</b>: el movimiento ya lo genero el motor de pago.
     * Cualquier otro estado (se anulo el pago) ⇒ vuelve a APROBADA y los efectos se revierten.</p>
     */
    @Transactional
    public void sincronizarDesdeSolicitudPago(com.franco.dev.domain.operaciones.SolicitudPago sp) {
        if (sp == null || sp.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) return;
        LiquidacionSueldo liq = repository.findBySolicitudPagoId(sp.getId());
        if (liq == null || liq.getEstado() == LiquidacionSueldoEstado.ANULADA) return;

        boolean pagado = sp.getEstado() == com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado.CONCLUIDO;
        LiquidacionSueldoEstado destino = pagado ? LiquidacionSueldoEstado.PAGADA : LiquidacionSueldoEstado.APROBADA;
        if (liq.getEstado() == destino) return;   // idempotente: el motor puede reentrar

        if (pagado) {
            // Linkear el movimiento de caja del pago (un pago 100% bancario o con cheque no
            // genera fila de caja: en ese caso los ids quedan nulos, que es correcto).
            for (com.franco.dev.domain.financiero.PagoSolicitudDetalle d
                    : pagoSolicitudDetalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(sp.getId())) {
                if (Boolean.TRUE.equals(d.getAnulado())) continue;
                if (d.getMovimientoCajaVirtualId() != null) {
                    liq.setMovimientoCajaVirtualId(d.getMovimientoCajaVirtualId());
                    liq.setCajaVirtualId(d.getCajaVirtualId());
                    break;
                }
            }
            liq.setFechaPago(LocalDateTime.now());
        } else if (sp.getMontoPagado() == null || sp.getMontoPagado().signum() <= 0) {
            // Solo se sueltan los links cuando NO queda plata aplicada. Si la obligacion quedo
            // PARCIAL (se pago en dos eventos y se anulo uno solo), parte del dinero sigue
            // fuera de la caja: borrar la referencia al movimiento perderia su rastro.
            liq.setMovimientoCajaVirtualId(null);
            liq.setCajaVirtualId(null);
            liq.setFechaPago(null);
        }
        aplicarEfectosCruzados(liq, pagado);
        liq.setEstado(destino);
        repository.save(liq);
    }

    /**
     * Anula una liquidacion PAGADA desde tesoreria cuyo pago ya no esta vivo (todos sus detalles
     * anulados sin que la liquidacion se sincronizara). No hay plata que devolver: solo se revierten
     * los efectos cruzados. Sin esto quedaria trabada: {@link #anular} la rechaza y no hay pago que anular.
     */
    @Transactional
    public LiquidacionSueldo anularSinPagoVivo(Long id) {
        LiquidacionSueldo liq = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion no encontrada"));
        if (liq.getEstado() != LiquidacionSueldoEstado.PAGADA || liq.getSolicitudPagoId() == null) {
            throw new GraphQLException("La liquidacion #" + id + " no esta pagada desde tesoreria");
        }
        aplicarEfectosCruzados(liq, false);
        revertirRed(liq);
        liq.setCajaVirtualId(null);
        liq.setMovimientoCajaVirtualId(null);
        liq.setFechaPago(null);
        liq.setEstado(LiquidacionSueldoEstado.ANULADA);
        return repository.save(liq);
    }

    /** Aplica (pagar=true) o revierte (pagar=false) los efectos cruzados de los items. */
    private void aplicarEfectosCruzados(LiquidacionSueldo liq, boolean pagar) {
        for (LiquidacionItem it : itemRepository.findByLiquidacionIdOrderByIdAsc(liq.getId())) {
            String tipo = it.getReferenciaTipo();
            Long refId = it.getReferenciaId();
            if (tipo == null || refId == null) continue;
            switch (tipo) {
                case "VALE":
                case "ADELANTO":
                    valeRepository.findById(refId).ifPresent(v -> {
                        v.setEstado(pagar ? ValeEstado.DESCONTADO : ValeEstado.CONFIRMADO);
                        v.setLiquidacionId(pagar ? liq.getId() : null);
                        valeRepository.save(v);
                    });
                    break;
                case PrestamoCuotaDescuentoService.REFERENCIA_CUOTA:
                    // Con lock, actualiza tambien el prestamo y, al revertir, recalcula el estado (issue #300).
                    if (pagar) prestamoCuotaDescuentoService.aplicar(refId, it.montoEnOrigen());
                    else prestamoCuotaDescuentoService.revertir(refId, it.montoEnOrigen());
                    break;
                case ValeService.REFERENCIA_CUOTA:
                    if (pagar) valeCuotaDescuentoService.aplicarLiquidacion(refId, it.montoEnOrigen(), liq.getId());
                    else valeCuotaDescuentoService.revertirLiquidacion(refId, liq.getId());
                    break;
                case LiquidacionItemProgramado.REFERENCIA_TIPO:
                    if (pagar) itemProgramadoAplicacionService.aplicarLiquidacion(refId, it.montoEnOrigen(), liq.getId());
                    else itemProgramadoAplicacionService.revertirLiquidacion(refId, liq.getId());
                    break;
                case "AGUINALDO":
                    aguinaldoRepository.findById(refId).ifPresent(a -> {
                        a.setEstado(pagar ? AguinaldoEstado.PAGADO : AguinaldoEstado.APROBADO);
                        a.setLiquidacionId(pagar ? liq.getId() : null);
                        aguinaldoRepository.save(a);
                    });
                    break;
                case "VACACION_VENTA":
                    vacacionVentaRepository.findById(refId).ifPresent(vv -> {
                        vv.setEstado(pagar ? VacacionVentaEstado.PAGADO : VacacionVentaEstado.PENDIENTE);
                        vv.setLiquidacionId(pagar ? liq.getId() : null);
                        vacacionVentaRepository.save(vv);
                    });
                    break;
                case "BONO":
                    bonoRepository.findById(refId).ifPresent(b -> {
                        b.setLiquidacionId(pagar ? liq.getId() : null);
                        bonoRepository.save(b);
                    });
                    break;
                case "CREDITO_CONVENIO_CUOTA":
                    // El cobro (parcial/total) ya quedo registrado por el propio item.
                    // Solo reconciliamos el estado del VentaCredito: FINALIZADO si quedo
                    // saldado; al anular, se restaura el estado previo si vuelve a deber.
                    creditoConvenioService.reconciliarPorCuota(refId, it.getReferenciaSucursalId(),
                            pagar ? null : it.getReferenciaEstadoPrevio(),
                            pagar ? null : liq.getId(), null);
                    break;
                default:
                    break;
            }
        }
        // Red de convenios: el aviso sale al aprobar. Al pagar se reasegura (idempotente, cubre las aprobadas antes de
        // este cambio). Si el pago se deshace y vuelve a APROBADA el aviso se mantiene; si se anula, lo retira revertirRed.
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null && pagar) red.avisarAprobacion("MENSUAL", liq.getId());
    }

    /** Genera borradores para todos los funcionarios activos en un periodo. */
    public int generarMes(String periodo, Long monedaId) {
        return generarLote(null, periodo, monedaId);
    }

    /**
     * Genera (o regenera) borradores del periodo. Si funcionarioIds es null o vacio,
     * corre para todos los activos; si no, solo para los indicados. Los que ya estan
     * APROBADA/PAGADA se saltean en silencio (generarBorrador tira, se ignora).
     */
    public int generarLote(List<Long> funcionarioIds, String periodo, Long monedaId) {
        List<Long> objetivo = new ArrayList<>();
        if (funcionarioIds == null || funcionarioIds.isEmpty()) {
            for (Funcionario f : funcionarioService.findAll2()) {
                if (Boolean.TRUE.equals(f.getActivo())) objetivo.add(f.getId());
            }
        } else {
            for (Long id : funcionarioIds) {
                funcionarioService.findById(id).ifPresent(f -> objetivo.add(f.getId()));
            }
        }

        // Una transaccion por funcionario, no una sola para el lote entero: el catch de
        // abajo se traga el fallo de un funcionario para seguir con los demas, y
        // compartiendo transaccion ese fallo puede marcar rollback-only y tumbar tambien a
        // los que ya se procesaron bien.
        //
        // Va con TransactionTemplate y no con @Transactional(REQUIRES_NEW) sobre
        // generarBorrador: la llamada de abajo es self-invocation (mismo bean), no pasa
        // por el proxy de Spring y la anotacion se ignoraria en silencio.
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        int n = 0;
        // Sin cotizacion no hay liquidacion correcta posible: esos se avisan al final, no se tragan como
        // los APROBADA/PAGADA (que se saltean a proposito).
        java.util.Map<String, Integer> sinCotizacion = new java.util.LinkedHashMap<>();
        for (Long id : objetivo) {
            try {
                tx.execute(status -> {
                    // Vaciar el cache de primer nivel ANTES de cada funcionario. La
                    // transaccion nueva no alcanza: la app corre con
                    // OpenEntityManagerInViewFilter (FrancoSystemsApplication.OpenFilter) y
                    // sin spring.jpa.open-in-view=false, asi que hay un EntityManager atado
                    // al hilo para toda la request. JpaTransactionManager.doBegin lo
                    // reutiliza en vez de crear uno nuevo, y sin este clear el findById de
                    // generarBorrador devolveria el Funcionario que el loop de arriba ya
                    // cargo — con el sueldo viejo si cambio despues de esa lectura.
                    entityManager.clear();
                    return generarBorrador(id, periodo, monedaId);
                });
                n++;
            } catch (MonedaItemRrhh.CotizacionFaltante e) {
                sinCotizacion.merge(e.getMessage(), 1, Integer::sum);
            } catch (Exception ignored) {
            }
        }
        if (!sinCotizacion.isEmpty()) {
            StringBuilder msg = new StringBuilder("Se generaron " + n + " liquidaciones. Quedaron sin generar: ");
            sinCotizacion.forEach((motivo, cant) -> msg.append(cant).append(" (").append(motivo).append("); "));
            throw new GraphQLException(msg.append("cargue la cotizacion y vuelva a generar.").toString());
        }
        return n;
    }
}
