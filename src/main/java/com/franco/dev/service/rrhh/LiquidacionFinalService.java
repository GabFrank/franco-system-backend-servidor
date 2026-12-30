package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.CajaVirtual;
import com.franco.dev.domain.financiero.MovimientoCajaVirtual;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.enums.CajaVirtualTipoMovimiento;
import com.franco.dev.domain.financiero.enums.OrigenMovimientoTipo;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.rrhh.LiquidacionFinal;
import com.franco.dev.domain.rrhh.LiquidacionFinalItem;
import com.franco.dev.domain.rrhh.LiquidacionItemProgramado;
import com.franco.dev.domain.rrhh.LiquidacionSueldo;
import com.franco.dev.domain.rrhh.Penalizacion;
import com.franco.dev.domain.rrhh.Prestamo;
import com.franco.dev.domain.rrhh.PrestamoCuota;
import com.franco.dev.domain.rrhh.Vacacion;
import com.franco.dev.domain.rrhh.Vale;
import com.franco.dev.graphql.rrhh.input.LiquidacionFinalGenerarInput;
import com.franco.dev.service.rrhh.dto.LiquidacionFinalPreview;
import com.franco.dev.domain.rrhh.enums.LiquidacionFinalConcepto;
import com.franco.dev.domain.rrhh.enums.LiquidacionFinalEstado;
import com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo;
import com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado;
import com.franco.dev.domain.rrhh.enums.MotivoEgreso;
import com.franco.dev.domain.rrhh.enums.PrestamoCuotaEstado;
import com.franco.dev.domain.rrhh.enums.ValeEstado;
import com.franco.dev.repository.financiero.VentaCreditoRepository;
import com.franco.dev.repository.rrhh.PenalizacionRepository;
import com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository;
import com.franco.dev.repository.rrhh.LiquidacionFinalRepository;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import com.franco.dev.repository.rrhh.PrestamoCuotaRepository;
import com.franco.dev.repository.rrhh.PrestamoRepository;
import com.franco.dev.repository.rrhh.VacacionRepository;
import com.franco.dev.repository.rrhh.ValeRepository;
import com.franco.dev.service.CrudService;
import com.franco.dev.service.financiero.CajaVirtualService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.MovimientoCajaVirtualService;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.FuncionarioService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.rrhh.builder.LiquidacionFinalCalculator;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.franco.dev.utilitarios.DateUtils.stringToDate;

@Service
@AllArgsConstructor
public class LiquidacionFinalService extends CrudService<LiquidacionFinal, LiquidacionFinalRepository, Long> {

    private final LiquidacionFinalRepository repository;
    private final com.franco.dev.repository.financiero.PagoSolicitudDetalleRepository pagoSolicitudDetalleRepository;
    private final LiquidacionFinalItemRepository itemRepository;
    private final FuncionarioService funcionarioService;
    private final LiquidacionSueldoRepository liquidacionSueldoRepository;
    private final VacacionRepository vacacionRepository;
    private final ConfiguracionRrhhService configuracionRrhhService;
    private final CajaVirtualService cajaVirtualService;
    private final MovimientoCajaVirtualService movimientoCajaVirtualService;
    private final MonedaService monedaService;
    private final UsuarioService usuarioService;
    private final ValeRepository valeRepository;
    private final PrestamoRepository prestamoRepository;
    private final PrestamoCuotaRepository prestamoCuotaRepository;
    private final ClienteService clienteService;
    private final VentaCreditoRepository ventaCreditoRepository;
    private final PenalizacionRepository penalizacionRepository;
    private final CreditoConvenioService creditoConvenioService;
    private final com.franco.dev.repository.rrhh.AguinaldoRepository aguinaldoRepository;
    private final BaseRemunerativaService baseRemunerativaService;
    private final PrestamoCuotaDescuentoService prestamoCuotaDescuentoService;
    private final ValeCuotaDescuentoService valeCuotaDescuentoService;
    private final ItemProgramadoAplicacionService itemProgramadoAplicacionService;
    private final LiquidacionItemProgramadoService itemProgramadoService;
    private final com.franco.dev.service.financiero.ConversorMoneda conversorMoneda;

    @Override
    public LiquidacionFinalRepository getRepository() {
        return repository;
    }

    public List<LiquidacionFinal> findByFuncionarioId(Long funcionarioId) {
        return repository.findByFuncionarioIdOrderByCreadoEnDesc(funcionarioId);
    }

    public List<LiquidacionFinalItem> findItems(Long liquidacionFinalId) {
        return itemRepository.findByLiquidacionFinalIdOrderByIdAsc(liquidacionFinalId);
    }

    /**
     * Genera (o regenera) el borrador de finiquito de un funcionario. Idempotente:
     * si ya existe un BORRADOR lo reusa; nunca toca APROBADA/PAGADA.
     */
    @Transactional
    public LiquidacionFinal generarBorrador(LiquidacionFinalGenerarInput in) {
        if (in == null || in.getFuncionarioId() == null) throw new GraphQLException("Datos insuficientes para generar el finiquito");
        Long funcionarioId = in.getFuncionarioId();
        MotivoEgreso motivo = in.getMotivoEgreso();
        Funcionario f = funcionarioService.findById(funcionarioId)
                .orElseThrow(() -> new GraphQLException("Funcionario no encontrado"));

        // Fecha de ingreso: override del diálogo o la del funcionario.
        LocalDate ingreso = in.getFechaIngreso() != null ? parseLocalDate(in.getFechaIngreso())
                : (f.getFechaIngreso() != null ? f.getFechaIngreso().toLocalDate() : null);
        LocalDate egreso = in.getFechaEgreso() != null ? parseLocalDate(in.getFechaEgreso())
                : egresoPorDefecto(f);
        LocalDate corte = corteDelPeriodo(funcionarioId, ingreso, egreso);

        // Overrides opcionales del diálogo (antes de generar). Si no vienen, se auto-calculan.
        BigDecimal salarioPromedio = in.getSalarioBase() != null ? in.getSalarioBase() : calcularSalarioPromedio(f);
        int diasNoGozados = in.getDiasVacaciones() != null ? Math.max(0, in.getDiasVacaciones()) : calcularDiasVacacionesNoGozadas(funcionarioId, corte);
        BigDecimal aguinaldoProporcional = in.getAguinaldo() != null ? in.getAguinaldo() : calcularAguinaldoProporcional(f, egreso, corte, ingreso);
        BigDecimal diasPorAnio = configuracionRrhhService.getNumber("INDEMNIZACION_DIAS_POR_ANIO", new BigDecimal("15"));
        int minDiasIndemnizacion = configuracionRrhhService.getNumber("INDEMNIZACION_ANTIGUEDAD_MIN_DIAS", new BigDecimal("90")).intValue();
        int diasMes = configuracionRrhhService.getNumber("DIAS_MES_PROMEDIO", new BigDecimal("30")).intValue();
        int diasAnio = configuracionRrhhService.getNumber("DIAS_ANIO_ANTIGUEDAD", new BigDecimal("365")).intValue();

        // Preaviso: días override o según tramo de antigüedad (configurable).
        int aniosAnt = LiquidacionFinalCalculator.antiguedad(ingreso, egreso, diasMes, diasAnio).getAnios();
        int preavisoDias = in.getPreavisoDias() != null ? Math.max(0, in.getPreavisoDias()) : diasPreavisoPorTramo(aniosAnt);
        boolean otorgado = Boolean.TRUE.equals(in.getPreavisoOtorgado());

        LiquidacionFinalCalculator.Resultado r = LiquidacionFinalCalculator.calcular(
                ingreso, egreso, motivo, salarioPromedio, diasNoGozados, aguinaldoProporcional, diasPorAnio,
                minDiasIndemnizacion, diasMes, diasAnio, preavisoDias, otorgado);

        LiquidacionFinal lf = repository
                .findFirstByFuncionarioIdAndEstadoOrderByCreadoEnDesc(funcionarioId, LiquidacionFinalEstado.BORRADOR)
                .orElseGet(LiquidacionFinal::new);

        lf.setFuncionario(f);
        lf.setFechaEgreso(egreso);
        lf.setMotivoEgreso(motivo);
        lf.setAntiguedadDias((int) r.getAntiguedad().getDias());
        lf.setAntiguedadMeses(r.getAntiguedad().getMeses());
        lf.setAntiguedadAnios(r.getAntiguedad().getAnios());
        lf.setSalarioPromedio(salarioPromedio);
        lf.setIndemnizacionAplica(r.isIndemnizacionAplica());
        lf.setIndemnizacionMonto(r.getIndemnizacionMonto());
        lf.setDiasVacacionesNoGozadas(r.getDiasNoGozados());
        lf.setMontoVacacionesNoGozadas(r.getMontoVacacionesNoGozadas());
        lf.setAguinaldoProporcional(r.getAguinaldoProporcional());
        lf.setPreavisoOtorgado(otorgado);
        lf.setPreavisoDias(r.isPreavisoAplica() ? r.getPreavisoDias() : preavisoDias);
        lf.setPreavisoMonto(r.getPreavisoMonto());
        lf.setPreavisoEsDescuento(r.isPreavisoEsDescuento());
        lf.setTotalLiquidado(r.getTotalLiquidado());
        // Los pagos de RRHH son siempre en guaranies (Franco, 15/11): el monedaId del cliente se ignora.
        lf.setMoneda(monedaService.guarani());
        lf.setEstado(LiquidacionFinalEstado.BORRADOR);
        if (lf.getCreadoEn() == null) lf.setCreadoEn(LocalDateTime.now());
        MonedaItemRrhh m = monedas(lf);
        lf = repository.save(lf);

        // reconstruir items automáticos
        if (lf.getId() != null) {
            for (LiquidacionFinalItem old : itemRepository.findByLiquidacionFinalIdOrderByIdAsc(lf.getId())) {
                itemRepository.deleteById(old.getId());
            }
        }
        List<LiquidacionFinalItem> items = new ArrayList<>();
        // Salario del mes (días trabajados no liquidados) — base sueldo mensual del funcionario.
        BigDecimal sueldoMensual = f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
        int diasTrabajadosMes = in.getDiasTrabajadosMes() != null ? Math.max(0, in.getDiasTrabajadosMes()) : diasTrabajadosDelMes(ingreso, egreso);
        BigDecimal salarioDelMes = salarioPorDiasTrabajados(sueldoMensual, diasTrabajadosMes, diasMes);
        if (salarioDelMes.signum() > 0) {
            items.add(en(m, origen(f.getMoneda()), item(lf, LiquidacionFinalConcepto.SALARIO_MES,
                    "SALARIO DEL MES (" + diasTrabajadosMes + " DIAS TRABAJADOS)", salarioDelMes)));
        }
        // El salario del mes sale del sueldo (moneda del funcionario); el resto de los haberes, de la base
        // remunerativa o del dialogo, ya en la del finiquito (sin conversion: ver el plan, fuera de alcance).
        BigDecimal salarioDelMesDoc = m.cotizar(salarioDelMes, origen(f.getMoneda()), RoundingMode.HALF_UP).monto;
        if (r.isIndemnizacionAplica() && r.getIndemnizacionMonto().signum() > 0) {
            items.add(en(m, null, item(lf, LiquidacionFinalConcepto.INDEMNIZACION,
                    "INDEMNIZACION POR DESPIDO INJUSTIFICADO", r.getIndemnizacionMonto())));
        }
        // Preaviso HABER (despido injustificado sin preaviso otorgado).
        if (r.isPreavisoAplica() && !r.isPreavisoEsDescuento() && r.getPreavisoMonto().signum() > 0) {
            items.add(en(m, null, item(lf, LiquidacionFinalConcepto.PREAVISO,
                    "PREAVISO NO OTORGADO (" + r.getPreavisoDias() + " DIAS)", r.getPreavisoMonto())));
        }
        if (r.getMontoVacacionesNoGozadas().signum() > 0) {
            items.add(en(m, null, item(lf, LiquidacionFinalConcepto.VACACIONES_NO_GOZADAS,
                    "VACACIONES NO GOZADAS (" + r.getDiasNoGozados() + " DIAS)", r.getMontoVacacionesNoGozadas())));
        }
        if (r.getAguinaldoProporcional().signum() > 0) {
            items.add(en(m, null, item(lf, LiquidacionFinalConcepto.AGUINALDO_PROPORCIONAL,
                    "AGUINALDO PROPORCIONAL", r.getAguinaldoProporcional())));
        }
        for (LiquidacionFinalItem it : items) itemRepository.save(it);

        // Preaviso DESCUENTO (renuncia sin preaviso otorgado): ½ del tramo.
        if (r.isPreavisoAplica() && r.isPreavisoEsDescuento() && r.getPreavisoMonto().signum() > 0) {
            LiquidacionFinalItem pre = new LiquidacionFinalItem();
            pre.setLiquidacionFinal(lf);
            pre.setConcepto(LiquidacionFinalConcepto.PREAVISO);
            pre.setDescripcion("PREAVISO NO OTORGADO (" + r.getPreavisoDias() + " DIAS, DESCUENTO 1/2)");
            pre.setMonto(r.getPreavisoMonto());
            pre.setTipo(LiquidacionItemTipo.DESCUENTO);
            pre.setManual(false);
            pre.setEditado(false);
            pre.setReferenciaTipo("PREAVISO");
            itemRepository.save(en(m, null, pre));
        }

        // Descuentos automáticos del funcionario (IPS, vales, cuotas, convenio, penalizaciones),
        // cada uno activable/desactivable desde el diálogo (default: todos activos).
        // Base del IPS: el salario del mes ya prorrateado por dias trabajados, mas las
        // vacaciones no gozadas (causadas y proporcionales, que calcularDiasVacacionesNoGozadas
        // ya suma juntas) mas el aguinaldo proporcional.
        //
        // Antes era salarioPromedio: un mes entero de haberes promediado sobre 6 meses, sin
        // prorratear por los dias que la persona efectivamente trabajo en el mes de egreso, y
        // sin las vacaciones ni el aguinaldo que se le pagan en el mismo acto.
        BigDecimal ipsBase = in.getIpsBase() != null
                ? in.getIpsBase()
                : baseIpsFiniquito(salarioDelMesDoc, r.getMontoVacacionesNoGozadas(), r.getAguinaldoProporcional());
        // IPS: override del diálogo, o por defecto según ipsActivo del funcionario.
        boolean descontarIps = in.getDescontarIps() != null ? in.getDescontarIps() : !Boolean.FALSE.equals(f.getIpsActivo());
        boolean cobrarVales = in.getCobrarVales() == null || in.getCobrarVales();
        boolean cobrarConvenios = in.getCobrarConvenios() == null || in.getCobrarConvenios();
        boolean cobrarPrestamos = in.getCobrarPrestamos() == null || in.getCobrarPrestamos();
        boolean descontarPenal = in.getDescontarPenalizaciones() == null || in.getDescontarPenalizaciones();
        agregarDescuentosAutomaticos(m, lf, f, ipsBase, ingreso, egreso, descontarIps, cobrarVales, cobrarConvenios, cobrarPrestamos, descontarPenal);

        // El total sigue a los items (fuente única de verdad para la edición negociada).
        recalcularTotal(lf);
        return lf;
    }

    /** Preview de los valores auto-calculados, para precargar el diálogo sin persistir. */
    public LiquidacionFinalPreview previewDefaults(Long funcionarioId, LocalDate fechaEgreso) {
        Funcionario f = funcionarioService.findById(funcionarioId)
                .orElseThrow(() -> new GraphQLException("Funcionario no encontrado"));
        LocalDate ingreso = f.getFechaIngreso() != null ? f.getFechaIngreso().toLocalDate() : null;
        LocalDate egreso = fechaEgreso != null ? fechaEgreso : egresoPorDefecto(f);
        LocalDate corte = corteDelPeriodo(funcionarioId, ingreso, egreso);
        int diasMes = configuracionRrhhService.getNumber("DIAS_MES_PROMEDIO", new BigDecimal("30")).intValue();
        int diasAnio = configuracionRrhhService.getNumber("DIAS_ANIO_ANTIGUEDAD", new BigDecimal("365")).intValue();
        LiquidacionFinalCalculator.Antiguedad ant = LiquidacionFinalCalculator.antiguedad(ingreso, egreso, diasMes, diasAnio);
        BigDecimal salarioPromedio = calcularSalarioPromedio(f);
        BigDecimal aguinaldo = calcularAguinaldoProporcional(f, egreso, corte, ingreso);
        int diasVac = calcularDiasVacacionesNoGozadas(funcionarioId, corte);
        int preavisoDias = diasPreavisoPorTramo(ant.getAnios());
        // IPS: por defecto se descuenta salvo que el funcionario tenga ipsActivo=false explícito.
        boolean ipsActivo = !Boolean.FALSE.equals(f.getIpsActivo());
        // Salario del mes: días trabajados = día del mes del egreso; base = sueldo mensual.
        BigDecimal sueldoBase = f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
        int diasTrabajadosMes = diasTrabajadosDelMes(ingreso, egreso);
        BigDecimal salarioDelMes = salarioPorDiasTrabajados(sueldoBase, diasTrabajadosMes, diasMes);
        // El monto de las vacaciones no lo traia el preview: solo los dias. Sin el, el
        // dialogo no puede precargar la base del IPS, que es justamente donde entran.
        BigDecimal montoVac = LiquidacionFinalCalculator.montoVacaciones(salarioPromedio, diasVac, diasMes);
        BigDecimal ipsBase = baseIpsFiniquito(salarioDelMes, montoVac, aguinaldo);
        return new LiquidacionFinalPreview(
                ingreso != null ? ingreso.toString() : null,
                ant.getAnios(), (int) ant.getDias(), salarioPromedio, sueldoBase, diasTrabajadosMes, salarioDelMes,
                aguinaldo, diasVac, montoVac, preavisoDias, ipsBase, ipsActivo,
                corte != null ? corte.toString() : null);
    }

    /**
     * Egreso del finiquito anterior de un reincorporado, o null si no hay. El periodo nuevo empieza en
     * {@code ingreso}, asi que tiene que ser posterior: si no, se le pagaria otra vez lo ya liquidado.
     */
    private LocalDate corteDelPeriodo(Long funcionarioId, LocalDate ingreso, LocalDate egreso) {
        LocalDate corte = repository.ultimoEgresoLiquidado(funcionarioId);
        if (corte != null && (ingreso == null || !ingreso.isAfter(corte))) {
            throw new GraphQLException("El funcionario ya tiene un finiquito hasta el "
                    + corte.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                    + ". Si se reincorporó, actualizá la fecha de ingreso en su legajo.");
        }
        if (ingreso != null && egreso.isBefore(ingreso)) {
            throw new GraphQLException("La fecha de egreso es anterior al ingreso del funcionario ("
                    + ingreso.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")) + ").");
        }
        return corte;
    }

    /** true si el funcionario se reincorporo despues de este finiquito. */
    static boolean esDePeriodoAnterior(LiquidacionFinal lf, Funcionario f) {
        return lf.getFechaEgreso() != null && f.getFechaIngreso() != null
                && lf.getFechaEgreso().isBefore(f.getFechaIngreso().toLocalDate());
    }

    /** El egreso cargado en el legajo, salvo que sea de antes de su ingreso (reincorporado): entonces hoy. */
    private static LocalDate egresoPorDefecto(Funcionario f) {
        return f.getFechaEgreso() != null && !egresoVencido(f) ? f.getFechaEgreso().toLocalDate() : LocalDate.now();
    }

    private static boolean egresoVencido(Funcionario f) {
        return f.getFechaIngreso() != null
                && f.getFechaEgreso().toLocalDate().isBefore(f.getFechaIngreso().toLocalDate());
    }

    /** Baja definitiva al pagar. Pagar tarde el finiquito de un periodo anterior no da de baja al reincorporado. */
    private void darDeBaja(LiquidacionFinal lf) {
        Funcionario f = lf.getFuncionario();
        if (f == null || esDePeriodoAnterior(lf, f)) return;
        f.setActivo(false);
        if (lf.getFechaEgreso() != null && (f.getFechaEgreso() == null || egresoVencido(f)))
            f.setFechaEgreso(lf.getFechaEgreso().atStartOfDay());
        funcionarioService.save(f);
    }

    /** Dias del mes de egreso, desde el ingreso si fue ese mismo mes. */
    private static int diasTrabajadosDelMes(LocalDate ingreso, LocalDate egreso) {
        boolean mismoMes = ingreso != null && !ingreso.isAfter(egreso) && YearMonth.from(ingreso).equals(YearMonth.from(egreso));
        return mismoMes ? egreso.getDayOfMonth() - ingreso.getDayOfMonth() + 1 : egreso.getDayOfMonth();
    }

    /**
     * Base sobre la que se calcula el IPS del finiquito.
     *
     * <p>Los tres componentes se pagan en el mismo acto, asi que los tres aportan. El
     * aguinaldo entra por decision expresa (2026-08-21); si en algun momento contabilidad
     * define que esta exento, se saca de aca y de ningun otro lado.</p>
     */
    private BigDecimal baseIpsFiniquito(BigDecimal salarioDelMes, BigDecimal vacaciones, BigDecimal aguinaldo) {
        BigDecimal base = salarioDelMes != null ? salarioDelMes : BigDecimal.ZERO;
        if (vacaciones != null) base = base.add(vacaciones);
        if (aguinaldo != null) base = base.add(aguinaldo);
        return base;
    }

    /** Salario por días trabajados: (sueldo / diasMes) × días, guaraníes enteros. */
    private BigDecimal salarioPorDiasTrabajados(BigDecimal sueldo, int dias, int diasMes) {
        if (sueldo == null || dias <= 0) return BigDecimal.ZERO;
        return sueldo.multiply(new BigDecimal(dias))
                .divide(new BigDecimal(diasMes > 0 ? diasMes : 30), 0, RoundingMode.HALF_UP);
    }

    private LocalDate parseLocalDate(String s) {
        if (s == null || s.isBlank()) return null;
        java.time.LocalDateTime d = stringToDate(s);
        return d != null ? d.toLocalDate() : null;
    }

    /** Días de preaviso según tramo de antigüedad (configurables). */
    private int diasPreavisoPorTramo(int anios) {
        if (anios < 1) return configuracionRrhhService.getNumber("PREAVISO_DIAS_HASTA_1A", new BigDecimal("30")).intValue();
        if (anios < 5) return configuracionRrhhService.getNumber("PREAVISO_DIAS_1_5A", new BigDecimal("45")).intValue();
        if (anios < 10) return configuracionRrhhService.getNumber("PREAVISO_DIAS_5_10A", new BigDecimal("60")).intValue();
        return configuracionRrhhService.getNumber("PREAVISO_DIAS_MAS_10A", new BigDecimal("90")).intValue();
    }

    private LiquidacionFinalItem item(LiquidacionFinal lf, LiquidacionFinalConcepto concepto, String desc, BigDecimal monto) {
        LiquidacionFinalItem it = new LiquidacionFinalItem();
        it.setLiquidacionFinal(lf);
        it.setConcepto(concepto);
        it.setDescripcion(desc);
        it.setMonto(monto);
        it.setTipo(LiquidacionItemTipo.HABER);
        it.setManual(false);
        it.setEditado(false);
        return it;
    }

    /** El item con su monto en {@code origen} (null = la moneda del finiquito), pasado a la del finiquito. */
    private static LiquidacionFinalItem en(MonedaItemRrhh m, com.franco.dev.domain.financiero.Moneda origen,
                                           LiquidacionFinalItem it) {
        aplicar(it, m.cotizar(it.getMonto(), origen, RoundingMode.HALF_UP));
        return it;
    }

    private static void aplicar(LiquidacionFinalItem it, MonedaItemRrhh.Cotizado c) {
        it.setMoneda(c.moneda);
        it.setMontoMoneda(c.montoMoneda);
        it.setCotizacion(c.cotizacion);
        it.setMonto(c.monto);
    }

    /** La conversion de los items del finiquito. Sin moneda (ni la del funcionario), la de la empresa. */
    /**
     * Moneda de un origen que TIENE campo de moneda (funcionario, vale, prestamo, liquidacion de origen) pero
     * lo dejo vacio: nacio en la de la empresa, el mismo respaldo que tesoreria. No es lo mismo que un origen
     * sin moneda propia (bono, penalizacion, manual), que va en la del documento (null en cotizar).
     */
    private com.franco.dev.domain.financiero.Moneda origen(com.franco.dev.domain.financiero.Moneda m) {
        return m != null ? m : monedaService.empresa();
    }

    private MonedaItemRrhh monedas(LiquidacionFinal lf) {
        if (lf.getMoneda() == null) lf.setMoneda(monedaService.guarani());
        return new MonedaItemRrhh(conversorMoneda, lf.getMoneda(), LocalDateTime.now());
    }

    /** Ítem DESCUENTO automático (obligaciones del funcionario). refTipo/refId permiten saldar al pagar. */
    private LiquidacionFinalItem descItem(LiquidacionFinal lf, String desc, BigDecimal monto, Long refId, String refTipo) {
        LiquidacionFinalItem it = new LiquidacionFinalItem();
        it.setLiquidacionFinal(lf);
        it.setConcepto(LiquidacionFinalConcepto.MANUAL);
        it.setDescripcion(desc);
        it.setMonto(monto);
        it.setTipo(LiquidacionItemTipo.DESCUENTO);
        it.setManual(false);
        it.setEditado(false);
        it.setReferenciaId(refId);
        it.setReferenciaTipo(refTipo);
        return it;
    }

    /**
     * Descuentos automáticos del funcionario al salir (mismas obligaciones que la
     * liquidación mensual): IPS (sobre ipsBase), vales/adelantos, cuotas de préstamo
     * pendientes, crédito por convenio y penalizaciones. Cada bloque es activable
     * desde el diálogo. Se agregan como ítems DESCUENTO editables; el total los resta
     * vía recalcularTotal().
     */
    private void agregarDescuentosAutomaticos(MonedaItemRrhh m, LiquidacionFinal lf, Funcionario f, BigDecimal ipsBase, LocalDate ingreso, LocalDate egreso,
                                              boolean descontarIps, boolean cobrarVales, boolean cobrarConvenios,
                                              boolean cobrarPrestamos, boolean descontarPenalizaciones) {
        Long fid = f.getId();

        // IPS (parte del funcionario) — % sobre la base indicada (default salario promedio).
        // Solo si corresponde (funcionario con IPS o forzado desde el diálogo).
        if (descontarIps) {
            BigDecimal ipsPct = configuracionRrhhService.getNumber("IPS_PORCENTAJE_FUNCIONARIO", new BigDecimal("9"));
            BigDecimal base = ipsBase != null ? ipsBase : BigDecimal.ZERO;
            BigDecimal ips = base.multiply(ipsPct).divide(new BigDecimal("100"), 0, RoundingMode.HALF_UP);
            if (ips.signum() > 0) {
                itemRepository.save(en(m, null, descItem(lf, "DESCUENTO IPS", ips, null, "IPS")));
            }
        }

        // Vales / adelantos CONFIRMADO sin liquidar.
        if (cobrarVales) {
            for (Vale v : valeRepository.findByFuncionarioIdAndEstado(fid, ValeEstado.CONFIRMADO)) {
                if (ValeService.tieneCuotas(v)) {
                    // Vale en cuotas: todas las que falten, cada una con su item; nunca el vale entero.
                    for (com.franco.dev.domain.rrhh.ValeCuota c : valeCuotaDescuentoService.cuotasParaFiniquito(v, lf.getId())) {
                        itemRepository.save(en(m, origen(v.getMoneda()), descItem(lf, ValeCuotaDescuentoService.descripcion(v, c), c.getMonto(),
                                c.getId(), ValeService.REFERENCIA_CUOTA)));
                    }
                    continue;
                }
                BigDecimal monto = v.getMonto() != null ? v.getMonto() : BigDecimal.ZERO;
                if (monto.signum() <= 0) continue;
                if (Boolean.TRUE.equals(v.getEsAdelanto())) {
                    itemRepository.save(en(m, origen(v.getMoneda()), descItem(lf, "ADELANTO DE SUELDO", monto, v.getId(), "ADELANTO")));
                } else {
                    itemRepository.save(en(m, origen(v.getMoneda()), descItem(lf, "VALE", monto, v.getId(), "VALE")));
                }
            }
        }

        // Cuotas de préstamo pendientes/parciales/vencidas.
        if (cobrarPrestamos) {
            for (Prestamo pr : prestamoRepository.findByFuncionarioIdOrderByFechaInicioDesc(fid)) {
                for (PrestamoCuota c : prestamoCuotaRepository.findByPrestamoIdOrderByNumeroAsc(pr.getId())) {
                    boolean pendiente = c.getEstado() == PrestamoCuotaEstado.PENDIENTE
                            || c.getEstado() == PrestamoCuotaEstado.PARCIAL
                            || c.getEstado() == PrestamoCuotaEstado.VENCIDA;
                    if (!pendiente) continue;
                    BigDecimal monto = c.getMonto() != null ? c.getMonto() : BigDecimal.ZERO;
                    BigDecimal pagado = c.getMontoPagado() != null ? c.getMontoPagado() : BigDecimal.ZERO;
                    BigDecimal pend = monto.subtract(pagado);
                    if (pend.signum() <= 0) continue;
                    itemRepository.save(en(m, origen(pr.getMoneda()), descItem(lf, "CUOTA #" + c.getNumero() + " PRESTAMO #" + pr.getId(),
                            pend, c.getId(), "CPP_CUOTA")));
                }
            }
        }

        // Penalizaciones no anuladas del mes de egreso.
        if (descontarPenalizaciones && egreso != null) {
            LocalDate inicioMes = egreso.withDayOfMonth(1);
            // Reingreso en el mismo mes: las anteriores ya las desconto el finiquito anterior.
            if (ingreso != null && ingreso.isAfter(inicioMes)) inicioMes = ingreso;
            BigDecimal totalPenal = BigDecimal.ZERO;
            for (Penalizacion p : penalizacionRepository.findByFuncionarioIdAndFechaBetweenAndAnuladaFalse(fid, inicioMes, egreso)) {
                // Las amonestaciones no son plata: se registran y se cuentan, no se descuentan.
                if (p.getTipo() == com.franco.dev.domain.rrhh.enums.PenalizacionTipo.ADVERTENCIA) continue;
                if (p.getMonto() != null) totalPenal = totalPenal.add(p.getMonto());
            }
            if (totalPenal.signum() > 0) {
                itemRepository.save(en(m, null, descItem(lf, "PENALIZACIONES DEL MES", totalPenal, null, "PENALIZACION")));
            }
        }

        // Items programados pendientes, de cualquier periodo (se va y no hay liquidaciones futuras), salvo
        // los que ya estan en una liquidacion mensual viva. Antes del convenio: el tope tiene que verlos.
        for (LiquidacionItemProgramado p : itemProgramadoAplicacionService.paraFiniquito(fid, lf.getId())) {
            LiquidacionFinalItem it = new LiquidacionFinalItem();
            it.setLiquidacionFinal(lf);
            it.setConcepto(LiquidacionFinalConcepto.MANUAL);
            it.setDescripcion(p.getDescripcion() + " (PROGRAMADO " + p.getPeriodo() + ")");
            it.setMonto(p.getMonto());
            it.setTipo(p.getTipo());
            it.setManual(false);
            it.setEditado(false);
            it.setReferenciaId(p.getId());
            it.setReferenciaTipo(LiquidacionItemProgramado.REFERENCIA_TIPO);
            // El programado no tiene moneda: esta en la de la liquidacion mensual donde se programo.
            com.franco.dev.domain.financiero.Moneda origen = p.getOrigenLiquidacionId() == null ? null
                    : liquidacionSueldoRepository.findById(p.getOrigenLiquidacionId())
                    .map(l -> origen(l.getMoneda())).orElse(null);
            itemRepository.save(en(m, origen, it));
        }

        // Crédito por convenio (compras a crédito) — cuotas impagas del funcionario,
        // cobradas por cuota (arregla el sobre-cobro de usar saldoTotal, que nunca baja)
        // AL FINAL y con tope por disponible (no deja el neto en negativo). El empleado
        // se va → se toman TODAS las cuotas impagas (no solo las vencidas). Al pagar, si
        // la venta queda 100% saldada se la marca FINALIZADO (reversible al anular).
        if (cobrarConvenios) {
            BigDecimal disponible = disponibleFiniquito(lf);
            Long personaId = f.getPersona() != null ? f.getPersona().getId() : null;
            for (CreditoConvenioService.CobroCuota cc :
                    creditoConvenioService.planificar(personaId, null, disponible, null, lf.getId())) {
                String desc = "CUOTA CREDITO - venta #" + (cc.ventaCredito != null ? cc.ventaCredito.getId() : "?")
                        + (cc.parcial ? " (parcial)" : "");
                LiquidacionFinalItem it = descItem(lf, desc, cc.monto, cc.cuota.getId(), "CREDITO_CONVENIO_CUOTA");
                it.setReferenciaSucursalId(cc.cuota.getSucursalId());
                it.setReferenciaEstadoPrevio(cc.ventaCredito != null && cc.ventaCredito.getEstado() != null
                        ? cc.ventaCredito.getEstado().name() : null);
                // Las cuotas de venta a credito son en guaranies.
                itemRepository.save(en(m, monedaService.guarani(), it));
            }
            // #746 F4 v2: todo lo pendiente de la red (ventas VIGENTE de cualquier período), después de las cuotas propias.
            com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
            if (red != null) {
                // Reintegros (HABER) de ventas ya descontadas que se anularon o bajaron: entran antes de descontar lo pendiente.
                List<com.franco.dev.convenio.VentaRedDescuentos.Linea> reintegros = red.reintegros(f.getId(), "FINAL", lf.getId());
                for (com.franco.dev.convenio.VentaRedDescuentos.Linea l : reintegros) {
                    LiquidacionFinalItem it = descItem(lf, l.descripcion, l.monto, l.parId, com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO_REINTEGRO);
                    it.setTipo(LiquidacionItemTipo.HABER);
                    itemRepository.save(en(m, monedaService.guarani(), it));
                }
                BigDecimal disp = disponibleFiniquito(lf);
                List<java.util.Map<String, Object>> renglones = new java.util.ArrayList<>();
                for (com.franco.dev.convenio.VentaRedDescuentos.Linea l : red.planificar(f.getId(), null, disp, "FINAL", lf.getId())) {
                    LiquidacionFinalItem it = itemRepository.save(en(m, monedaService.guarani(),
                            descItem(lf, l.descripcion, l.monto, l.parId, com.franco.dev.convenio.VentaRedDescuentos.REF_TIPO)));
                    java.util.Map<String, Object> r = new java.util.HashMap<>();
                    r.put("par_id", l.parId);
                    r.put("monto", l.monto);
                    r.put("item_id", it.getId());
                    renglones.add(r);
                }
                red.sincronizar("FINAL", lf.getId(), f.getId(), null, renglones, !reintegros.isEmpty());
            }
        }
    }

    /** Neto disponible para cobrar convenio = Σ HABER − Σ DESCUENTO de los items ya persistidos. */
    private BigDecimal disponibleFiniquito(LiquidacionFinal lf) {
        BigDecimal haberes = BigDecimal.ZERO;
        BigDecimal descuentos = BigDecimal.ZERO;
        for (LiquidacionFinalItem it : itemRepository.findByLiquidacionFinalIdOrderByIdAsc(lf.getId())) {
            BigDecimal m = it.getMonto() != null ? it.getMonto() : BigDecimal.ZERO;
            if (it.getTipo() == LiquidacionItemTipo.HABER) haberes = haberes.add(m);
            else if (it.getTipo() == LiquidacionItemTipo.DESCUENTO) descuentos = descuentos.add(m);
        }
        BigDecimal disp = haberes.subtract(descuentos);
        return disp.signum() > 0 ? disp : BigDecimal.ZERO;
    }

    // =====================================================================
    // Items editables — "todo es negociable". El total pasa a ser Σ haberes −
    // Σ descuentos de los items; el desglose calculado queda como referencia.
    // =====================================================================

    /** total_liquidado = Σ HABER − Σ DESCUENTO de los items del finiquito. */
    private void recalcularTotal(LiquidacionFinal lf) {
        BigDecimal haberes = BigDecimal.ZERO;
        BigDecimal descuentos = BigDecimal.ZERO;
        for (LiquidacionFinalItem it : itemRepository.findByLiquidacionFinalIdOrderByIdAsc(lf.getId())) {
            BigDecimal m = it.getMonto() != null ? it.getMonto() : BigDecimal.ZERO;
            if (it.getTipo() == LiquidacionItemTipo.DESCUENTO) descuentos = descuentos.add(m);
            else haberes = haberes.add(m);
        }
        lf.setTotalLiquidado(haberes.subtract(descuentos));
        repository.save(lf);
    }

    private LiquidacionFinal borradorDelItem(LiquidacionFinalItem it) {
        LiquidacionFinal lf = it.getLiquidacionFinal();
        if (lf == null) throw new GraphQLException("Item sin liquidación asociada");
        if (lf.getEstado() != LiquidacionFinalEstado.BORRADOR)
            throw new GraphQLException("Solo se pueden modificar items en estado BORRADOR");
        return lf;
    }

    @Transactional
    public LiquidacionFinalItem agregarItemManual(Long liquidacionFinalId, String descripcion, BigDecimal monto, LiquidacionItemTipo tipo) {
        LiquidacionFinal lf = repository.findById(liquidacionFinalId)
                .orElseThrow(() -> new GraphQLException("Liquidación final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.BORRADOR)
            throw new GraphQLException("Solo se pueden agregar items en estado BORRADOR");
        LiquidacionFinalItem it = new LiquidacionFinalItem();
        it.setLiquidacionFinal(lf);
        it.setConcepto(LiquidacionFinalConcepto.MANUAL);
        it.setDescripcion(descripcion != null ? descripcion.toUpperCase() : null);
        it.setMonto(monto != null ? monto : BigDecimal.ZERO);
        it.setTipo(tipo != null ? tipo : LiquidacionItemTipo.HABER);
        it.setManual(true);
        it.setEditado(false);
        it = itemRepository.save(en(monedas(lf), null, it));
        recalcularTotal(lf);
        return it;
    }

    /** El ítem de un programado no se edita: se elimina (y anula el programado) o se anula desde Items programados. */
    private static void exigirNoProgramado(LiquidacionFinalItem it) {
        if (esProgramado(it)) {
            throw new GraphQLException("Este item viene de un item programado: eliminalo del finiquito o anulalo desde Items programados");
        }
    }

    private static boolean esProgramado(LiquidacionFinalItem it) {
        return LiquidacionItemProgramado.REFERENCIA_TIPO.equals(it.getReferenciaTipo());
    }

    /** Para el resolver: eliminar un ítem programado anula el programado, y eso pide RRHH LIQUIDAR. */
    public boolean esItemProgramado(Long itemId) {
        return itemRepository.findById(itemId).map(LiquidacionFinalService::esProgramado).orElse(false);
    }

    @Transactional
    public LiquidacionFinalItem editarItem(Long itemId, String descripcion, BigDecimal monto, LiquidacionItemTipo tipo, Long usuarioId) {
        LiquidacionFinalItem it = itemRepository.findById(itemId)
                .orElseThrow(() -> new GraphQLException("Item no encontrado"));
        LiquidacionFinal lf = borradorDelItem(it);
        exigirNoProgramado(it);
        // Guardar el monto original en la primera edición (delta negociado).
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
        recalcularTotal(lf);
        return it;
    }

    /**
     * Elimina un ítem del BORRADOR. Si viene de un item programado, también anula ese programado: si no,
     * seguiría PENDIENTE y volvería a entrar al regenerar.
     */
    @Transactional
    public Boolean eliminarItem(Long itemId) {
        LiquidacionFinalItem it = itemRepository.findById(itemId).orElse(null);
        if (it == null) return false;
        if (it.getLiquidacionFinal() == null) throw new GraphQLException("Item sin liquidación asociada");
        // Lock del finiquito: aprobar en paralelo no puede guardar el total de antes de borrar. Tiene que ser
        // la primera carga del finiquito en el request (liquidacionFinal es LAZY): lockById no refresca una instancia ya cargada.
        LiquidacionFinal lf = repository.lockById(it.getLiquidacionFinal().getId())
                .orElseThrow(() -> new GraphQLException("Liquidación final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.BORRADOR)
            throw new GraphQLException("Solo se pueden modificar items en estado BORRADOR");
        boolean programado = esProgramado(it);
        Long programadoId = it.getReferenciaId();
        if (programado && programadoId == null) {
            throw new GraphQLException("El item #" + itemId + " dice venir de un item programado pero no indica cuál");
        }
        itemRepository.deleteById(itemId);
        if (programado) {
            // anular() busca finiquitos vivos con este programado: el ítem ya no tiene que figurar.
            itemRepository.flush();
            try {
                itemProgramadoService.anular(programadoId);
            } catch (GraphQLException e) {
                throw new GraphQLException("No se pudo eliminar el item: " + e.getMessage(), e);
            }
        }
        recalcularTotal(lf);
        return true;
    }

    /** Promedio de total_haberes de las últimas N liquidaciones APROBADA/PAGADA; fallback al sueldo. */
    /**
     * Salario promedio de los ultimos N meses liquidados. Es la base de la
     * INDEMNIZACION, asi que cuenta solo lo remunerativo.
     *
     * <p>Antes promediaba {@code total_haberes} crudo, que incluye el propio AGUINALDO:
     * la indemnizacion de quien se iba el mismo anio que habia cobrado el aguinaldo salia
     * inflada por ese aguinaldo. Tambien entraban viaticos y reintegros, que compensan un
     * gasto en vez de retribuir trabajo.</p>
     */
    private BigDecimal calcularSalarioPromedio(Funcionario f) {
        int mesesPromedio = configuracionRrhhService.getNumber("MESES_PROMEDIO_LIQUIDACION_FINAL", new BigDecimal("6")).intValue();
        if (mesesPromedio < 1) mesesPromedio = 6;
        BigDecimal promedio = baseRemunerativaService.promedioUltimosMeses(f.getId(), mesesPromedio);
        if (promedio != null) return promedio;
        return f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
    }

    private int calcularDiasVacacionesNoGozadas(Long funcionarioId, LocalDate corte) {
        int dias = 0;
        for (Vacacion v : vacacionRepository.findByFuncionarioIdAndPrescritaFalse(funcionarioId)) {
            // Con corte, las filas de antes del reingreso ya las pago el finiquito anterior.
            if (corte != null && !VacacionService.esDelPeriodo(v, corte)) continue;
            int gen = v.getDiasGenerados() != null ? v.getDiasGenerados() : 0;
            int goz = v.getDiasGozados() != null ? v.getDiasGozados() : 0;
            dias += Math.max(0, gen - goz);
        }
        return dias;
    }

    /**
     * Aguinaldo proporcional del año del egreso: lo percibido / 12.
     *
     * <p>Sale del mismo {@link BaseRemunerativaService} que el aguinaldo anual. Antes cada
     * uno tenia su propia copia de la formula y el aguinaldo anual usaba otra: el mismo
     * funcionario cobraba distinto segun si se quedaba o si se iba.</p>
     *
     * <p>Con {@code corte} (reincorporado) cuentan los meses posteriores: los otros los pago el finiquito
     * anterior. El mes del corte entra solo si reingreso ese mismo mes: su liquidacion es del periodo nuevo.</p>
     */
    private BigDecimal calcularAguinaldoProporcional(Funcionario f, LocalDate egreso, LocalDate corte, LocalDate ingreso) {
        int anio = egreso.getYear();
        YearMonth desde = corte == null ? null
                : YearMonth.from(ingreso).equals(YearMonth.from(corte)) ? YearMonth.from(corte)
                : YearMonth.from(corte).plusMonths(1);
        com.franco.dev.service.rrhh.builder.BaseRemunerativa.Resultado base =
                baseRemunerativaService.percibidoAnual(f.getId(), anio, desde);
        BigDecimal proporcional;
        if (!base.vacio()) {
            proporcional = com.franco.dev.service.rrhh.builder.BaseRemunerativa.aguinaldo(base.total);
        } else {
            // fallback: sueldo × meses trabajados en el año / 12
            BigDecimal sueldo = f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
            int mesesTrabajados = egreso.getMonthValue();
            if (ingreso != null && ingreso.getYear() == anio) {
                mesesTrabajados = egreso.getMonthValue() - ingreso.getMonthValue() + 1;
            }
            mesesTrabajados = Math.max(0, mesesTrabajados);
            proporcional = sueldo.multiply(new BigDecimal(mesesTrabajados)).divide(new BigDecimal("12"), 0, RoundingMode.HALF_UP);
        }
        // Restar el aguinaldo del año YA PAGADO (por separado con AguinaldoService.pagar, o
        // dentro de la liquidacion mensual del mes de aguinaldo), para no pagarlo dos veces
        // en el finiquito. Si ya se pago igual o mas que el proporcional, no queda saldo.
        BigDecimal yaPagado = aguinaldoRepository.findByFuncionarioIdAndAnio(f.getId(), anio)
                .filter(a -> a.getEstado() == com.franco.dev.domain.rrhh.enums.AguinaldoEstado.PAGADO)
                .filter(a -> corte == null || a.getFechaPago() == null || a.getFechaPago().isAfter(corte))
                .map(a -> a.getMontoCalculado() != null ? a.getMontoCalculado() : BigDecimal.ZERO)
                .orElse(BigDecimal.ZERO);
        return proporcional.subtract(yaPagado).max(BigDecimal.ZERO);
    }

    @Transactional
    public LiquidacionFinal aprobar(Long id, Long aprobadoPorId) {
        // Con lock: no aprueba con el total de antes de que otro elimine un ítem en paralelo.
        LiquidacionFinal lf = repository.lockById(id).orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.BORRADOR) throw new GraphQLException("Solo se aprueba un BORRADOR");
        // Aprobado con total negativo no se puede pagar y queda trabado en APROBADA (issue #515).
        exigirTotalNoNegativo(lf);
        lf.setEstado(LiquidacionFinalEstado.APROBADA);
        if (aprobadoPorId != null) lf.setAprobadoPor(usuarioService.findById(aprobadoPorId).orElse(null));
        lf.setFechaAprobacion(LocalDateTime.now());
        // Red de convenios (16/12): el descuento se avisa al aprobar; la vendedora devuelve el crédito ahí.
        if (creditoConvenioService != null && creditoConvenioService.ventaRed() != null)
            creditoConvenioService.ventaRed().avisarAprobacion("FINAL", lf.getId());
        return repository.save(lf);
    }

    /**
     * Total negativo = los descuentos superan a los haberes: el funcionario le debe a la empresa
     * y no hay finiquito que pagarle. Lo comparten aprobar, pagar y el pago por tesoreria.
     */
    public static void exigirTotalNoNegativo(LiquidacionFinal lf) {
        BigDecimal total = lf.getTotalLiquidado() != null ? lf.getTotalLiquidado() : BigDecimal.ZERO;
        if (total.signum() < 0) {
            throw new GraphQLException("El finiquito #" + lf.getId() + " tiene total negativo ("
                    + total.toPlainString() + "): los descuentos superan a los haberes, no hay nada que pagar."
                    + " Corrija los items o cobre la diferencia por separado.");
        }
    }

    @Transactional
    public LiquidacionFinal volverBorrador(Long id) {
        LiquidacionFinal lf = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.APROBADA) throw new GraphQLException("Solo una APROBADA vuelve a BORRADOR");
        // Regenerar pisa el borrador del funcionario: con dos, pisaria el del otro periodo.
        if (lf.getFuncionario() != null && repository.findFirstByFuncionarioIdAndEstadoOrderByCreadoEnDesc(
                lf.getFuncionario().getId(), LiquidacionFinalEstado.BORRADOR).isPresent()) {
            throw new GraphQLException("El funcionario ya tiene otro finiquito en BORRADOR: terminalo antes de reabrir este");
        }
        lf.setEstado(LiquidacionFinalEstado.BORRADOR);
        lf.setAprobadoPor(null);
        lf.setFechaAprobacion(null);
        // Vuelve a borrador: se retira el aviso y la vendedora vuelve a ocupar el crédito.
        if (creditoConvenioService != null && creditoConvenioService.ventaRed() != null)
            creditoConvenioService.ventaRed().retirarAviso("FINAL", lf.getId(), "VUELTA_A_BORRADOR");
        return repository.save(lf);
    }

    /**
     * Paga el finiquito APROBADO: EGRESO real en la Caja Mayor +
     * funcionario.activo=false.
     */
    @Transactional
    public LiquidacionFinal pagar(Long id, Long cajaVirtualId) {
        LiquidacionFinal lf = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.APROBADA) throw new GraphQLException("Solo se paga una APROBADA");
        // Sin este corte el EGRESO se postea con la cantidad negada y saca de la caja
        // justamente lo que habria que cobrar.
        exigirTotalNoNegativo(lf);

        // Antes de mover plata: una cuota descontada que se cobro por caja despues de generar el borrador
        // se cobraria dos veces (issue #300). Toma las cuotas con lock antes que el saldo de caja.
        prestamoCuotaDescuentoService.validarFiniquito(lf.getId());
        valeCuotaDescuentoService.validarFiniquito(lf.getId());
        itemProgramadoAplicacionService.validarFiniquito(lf.getId());

        CajaVirtual caja = cajaVirtualService.findById(cajaVirtualId)
                .orElseThrow(() -> new GraphQLException("Caja Mayor no encontrada"));
        MovimientoCajaVirtual mov = new MovimientoCajaVirtual();
        mov.setCajaVirtual(caja);
        mov.setTipoMovimiento(CajaVirtualTipoMovimiento.EGRESO);
        mov.setCantidad(lf.getTotalLiquidado() != null ? lf.getTotalLiquidado().doubleValue() : 0.0);
        mov.setMoneda(lf.getMoneda());
        mov.setReferenciaId(lf.getId());
        mov.setOrigenTipo(OrigenMovimientoTipo.RRHH_LIQUIDACION_FINAL);
        mov.setOrigenId(lf.getId());
        mov.setDescripcion("LIQUIDACION FINAL - FUNC #" + (lf.getFuncionario() != null ? lf.getFuncionario().getId() : "") + " - LIQF #" + lf.getId());
        mov.setActivo(true);
        mov = movimientoCajaVirtualService.registrarMovimiento(mov);
        lf.setCajaVirtualId(cajaVirtualId);
        lf.setMovimientoCajaVirtualId(mov.getId());

        // Hasta 2026-07 aca se escribia un MovimientoPersonas. Se desvinculo: la tabla
        // resulto write-only (nadie la lee) y mezclaba criterios de signo. Ver issue #159.

        // egreso definitivo
        darDeBaja(lf);

        // Saldar las obligaciones descontadas (vales DESCONTADO, cuotas PAGADA).
        aplicarEfectosCruzados(lf, true);

        lf.setEstado(LiquidacionFinalEstado.PAGADA);
        lf.setFechaPago(LocalDateTime.now());
        return repository.save(lf);
    }

    /**
     * Aplica (pagar=true) o revierte (pagar=false) el saldado de las obligaciones
     * descontadas en el finiquito, vía la referencia de cada ítem. Espejo de la
     * mensual. El crédito por convenio no se salda acá (reconciliación aparte).
     */
    private void aplicarEfectosCruzados(LiquidacionFinal lf, boolean pagar) {
        for (LiquidacionFinalItem it : itemRepository.findByLiquidacionFinalIdOrderByIdAsc(lf.getId())) {
            String tipo = it.getReferenciaTipo();
            Long refId = it.getReferenciaId();
            if (tipo == null || refId == null) continue;
            switch (tipo) {
                case "VALE":
                case "ADELANTO":
                    valeRepository.findById(refId).ifPresent(v -> {
                        v.setEstado(pagar ? ValeEstado.DESCONTADO : ValeEstado.CONFIRMADO);
                        valeRepository.save(v);
                    });
                    break;
                case PrestamoCuotaDescuentoService.REFERENCIA_CUOTA:
                    // Con lock, actualiza tambien el prestamo y, al revertir, recalcula el estado (issue #300).
                    if (pagar) prestamoCuotaDescuentoService.aplicar(refId, it.montoEnOrigen());
                    else prestamoCuotaDescuentoService.revertir(refId, it.montoEnOrigen());
                    break;
                case ValeService.REFERENCIA_CUOTA:
                    if (pagar) valeCuotaDescuentoService.aplicarFiniquito(refId, it.montoEnOrigen(), lf.getId());
                    else valeCuotaDescuentoService.revertirFiniquito(refId, lf.getId());
                    break;
                case LiquidacionItemProgramado.REFERENCIA_TIPO:
                    if (pagar) itemProgramadoAplicacionService.aplicarFiniquito(refId, it.montoEnOrigen(), lf.getId());
                    else itemProgramadoAplicacionService.revertirFiniquito(refId, lf.getId());
                    break;
                case "CREDITO_CONVENIO_CUOTA":
                    // El cobro ya quedo registrado por el item. Reconciliamos el estado del
                    // VentaCredito: FINALIZADO si quedo 100% saldado; al anular, se restaura
                    // el estado previo (excluyendo este finiquito del calculo del remanente).
                    creditoConvenioService.reconciliarPorCuota(refId, it.getReferenciaSucursalId(),
                            pagar ? null : it.getReferenciaEstadoPrevio(),
                            null, pagar ? null : lf.getId());
                    break;
                default:
                    break;
            }
        }
        // Red de convenios: el aviso sale al aprobar. Al pagar se reasegura (idempotente, cubre las aprobadas antes de
        // este cambio). Si el pago se deshace y vuelve a APROBADA el aviso se mantiene; si se anula, lo retira revertir().
        com.franco.dev.convenio.VentaRedDescuentos red = creditoConvenioService == null ? null : creditoConvenioService.ventaRed();
        if (red != null && pagar) red.avisarAprobacion("FINAL", lf.getId());
    }


    /**
     * true si esta obligacion de pago pertenece a un liquidacionfinal. Lo usa el motor de pago para
     * saber que concepto esta pagando y etiquetar el movimiento de caja con su origen real.
     */
    @Transactional(readOnly = true)
    public boolean tieneSolicitud(Long solicitudPagoId) {
        return solicitudPagoId != null && repository.findBySolicitudPagoId(solicitudPagoId) != null;
    }

    /**
     * Espejo de {@code ValeService.sincronizarDesdeSolicitudPago}: lo llama el motor de pago
     * cuando el finiquito se paga desde el hub de la caja en vez de con {@link #pagar}.
     *
     * <p>Solicitud CONCLUIDA ⇒ finiquito PAGADA, se linkean caja + movimiento, el funcionario
     * queda dado de baja y se saldan vales/cuotas. <b>No postea nada en caja</b>: el movimiento
     * ya lo genero el motor de pago.</p>
     *
     * <p>Al revertirse el pago se deshacen los efectos cruzados pero <b>el funcionario NO se
     * reactiva</b>, igual que en {@link #anular}: el egreso es un hecho del legajo, no del pago.
     * Si hubo que reincorporarlo, se hace desde RRHH.</p>
     */
    @Transactional
    public void sincronizarDesdeSolicitudPago(com.franco.dev.domain.operaciones.SolicitudPago sp) {
        if (sp == null || sp.getTipo() != com.franco.dev.domain.operaciones.enums.TipoSolicitudPago.RRHH) return;
        LiquidacionFinal lf = repository.findBySolicitudPagoId(sp.getId());
        if (lf == null || lf.getEstado() == LiquidacionFinalEstado.ANULADA) return;

        boolean pagado = sp.getEstado() == com.franco.dev.domain.operaciones.enums.SolicitudPagoEstado.CONCLUIDO;
        LiquidacionFinalEstado destino = pagado ? LiquidacionFinalEstado.PAGADA : LiquidacionFinalEstado.APROBADA;
        if (lf.getEstado() == destino) return;   // idempotente: el motor puede reentrar

        if (pagado) {
            for (com.franco.dev.domain.financiero.PagoSolicitudDetalle d
                    : pagoSolicitudDetalleRepository.findBySolicitudPagoIdOrderByCreadoEnAsc(sp.getId())) {
                if (Boolean.TRUE.equals(d.getAnulado())) continue;
                if (d.getMovimientoCajaVirtualId() != null) {
                    lf.setMovimientoCajaVirtualId(d.getMovimientoCajaVirtualId());
                    lf.setCajaVirtualId(d.getCajaVirtualId());
                    break;
                }
            }
            lf.setFechaPago(LocalDateTime.now());
            darDeBaja(lf);
        } else if (sp.getMontoPagado() == null || sp.getMontoPagado().signum() <= 0) {
            // Solo se sueltan los links cuando NO queda plata aplicada. Si la obligacion quedo
            // PARCIAL (se pago en dos eventos y se anulo uno solo), parte del dinero sigue
            // fuera de la caja: borrar la referencia al movimiento perderia su rastro.
            lf.setMovimientoCajaVirtualId(null);
            lf.setCajaVirtualId(null);
            lf.setFechaPago(null);
        }
        aplicarEfectosCruzados(lf, pagado);
        lf.setEstado(destino);
        repository.save(lf);
    }

    /**
     * Anula un finiquito PAGADO desde tesoreria cuyo pago ya no esta vivo: solo revierte los efectos
     * cruzados (no hay plata que devolver). El funcionario no se reactiva, igual que en {@link #anular}.
     */
    @Transactional
    public LiquidacionFinal anularSinPagoVivo(Long id) {
        LiquidacionFinal lf = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        if (lf.getEstado() != LiquidacionFinalEstado.PAGADA || lf.getSolicitudPagoId() == null) {
            throw new GraphQLException("El finiquito #" + id + " no esta pagado desde tesoreria");
        }
        aplicarEfectosCruzados(lf, false);
        lf.setCajaVirtualId(null);
        lf.setMovimientoCajaVirtualId(null);
        lf.setFechaPago(null);
        if (creditoConvenioService != null && creditoConvenioService.ventaRed() != null)
            creditoConvenioService.ventaRed().revertir("FINAL", lf.getId(), "LIQUIDACION_ANULADA");
        lf.setEstado(LiquidacionFinalEstado.ANULADA);
        return repository.save(lf);
    }

    /** Anula un finiquito PAGADO: contra-asiento AJUSTE en la caja. */
    @Transactional
    public LiquidacionFinal anular(Long id) {
        LiquidacionFinal lf = repository.findById(id).orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        if (lf.getEstado() == LiquidacionFinalEstado.ANULADA) return lf;
        // Pagado desde el hub de tesoreria: se anula junto con su pago (AnulacionPagoRrhhService).
        // Mismo motivo que en LiquidacionSueldoService.anular.
        if (lf.getEstado() == LiquidacionFinalEstado.PAGADA && lf.getSolicitudPagoId() != null) {
            throw new GraphQLException("El finiquito #" + lf.getId() + " se pago desde tesoreria:"
                    + " hay que anularlo junto con su pago");
        }
        if (lf.getEstado() == LiquidacionFinalEstado.PAGADA && lf.getCajaVirtualId() != null) {
            if (lf.getMovimientoCajaVirtualId() == null) {
                throw new GraphQLException("El finiquito #" + lf.getId() + " esta pagado contra una caja"
                        + " pero no tiene movimiento asociado: no se puede revertir sin dejar la caja descuadrada.");
            }
            // La reversa la arma tesoreria, que recalcula el efecto del movimiento original y lo
            // niega. Copiar el total a mano en un AJUSTE solo revierte cuando el total es
            // positivo: con total negativo vuelve a descontar en vez de devolver.
            movimientoCajaVirtualService.revertirMovimiento(lf.getMovimientoCajaVirtualId(),
                    "ANULACION LIQUIDACION FINAL #" + lf.getId(), lf.getUsuario());
            // Revertir el saldado de vales/cuotas.
            aplicarEfectosCruzados(lf, false);
        }
        if (creditoConvenioService != null && creditoConvenioService.ventaRed() != null)
            creditoConvenioService.ventaRed().revertir("FINAL", lf.getId(), "LIQUIDACION_ANULADA");
        lf.setEstado(LiquidacionFinalEstado.ANULADA);
        return repository.save(lf);
    }
}
