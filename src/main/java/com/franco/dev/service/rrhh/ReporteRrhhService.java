package com.franco.dev.service.rrhh;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.personas.Funcionario;
import com.franco.dev.domain.rrhh.LiquidacionSueldo;
import com.franco.dev.domain.rrhh.enums.LiquidacionSueldoEstado;
import com.franco.dev.repository.rrhh.LiquidacionSueldoRepository;
import com.franco.dev.service.rrhh.dto.NominaMesItemDto;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.rrhh.dto.ResumenIpsItemDto;
import graphql.GraphQLException;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reportes RRHH en PDF (base64) via JasperReports: nómina del mes y resumen IPS.
 * Patrón: cargar .jrxml → compilar → fill con params + datasource → export PDF.
 * Las plantillas usan solo fuente SansSerif (ver regla de reportes en CLAUDE.md).
 */
@Service
public class ReporteRrhhService {

    private final LiquidacionSueldoRepository liquidacionSueldoRepository;
    private final ConfiguracionRrhhService configuracionRrhhService;
    private final LiquidacionFinalService liquidacionFinalService;
    private final com.franco.dev.repository.rrhh.ValeRepository valeRepository;
    private final ValeService valeService;
    private final com.franco.dev.repository.rrhh.PrestamoRepository prestamoRepository;
    private final com.franco.dev.repository.rrhh.AguinaldoRepository aguinaldoRepository;
    private final com.franco.dev.repository.rrhh.PenalizacionRepository penalizacionRepository;
    private final com.franco.dev.repository.rrhh.BonoRepository bonoRepository;
    private final com.franco.dev.utilitarios.NumeroALetrasService numeroALetrasService;
    private final com.franco.dev.service.empresarial.ConfiguracionGeneralService configuracionGeneralService;
    private final com.franco.dev.service.general.CiudadService ciudadService;
    private final com.franco.dev.repository.rrhh.LiquidacionItemRepository liquidacionItemRepository;
    private final com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository liquidacionFinalItemRepository;
    private final com.franco.dev.service.utils.ImageService imageService;
    private final DecimalFormat formato = new DecimalFormat("#,##0.##");
    private final DecimalFormat formatoGs = new DecimalFormat("#,##0");   // guaraníes sin decimales
    { formatoGs.setRoundingMode(java.math.RoundingMode.HALF_UP); }        // como las letras y el pago: ,50 sube

    public ReporteRrhhService(LiquidacionSueldoRepository liquidacionSueldoRepository,
                              ConfiguracionRrhhService configuracionRrhhService,
                              LiquidacionFinalService liquidacionFinalService,
                              com.franco.dev.repository.rrhh.ValeRepository valeRepository,
                              com.franco.dev.repository.rrhh.PrestamoRepository prestamoRepository,
                              com.franco.dev.repository.rrhh.AguinaldoRepository aguinaldoRepository,
                              com.franco.dev.repository.rrhh.PenalizacionRepository penalizacionRepository,
                              com.franco.dev.repository.rrhh.BonoRepository bonoRepository,
                              com.franco.dev.utilitarios.NumeroALetrasService numeroALetrasService,
                              com.franco.dev.service.empresarial.ConfiguracionGeneralService configuracionGeneralService,
                              com.franco.dev.service.general.CiudadService ciudadService,
                              com.franco.dev.repository.rrhh.LiquidacionItemRepository liquidacionItemRepository,
                              com.franco.dev.repository.rrhh.LiquidacionFinalItemRepository liquidacionFinalItemRepository,
                              com.franco.dev.service.utils.ImageService imageService,
                              ValeService valeService) {
        this.liquidacionSueldoRepository = liquidacionSueldoRepository;
        this.configuracionRrhhService = configuracionRrhhService;
        this.liquidacionFinalService = liquidacionFinalService;
        this.valeRepository = valeRepository;
        this.prestamoRepository = prestamoRepository;
        this.aguinaldoRepository = aguinaldoRepository;
        this.penalizacionRepository = penalizacionRepository;
        this.bonoRepository = bonoRepository;
        this.numeroALetrasService = numeroALetrasService;
        this.configuracionGeneralService = configuracionGeneralService;
        this.ciudadService = ciudadService;
        this.liquidacionItemRepository = liquidacionItemRepository;
        this.liquidacionFinalItemRepository = liquidacionFinalItemRepository;
        this.imageService = imageService;
        this.valeService = valeService;
    }

    /**
     * Nómina del mes: liquidaciones aprobadas/pagadas del período.
     *
     * @param ciudadId  si viene, solo funcionarios cuya sucursal es de esa ciudad
     * @param sinCiudad si es true, solo funcionarios sin sucursal asignada (los que no caen
     *                  en ninguna ciudad). Sin ninguno de los dos, la nómina general.
     */
    @Transactional(readOnly = true)
    public String nominaMesBase64(String periodo, Long ciudadId, Boolean sinCiudad) {
        validarPeriodo(periodo);
        boolean soloSinCiudad = Boolean.TRUE.equals(sinCiudad);
        // El reporte agrupa por forma de cobro, asi que las filas se arman en dos listas y
        // se concatenan: primero BANCO, despues EFECTIVO. Jasper agrupa sobre el orden del
        // datasource, no ordena por su cuenta.
        List<NominaMesItemDto> banco = new ArrayList<>();
        List<NominaMesItemDto> efectivo = new ArrayList<>();
        BigDecimal totalNeto = BigDecimal.ZERO;
        BigDecimal totalBanco = BigDecimal.ZERO;
        BigDecimal totalEfectivo = BigDecimal.ZERO;
        for (LiquidacionSueldo l : liquidacionSueldoRepository.findByPeriodoOrderByIdAsc(periodo)) {
            if (l.getEstado() != LiquidacionSueldoEstado.APROBADA && l.getEstado() != LiquidacionSueldoEstado.PAGADA) {
                continue;
            }
            // La ciudad sale de la sucursal del funcionario, no de la persona: persona.ciudad
            // no se carga en el legajo. Un funcionario sin sucursal no pertenece a ninguna
            // ciudad, y por eso tiene su propia opcion en vez de quedar fuera de todo.
            Long ciudadDeLaFila = ciudadDe(l.getFuncionario());
            if (soloSinCiudad) {
                if (ciudadDeLaFila != null) continue;
            } else if (ciudadId != null && !ciudadId.equals(ciudadDeLaFila)) {
                continue;
            }
            // La forma de cobro es el estado actual del legajo, no una foto del momento del
            // pago: si el funcionario cambia de efectivo a banco, los periodos ya emitidos
            // se reagrupan al reimprimirlos.
            boolean cobraBanco = l.getFuncionario() != null && Boolean.TRUE.equals(l.getFuncionario().getCobraBanco());
            BigDecimal neto = l.getTotalNeto() != null ? l.getTotalNeto() : BigDecimal.ZERO;
            NominaMesItemDto fila = new NominaMesItemDto(
                    nombreFuncionario(l.getFuncionario()),
                    formatear(l.getTotalHaberes()),
                    formatear(l.getTotalDescuentos()),
                    formatear(l.getTotalNeto()),
                    cobraBanco ? "BANCO" : "EFECTIVO",
                    neto);
            if (cobraBanco) {
                banco.add(fila);
                totalBanco = totalBanco.add(neto);
            } else {
                efectivo.add(fila);
                totalEfectivo = totalEfectivo.add(neto);
            }
            totalNeto = totalNeto.add(neto);
        }
        List<NominaMesItemDto> filas = new ArrayList<>(banco);
        filas.addAll(efectivo);
        // Sin filas no se agrega un placeholder: caeria dentro de un grupo (quedaba listado
        // como "COBRAN EN EFECTIVO") y ademas Jasper lo contaba, con lo que el subtotal decia
        // "(1)" mientras el total decia "(0)". El jrxml usa whenNoDataType=AllSectionsNoDetail,
        // asi que el reporte vacio sale con encabezado y totales en cero, sin grupos.

        Map<String, Object> params = new HashMap<>();
        params.put("empresa", empresa(periodo, ciudadId, soloSinCiudad));
        params.put("periodo", periodo);
        params.put("fecha", LocalDate.now().toString());
        params.put("totalNeto", formatear(totalNeto));
        params.put("totalBanco", formatear(totalBanco));
        params.put("totalEfectivo", formatear(totalEfectivo));
        params.put("cantidadBanco", banco.size());
        params.put("cantidadEfectivo", efectivo.size());
        params.put("ciudad", nombreCiudad(ciudadId, soloSinCiudad));

        return generar("reports/nomina-mes.jrxml", params, filas);
    }

    /** Resumen IPS: por cada liquidación del período, base salarial y aportes. */
    @Transactional(readOnly = true)
    public String resumenIpsBase64(String periodo) {
        validarPeriodo(periodo);
        BigDecimal pctFunc = configuracionRrhhService.getNumber("IPS_PORCENTAJE_FUNCIONARIO", new BigDecimal("9"));
        BigDecimal pctPatr = configuracionRrhhService.getNumber("IPS_PORCENTAJE_PATRONAL", new BigDecimal("16.5"));
        BigDecimal cien = new BigDecimal("100");

        List<ResumenIpsItemDto> filas = new ArrayList<>();
        BigDecimal totalFunc = BigDecimal.ZERO;
        BigDecimal totalPatr = BigDecimal.ZERO;
        for (LiquidacionSueldo l : liquidacionSueldoRepository.findByPeriodoOrderByIdAsc(periodo)) {
            if (l.getEstado() != LiquidacionSueldoEstado.APROBADA && l.getEstado() != LiquidacionSueldoEstado.PAGADA) {
                continue;
            }
            BigDecimal base = l.getSalarioBase() != null ? l.getSalarioBase() : BigDecimal.ZERO;
            BigDecimal aporteFunc = base.multiply(pctFunc).divide(cien, 2, RoundingMode.HALF_UP);
            BigDecimal aportePatr = base.multiply(pctPatr).divide(cien, 2, RoundingMode.HALF_UP);
            filas.add(new ResumenIpsItemDto(
                    nombreFuncionario(l.getFuncionario()),
                    formatear(base), formatear(aporteFunc), formatear(aportePatr)));
            totalFunc = totalFunc.add(aporteFunc);
            totalPatr = totalPatr.add(aportePatr);
        }
        if (filas.isEmpty()) filas.add(new ResumenIpsItemDto("SIN LIQUIDACIONES", "0", "0", "0"));

        Map<String, Object> params = new HashMap<>();
        params.put("empresa", empresa(periodo));
        params.put("periodo", periodo);
        params.put("fecha", LocalDate.now().toString());
        params.put("porcentajeFuncionario", formato.format(pctFunc));
        params.put("porcentajePatronal", formato.format(pctPatr));
        params.put("totalFuncionario", formatear(totalFunc));
        params.put("totalPatronal", formatear(totalPatr));

        return generar("reports/resumen-ips.jrxml", params, filas);
    }

    /** Recibo de finiquito (liquidación final). anchoMm null = PDF A4; 58/80 = ticket (PDF o ESC/POS). */
    @Transactional(readOnly = true)
    public String finiquitoBase64(Long liquidacionFinalId, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.LiquidacionFinal lf = liquidacionFinalService.findById(liquidacionFinalId)
                .orElseThrow(() -> new GraphQLException("Liquidacion final no encontrada"));
        com.franco.dev.domain.personas.Funcionario f = lf.getFuncionario();

        List<com.franco.dev.domain.rrhh.LiquidacionFinalItem> items = liquidacionFinalService.findItems(liquidacionFinalId);
        // Mismo interruptor y texto que el recibo mensual (#764): una fila para las compras a credito.
        if (configuracionRrhhService.consolidarCuotasCredito()) {
            items = com.franco.dev.service.rrhh.builder.ReciboAgrupador.consolidarCuotasCreditoFinal(
                    items, configuracionRrhhService.descripcionComprasCredito());
        }
        List<FiniquitoRow> filas = new ArrayList<>();
        for (com.franco.dev.domain.rrhh.LiquidacionFinalItem it : items) {
            String concepto = ReciboLiquidacionService.conMonedaOrigen(it.getDescripcion() != null ? it.getDescripcion()
                    : (it.getConcepto() != null ? it.getConcepto().name() : ""), it.getMoneda(), it.getMontoMoneda(), lf.getMoneda());
            boolean esDescuento = it.getTipo() == com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo.DESCUENTO;
            // Guaraníes sin decimales; los descuentos con un menos (restan).
            String montoStr = formatoGs.format(it.getMonto() != null ? it.getMonto() : BigDecimal.ZERO);
            if (esDescuento) montoStr = "-" + montoStr;
            filas.add(new FiniquitoRow(concepto, montoStr));
        }
        if (filas.isEmpty()) filas.add(new FiniquitoRow("SIN ITEMS", "0"));

        BigDecimal totalLiq = lf.getTotalLiquidado() != null ? lf.getTotalLiquidado() : BigDecimal.ZERO;

        // Formato ticket: plantilla genérica angosta.
        if (anchoMm != null) {
            String clausula = "Recibí conforme, en concepto de liquidación final de haberes,";
            return reciboRrhh("LIQUIDACION FINAL", lf.getId(), f, filas, totalLiq, clausula,
                    lf.getObservacion(), anchoMm, escpos);
        }

        java.time.LocalDate ingreso = ingresoDelPeriodo(lf, f);
        java.time.LocalDate egreso = lf.getFechaEgreso();
        BigDecimal sueldo = f != null && f.getSueldo() != null ? f.getSueldo() : BigDecimal.ZERO;
        BigDecimal jornal = sueldo.divide(new BigDecimal("30"), 0, java.math.RoundingMode.HALF_UP);
        String documento = f != null && f.getPersona() != null && f.getPersona().getDocumento() != null
                ? f.getPersona().getDocumento() : "";

        Map<String, Object> params = new HashMap<>();
        params.put("empresa", razonSocialEmpresa());
        params.put("marcaAgua", imageService.getMarcaAguaReporte());
        params.put("trabajador", nombreFuncionario(f));
        params.put("documento", documento);
        params.put("motivo", lf.getMotivoEgreso() != null ? lf.getMotivoEgreso().name() : "");
        params.put("entrada", ingreso != null ? ingreso.toString() : "");
        params.put("salida", egreso != null ? egreso.toString() : "");
        params.put("antiguedad", antiguedadTexto(ingreso, egreso));
        params.put("salario", formatoGs.format(sueldo));
        params.put("jornalDiario", formatoGs.format(jornal));
        params.put("fecha", LocalDate.now().toString());
        params.put("total", formatoGs.format(totalLiq));
        params.put("totalEnLetras", enLetrasGs(totalLiq));
        params.put("numero", lf.getId() != null ? lf.getId().toString() : null);
        params.put("observacion", com.franco.dev.utilitarios.print.ReciboTicketEscPos.textoEnUnaLinea(lf.getObservacion()));

        return generar("reports/recibo-finiquito.jrxml", params, filas);
    }


    /** Row para recibo-finiquito.jrxml (fields concepto, monto). */
    /** Razón social de la empresa (ConfiguracionGeneral), no el nombre de la sucursal. */
    private String razonSocialEmpresa() {
        java.util.List<com.franco.dev.domain.empresarial.ConfiguracionGeneral> all = configuracionGeneralService.findAll2();
        com.franco.dev.domain.empresarial.ConfiguracionGeneral cg = all != null && !all.isEmpty() ? all.get(0) : null;
        if (cg != null) {
            if (cg.getRazonSocial() != null) return cg.getRazonSocial();
            if (cg.getNombreEmpresa() != null) return cg.getNombreEmpresa();
        }
        return "";
    }

    /** Entrada del periodo liquidado: si despues se reincorporo, la ficha ya tiene la nueva y sale de la antiguedad guardada. */
    static java.time.LocalDate ingresoDelPeriodo(com.franco.dev.domain.rrhh.LiquidacionFinal lf, Funcionario f) {
        java.time.LocalDate ingreso = f != null && f.getFechaIngreso() != null ? f.getFechaIngreso().toLocalDate() : null;
        java.time.LocalDate egreso = lf.getFechaEgreso();
        if (ingreso == null || egreso == null || !egreso.isBefore(ingreso)) return ingreso;
        return lf.getAntiguedadDias() != null && lf.getAntiguedadDias() > 0 ? egreso.minusDays(lf.getAntiguedadDias()) : null;
    }

    /** "X año(s) Y mes(es) Z día(s)" entre ingreso y egreso. */
    private String antiguedadTexto(java.time.LocalDate ingreso, java.time.LocalDate egreso) {
        if (ingreso == null || egreso == null || egreso.isBefore(ingreso)) return "";
        java.time.Period p = java.time.Period.between(ingreso, egreso);
        return p.getYears() + " año(s) " + p.getMonths() + " mes(es) " + p.getDays() + " día(s)";
    }

    /** Total en palabras (guaraníes, entero). */
    private String enLetrasGs(BigDecimal monto) {
        BigDecimal v = monto != null ? monto : BigDecimal.ZERO;
        boolean neg = v.signum() < 0;
        String entero = v.abs().setScale(0, java.math.RoundingMode.HALF_UP).toPlainString();
        String palabras = numeroALetrasService.converter(entero, true);
        String txt = palabras != null ? palabras.trim() + " GUARANIES" : "";
        return neg ? "MENOS " + txt : txt;
    }

    private static boolean enGuaranies(Moneda m) {
        return m == null || MonedaService.esGuarani(m);
    }

    /** Un solo redondeo para el numero y las letras: tienen que decir el mismo importe. */
    private static BigDecimal enEscala(BigDecimal monto, Moneda m) {
        return (monto != null ? monto : BigDecimal.ZERO)
                .setScale(MonedaService.decimales(m), java.math.RoundingMode.HALF_UP);
    }

    /** El monto sin simbolo, con los decimales de su moneda. */
    private String numero(BigDecimal monto, Moneda m) {
        return enGuaranies(m) ? formatoGs.format(nz(monto))
                : ReciboLiquidacionService.numeroEnMoneda(enEscala(monto, m), m);
    }

    /** "CIEN DOLARES CON 50/100", "UN MILLON DE REALES CON 00/100". */
    private String enLetras(BigDecimal monto, Moneda m) {
        if (enGuaranies(m)) return enLetrasGs(monto);
        BigDecimal v = enEscala(monto, m);
        java.math.BigInteger entero = v.toBigInteger();
        String palabras = numeroALetrasService.converter(entero.toString(), true);
        if (palabras == null) return "";
        palabras = palabras.trim();
        String de = palabras.endsWith("MILLON") || palabras.endsWith("MILLONES") ? " DE " : " ";
        String nombre = m.getDenominacion() != null ? m.getDenominacion().trim().toUpperCase(java.util.Locale.ROOT) : "";
        String txt = palabras + de + (entero.equals(java.math.BigInteger.ONE) ? nombre : plural(nombre));
        return v.scale() == 0 ? txt : txt + " CON " + v.toPlainString().substring(v.toPlainString().indexOf('.') + 1)
                + "/1" + "0".repeat(v.scale());
    }

    /** Plural de la primera palabra: REAL → REALES, PESO ARG → PESOS ARG. */
    private static String plural(String nombre) {
        String[] p = nombre.split(" ", 2);
        if (p[0].isEmpty() || p[0].endsWith("S")) return nombre;
        String s = p[0] + ("AEIOU".indexOf(p[0].charAt(p[0].length() - 1)) >= 0 ? "S" : "ES");
        return p.length > 1 ? s + " " + p[1] : s;
    }

    public static class FiniquitoRow {
        private final String concepto;
        private final String monto;
        public FiniquitoRow(String concepto, String monto) { this.concepto = concepto; this.monto = monto; }
        public String getConcepto() { return concepto; }
        public String getMonto() { return monto; }
    }

    /** Reporte de vales pendientes (SOLICITADO + CONFIRMADO). */
    @Transactional(readOnly = true)
    public String reporteValesPendientesBase64() {
        List<com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto> filas = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (com.franco.dev.domain.rrhh.enums.ValeEstado est : new com.franco.dev.domain.rrhh.enums.ValeEstado[]{
                com.franco.dev.domain.rrhh.enums.ValeEstado.SOLICITADO, com.franco.dev.domain.rrhh.enums.ValeEstado.CONFIRMADO}) {
            for (com.franco.dev.domain.rrhh.Vale v : valeRepository.findByEstadoOrderByFechaDesc(est)) {
                // Lo que falta descontar: en un vale en cuotas, solo las pendientes (fila y total iguales).
                BigDecimal saldo = valeService.saldoPendiente(v);
                filas.add(new com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto(
                        nombreFuncionario(v.getFuncionario()), formatear(saldo),
                        v.getEstado() != null ? v.getEstado().name() : "",
                        v.getFecha() != null ? v.getFecha().toString() : ""));
                total = total.add(saldo);
            }
        }
        Map<String, Object> params = paramsGenericos("VALES PENDIENTES", "Vales solicitados / confirmados sin descontar",
                "Funcionario", "Monto", "Estado", "Fecha", "Total:", formatear(total));
        return generarGenerico(params, filas);
    }

    /** Reporte de préstamos activos con saldo pendiente. */
    @Transactional(readOnly = true)
    public String reportePrestamosActivosBase64() {
        List<com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto> filas = new ArrayList<>();
        BigDecimal totalSaldo = BigDecimal.ZERO;
        for (com.franco.dev.domain.rrhh.Prestamo p : prestamoRepository.findByEstadoOrderByFechaInicioDesc(
                com.franco.dev.domain.rrhh.enums.PrestamoEstado.ACTIVO)) {
            BigDecimal tot = p.getMontoTotal() != null ? p.getMontoTotal() : BigDecimal.ZERO;
            BigDecimal pag = p.getMontoPagado() != null ? p.getMontoPagado() : BigDecimal.ZERO;
            BigDecimal saldo = tot.subtract(pag).max(BigDecimal.ZERO);
            filas.add(new com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto(
                    nombreFuncionario(p.getFuncionario()), formatear(tot), formatear(saldo),
                    p.getEstado() != null ? p.getEstado().name() : ""));
            totalSaldo = totalSaldo.add(saldo);
        }
        Map<String, Object> params = paramsGenericos("PRESTAMOS ACTIVOS", "Prestamos a funcionarios con saldo pendiente",
                "Funcionario", "Monto total", "Saldo", "Estado", "Total saldo:", formatear(totalSaldo));
        return generarGenerico(params, filas);
    }

    /** Reporte de aguinaldos del año. */
    @Transactional(readOnly = true)
    public String reporteAguinaldoAnualBase64(Integer anio) {
        if (anio == null) throw new GraphQLException("Anio requerido");
        List<com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto> filas = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (com.franco.dev.domain.rrhh.Aguinaldo a : aguinaldoRepository.findByAnioOrderByIdAsc(anio)) {
            filas.add(new com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto(
                    nombreFuncionario(a.getFuncionario()),
                    String.valueOf(a.getMesesTrabajados() != null ? a.getMesesTrabajados() : 0),
                    formatear(a.getMontoCalculado()),
                    a.getEstado() != null ? a.getEstado().name() : ""));
            if (a.getMontoCalculado() != null) total = total.add(a.getMontoCalculado());
        }
        Map<String, Object> params = paramsGenericos("AGUINALDO " + anio, "Aguinaldo del anio " + anio,
                "Funcionario", "Meses", "Monto", "Estado", "Total:", formatear(total));
        return generarGenerico(params, filas);
    }

    // ===== Recibos firmables por registro (recibo-rrhh.jrxml) =====

    /** Recibo de vale / adelanto. anchoMm null = PDF A4; 58/80 = ticket. */
    @Transactional(readOnly = true)
    public String reciboValeBase64(Long id, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.Vale v = valeRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Vale no encontrado"));
        boolean adelanto = Boolean.TRUE.equals(v.getEsAdelanto());
        String concepto = (v.getMotivo() != null && v.getMotivo().getNombre() != null ? v.getMotivo().getNombre()
                : (adelanto ? "ADELANTO DE SALARIO" : "VALE"))
                + (v.getFecha() != null ? " (" + v.getFecha() + ")" : "");
        List<FiniquitoRow> filas = new ArrayList<>();
        filas.add(new FiniquitoRow(concepto, numero(v.getMonto(), v.getMoneda())));
        String clausula = "Recibí conforme, en concepto de " + (adelanto ? "adelanto de salario" : "vale") + ",";
        return reciboRrhh("RECIBO DE " + (adelanto ? "ADELANTO" : "VALE"), v.getId(), v.getFuncionario(), filas,
                nz(v.getMonto()), v.getMoneda(), clausula, v.getObservacion(), anchoMm, escpos);
    }

    /** Recibo / notificación de penalización. */
    @Transactional(readOnly = true)
    public String reciboPenalizacionBase64(Long id, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.Penalizacion p = penalizacionRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Penalizacion no encontrada"));
        String tipo = p.getTipo() != null ? p.getTipo().name() : "PENALIZACION";
        String concepto = tipo + (p.getDescripcion() != null && !p.getDescripcion().isEmpty() ? " - " + p.getDescripcion() : "")
                + (p.getFecha() != null ? " (" + p.getFecha() + ")" : "");
        List<FiniquitoRow> filas = new ArrayList<>();
        filas.add(new FiniquitoRow(concepto, formatoGs.format(nz(p.getMonto()))));
        String clausula = "Tomo conocimiento de la penalización aplicada y su descuento correspondiente,";
        return reciboRrhh("RECIBO DE PENALIZACION", p.getId(), p.getFuncionario(), filas, nz(p.getMonto()), clausula,
                null, anchoMm, escpos);
    }

    /**
     * Acta de amonestacion, en PDF A4.
     *
     * <p>No usa recibo-rrhh.jrxml como los demas comprobantes: ese template tiene una sola
     * firma y una tabla de conceptos con monto, y una amonestacion no lleva plata y necesita
     * dos firmas (funcionario y empresa). Va con plantilla propia.</p>
     *
     * <p>Solo A4: dos firmas no entran legibles en 32/48 columnas de una termica.</p>
     */
    public String actaAdvertenciaBase64(Long id) {
        com.franco.dev.domain.rrhh.Penalizacion p = penalizacionRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Amonestacion no encontrada"));
        if (p.getTipo() != com.franco.dev.domain.rrhh.enums.PenalizacionTipo.ADVERTENCIA) {
            throw new GraphQLException("El acta solo aplica a amonestaciones (tipo ADVERTENCIA)");
        }

        java.util.Map<String, Object> params = new java.util.HashMap<>();
        params.put("empresa", razonSocialEmpresa());
        params.put("marcaAgua", imageService.getMarcaAguaReporte());
        params.put("ruc", rucEmpresa());
        params.put("direccionEmpresa", configuracionRrhhService.getString("EMPRESA_DIRECCION", ""));
        params.put("telefonoEmpresa", configuracionRrhhService.getString("EMPRESA_TELEFONO", ""));
        params.put("funcionario", p.getFuncionario() != null && p.getFuncionario().getPersona() != null
                ? p.getFuncionario().getPersona().getNombre() : "");
        params.put("documento", p.getFuncionario() != null && p.getFuncionario().getPersona() != null
                ? p.getFuncionario().getPersona().getDocumento() : "");
        params.put("cargo", p.getFuncionario() != null && p.getFuncionario().getCargo() != null
                ? p.getFuncionario().getCargo().getNombre() : null);
        params.put("numeroAdvertencia", p.getNumeroAdvertencia() != null ? p.getNumeroAdvertencia().toString() : "");
        params.put("motivo", p.getDescripcion() != null ? p.getDescripcion() : "");
        // Si no se cargo la fecha del hecho, vale la del registro.
        java.time.LocalDate hecho = p.getFechaHecho() != null ? p.getFechaHecho() : p.getFecha();
        params.put("fechaHecho", hecho != null ? hecho.toString() : "");
        params.put("fecha", java.time.LocalDate.now().toString());
        params.put("ciudad", p.getFuncionario() != null && p.getFuncionario().getSucursal() != null
                && p.getFuncionario().getSucursal().getCiudad() != null
                ? p.getFuncionario().getSucursal().getCiudad().getDescripcion() : "");

        try (java.io.InputStream in = new org.springframework.core.io.ClassPathResource(
                "reports/acta-advertencia.jrxml").getInputStream()) {
            net.sf.jasperreports.engine.JasperReport jr =
                    net.sf.jasperreports.engine.JasperCompileManager.compileReport(in);
            net.sf.jasperreports.engine.JasperPrint print =
                    net.sf.jasperreports.engine.JasperFillManager.fillReport(jr, params,
                            new net.sf.jasperreports.engine.JREmptyDataSource());
            byte[] pdf = net.sf.jasperreports.engine.JasperExportManager.exportReportToPdf(print);
            return java.util.Base64.getEncoder().encodeToString(pdf);
        } catch (Exception e) {
            throw new GraphQLException("Error generando el acta: " + e.getMessage());
        }
    }

    /** RUC de la empresa emisora, para el encabezado. */
    private String rucEmpresa() {
        java.util.List<com.franco.dev.domain.empresarial.ConfiguracionGeneral> all = configuracionGeneralService.findAll2();
        com.franco.dev.domain.empresarial.ConfiguracionGeneral cg = all != null && !all.isEmpty() ? all.get(0) : null;
        return cg != null && cg.getRuc() != null ? cg.getRuc() : "";
    }

    /** Recibo de aguinaldo. */
    @Transactional(readOnly = true)
    public String reciboAguinaldoBase64(Long id, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.Aguinaldo a = aguinaldoRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Aguinaldo no encontrado"));
        String concepto = "AGUINALDO " + (a.getAnio() != null ? a.getAnio() : "")
                + (a.getMesesTrabajados() != null ? " (" + a.getMesesTrabajados() + " meses)" : "");
        List<FiniquitoRow> filas = new ArrayList<>();
        // La entidad no lleva moneda: se paga en la del funcionario (AguinaldoService.pagar).
        Moneda moneda = a.getFuncionario() != null ? a.getFuncionario().getMoneda() : null;
        filas.add(new FiniquitoRow(concepto, numero(a.getMontoCalculado(), moneda)));
        String clausula = "Recibí conforme, en concepto de aguinaldo,";
        return reciboRrhh("RECIBO DE AGUINALDO", a.getId(), a.getFuncionario(), filas, nz(a.getMontoCalculado()), moneda, clausula,
                null, anchoMm, escpos);
    }

    /** Recibo de entrega de préstamo (desembolso al funcionario). */
    @Transactional(readOnly = true)
    public String reciboPrestamoBase64(Long id, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.Prestamo p = prestamoRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Prestamo no encontrado"));
        String concepto = "PRESTAMO"
                + (p.getDescripcion() != null && !p.getDescripcion().isEmpty() ? " - " + p.getDescripcion() : "")
                + (p.getCantidadCuotas() != null ? " (" + p.getCantidadCuotas() + " cuotas)" : "");
        List<FiniquitoRow> filas = new ArrayList<>();
        filas.add(new FiniquitoRow(concepto, numero(p.getMontoTotal(), p.getMoneda())));
        String clausula = "Recibí conforme el importe entregado en concepto de préstamo, a descontar en las cuotas pactadas,";
        return reciboRrhh("RECIBO DE PRESTAMO", p.getId(), p.getFuncionario(), filas, nz(p.getMontoTotal()), p.getMoneda(), clausula,
                p.getObservacion(), anchoMm, escpos);
    }

    /** Recibo de bono. */
    @Transactional(readOnly = true)
    public String reciboBonoBase64(Long id, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.Bono b = bonoRepository.findById(id)
                .orElseThrow(() -> new GraphQLException("Bono no encontrado"));
        String tipo = b.getTipo() != null ? b.getTipo().name() : "BONO";
        String concepto = tipo + (b.getMotivo() != null && !b.getMotivo().isEmpty() ? " - " + b.getMotivo() : "")
                + (b.getFecha() != null ? " (" + b.getFecha() + ")" : "");
        List<FiniquitoRow> filas = new ArrayList<>();
        filas.add(new FiniquitoRow(concepto, formatoGs.format(nz(b.getMonto()))));
        String clausula = "Recibí conforme, en concepto de bono,";
        return reciboRrhh("RECIBO DE BONO", b.getId(), b.getFuncionario(), filas, nz(b.getMonto()), clausula,
                null, anchoMm, escpos);
    }

    /**
     * Recibo de un solo item de una liquidacion de sueldo: HABER → recibo, DESCUENTO →
     * constancia de descuento. Vale en BORRADOR, APROBADA o PAGADA; no en ANULADA.
     */
    @Transactional(readOnly = true)
    public String reciboItemLiquidacionBase64(Long itemId, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.LiquidacionItem it = liquidacionItemRepository.findById(itemId)
                .orElseThrow(() -> new GraphQLException("Item no encontrado"));
        LiquidacionSueldo liq = it.getLiquidacion();
        if (liq == null) throw new GraphQLException("El item no pertenece a ninguna liquidacion");
        validarEstadoParaReciboItem(liq.getEstado() != null ? liq.getEstado().name() : null);
        String concepto = ReciboLiquidacionService.conMonedaOrigen(conceptoItem(it.getDescripcion(), it.getCodigo()), it);
        String origen = "Liquidacion de sueldo" + (liq.getPeriodo() != null ? " " + liq.getPeriodo() : "");
        return reciboItem(it.getTipo(), concepto, it.getMonto(), liq.getId(), liq.getFuncionario(), origen,
                anchoMm, escpos);
    }

    /** Recibo de un solo item de una liquidacion final (finiquito). Mismas reglas que el de sueldo. */
    @Transactional(readOnly = true)
    public String reciboItemLiquidacionFinalBase64(Long itemId, Integer anchoMm, boolean escpos) {
        com.franco.dev.domain.rrhh.LiquidacionFinalItem it = liquidacionFinalItemRepository.findById(itemId)
                .orElseThrow(() -> new GraphQLException("Item no encontrado"));
        com.franco.dev.domain.rrhh.LiquidacionFinal lf = it.getLiquidacionFinal();
        if (lf == null) throw new GraphQLException("El item no pertenece a ninguna liquidacion final");
        validarEstadoParaReciboItem(lf.getEstado() != null ? lf.getEstado().name() : null);
        String concepto = ReciboLiquidacionService.conMonedaOrigen(
                conceptoItem(it.getDescripcion(), it.getConcepto() != null ? it.getConcepto().name() : null),
                it.getMoneda(), it.getMontoMoneda(), lf.getMoneda());
        String origen = "Liquidacion final";
        return reciboItem(it.getTipo(), concepto, it.getMonto(), lf.getId(), lf.getFuncionario(), origen,
                anchoMm, escpos);
    }

    /** Los dos enums de estado (sueldo y final) comparten los nombres BORRADOR, APROBADA y PAGADA. */
    private void validarEstadoParaReciboItem(String estado) {
        if (!"BORRADOR".equals(estado) && !"APROBADA".equals(estado) && !"PAGADA".equals(estado)) {
            throw new GraphQLException("No se puede generar el recibo de un item con la liquidacion " + estado);
        }
    }

    /** Descripcion del item; si no tiene, el codigo o concepto legible (BONO_MANUAL → BONO MANUAL). */
    private String conceptoItem(String descripcion, String codigo) {
        if (descripcion != null && !descripcion.trim().isEmpty()) return descripcion.trim();
        return codigo != null ? codigo.replace('_', ' ') : "ITEM";
    }

    /**
     * Arma el recibo de un item. El numero del titulo es el de la liquidacion (el que se busca
     * en la lista a partir del papel); el periodo va en la observacion y no en el
     * titulo, porque el titulo del A4 tiene ancho fijo y Jasper lo recorta sin avisar.
     */
    private String reciboItem(com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo tipo, String concepto,
                              BigDecimal monto, Long liquidacionId, Funcionario f, String origen,
                              Integer anchoMm, boolean escpos) {
        if (monto == null || monto.signum() <= 0) {
            throw new GraphQLException("El item no tiene monto: no hay nada que firmar");
        }
        boolean descuento = tipo == com.franco.dev.domain.rrhh.enums.LiquidacionItemTipo.DESCUENTO;
        String titulo = descuento ? "CONSTANCIA DE DESCUENTO" : "RECIBO DE LIQUIDACION";
        String clausula = descuento
                ? "Tomo conocimiento y acepto el descuento en concepto de " + concepto + ","
                : "Recibí conforme, en concepto de " + concepto + ",";
        List<FiniquitoRow> filas = new ArrayList<>();
        filas.add(new FiniquitoRow(concepto, formatoGs.format(monto)));
        return reciboRrhh(titulo, liquidacionId, f, filas, monto, clausula, origen, anchoMm, escpos);
    }

    /**
     * Titulo del recibo con el numero del registro que lo origina (id del vale, del bono...),
     * para poder ubicar el registro a partir del papel firmado.
     */
    static String tituloConNumero(String titulo, Long id) {
        return id != null ? titulo + " Nro. " + id : titulo;
    }

    /**
     * Builder común de los recibos firmables.
     * - escpos=true → payload ESC/POS base64 (ticket térmico, para print-local del cliente).
     * - escpos=false: anchoMm null → PDF A4; 58/80 → PDF ticket angosto (preview en visor).
     *
     * @param numero      id del registro; va en el titulo
     * @param observacion texto libre del registro, o null si la entidad no tiene
     */
    private String reciboRrhh(String titulo, Long numero, Funcionario f, List<FiniquitoRow> filas, BigDecimal total,
                              String clausula, String observacion, Integer anchoMm, boolean escpos) {
        return reciboRrhh(titulo, numero, f, filas, total, null, clausula, observacion, anchoMm, escpos);
    }

    /** Igual, con el total en la moneda del registro (#836). Sin moneda, guaraníes. */
    private String reciboRrhh(String titulo, Long numero, Funcionario f, List<FiniquitoRow> filas, BigDecimal total,
                              Moneda moneda, String clausula, String observacion, Integer anchoMm, boolean escpos) {
        if (filas.isEmpty()) filas.add(new FiniquitoRow("-", "0"));
        String tituloNumerado = tituloConNumero(titulo, numero);
        String obs = com.franco.dev.utilitarios.print.ReciboTicketEscPos.textoEnUnaLinea(observacion);
        if (escpos) {
            List<com.franco.dev.utilitarios.print.ReciboTicketEscPos.Row> rows = new ArrayList<>();
            for (FiniquitoRow r : filas) {
                rows.add(new com.franco.dev.utilitarios.print.ReciboTicketEscPos.Row(r.getConcepto(), r.getMonto()));
            }
            return com.franco.dev.utilitarios.print.ReciboTicketEscPos.build(
                    razonSocialEmpresa(), tituloNumerado, nombreFuncionario(f), documentoOf(f), LocalDate.now().toString(),
                    rows, enGuaranies(moneda) ? "Gs" : ReciboLiquidacionService.simbolo(moneda), numero(total, moneda),
                    enLetras(total, moneda), clausula, obs, anchoMm);
        }
        Map<String, Object> params = new HashMap<>();
        params.put("empresa", razonSocialEmpresa());
        if (anchoMm == null) params.put("marcaAgua", imageService.getMarcaAguaReporte());   // solo el A4 lleva marca de agua
        params.put("titulo", tituloNumerado);
        params.put("observacion", obs);
        params.put("funcionario", nombreFuncionario(f));
        params.put("documento", documentoOf(f));
        params.put("fecha", LocalDate.now().toString());
        params.put("clausula", clausula);
        // Sin put, la plantilla usa su valor por defecto ("Gs."); un null explicito se imprimiria.
        if (!enGuaranies(moneda)) params.put("simbolo", ReciboLiquidacionService.simbolo(moneda));
        params.put("total", numero(total, moneda));
        params.put("totalEnLetras", enLetras(total, moneda));
        return generar(plantillaRecibo(anchoMm), params, filas);
    }

    /** Elige la plantilla según el formato: A4 (null) o ticket 58/80mm. */
    private String plantillaRecibo(Integer anchoMm) {
        if (anchoMm == null) return "reports/recibo-rrhh.jrxml";
        return anchoMm >= 80 ? "reports/recibo-ticket-80.jrxml" : "reports/recibo-ticket-58.jrxml";
    }

    private BigDecimal nz(BigDecimal v) { return v != null ? v : BigDecimal.ZERO; }

    private String documentoOf(Funcionario f) {
        return f != null && f.getPersona() != null && f.getPersona().getDocumento() != null
                ? f.getPersona().getDocumento() : "";
    }

    private Map<String, Object> paramsGenericos(String titulo, String subtitulo, String h1, String h2, String h3, String h4,
                                                String totalLabel, String totalValue) {
        Map<String, Object> params = new HashMap<>();
        params.put("empresa", "");
        params.put("titulo", titulo);
        params.put("subtitulo", subtitulo);
        params.put("fecha", LocalDate.now().toString());
        params.put("h1", h1); params.put("h2", h2); params.put("h3", h3); params.put("h4", h4);
        params.put("totalLabel", totalLabel); params.put("totalValue", totalValue);
        return params;
    }

    private String generarGenerico(Map<String, Object> params, List<com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto> filas) {
        if (filas.isEmpty()) filas.add(new com.franco.dev.service.rrhh.dto.ReporteGenericoRowDto("SIN DATOS", "", "", ""));
        return generar("reports/reporte-rrhh-generico.jrxml", params, filas);
    }

    private String generar(String classpathReport, Map<String, Object> params, List<?> filas) {
        try (InputStream jrxmlStream = new ClassPathResource(classpathReport).getInputStream()) {
            JasperReport jasperReport = JasperCompileManager.compileReport(jrxmlStream);
            JRBeanCollectionDataSource dataSource = new JRBeanCollectionDataSource(filas);
            JasperPrint jasperPrint = JasperFillManager.fillReport(jasperReport, params, dataSource);
            byte[] pdfBytes = JasperExportManager.exportReportToPdf(jasperPrint);
            return java.util.Base64.getEncoder().encodeToString(pdfBytes);
        } catch (Exception e) {
            throw new GraphQLException("Error generando el reporte: " + e.getMessage());
        }
    }

    private void validarPeriodo(String periodo) {
        if (periodo == null || !periodo.matches("\\d{4}-\\d{2}")) {
            throw new GraphQLException("Periodo invalido, se espera 'YYYY-MM'");
        }
    }

    private String formatear(BigDecimal valor) {
        return formato.format(valor != null ? valor : BigDecimal.ZERO);
    }

    /** Ciudad de la sucursal del funcionario, o null si no tiene sucursal (o la sucursal no tiene ciudad). */
    private Long ciudadDe(Funcionario f) {
        if (f == null || f.getSucursal() == null || f.getSucursal().getCiudad() == null) {
            return null;
        }
        return f.getSucursal().getCiudad().getId();
    }

    /** Subtitulo del reporte segun el filtro aplicado. */
    private String nombreCiudad(Long ciudadId, boolean soloSinCiudad) {
        if (soloSinCiudad) return "SIN CIUDAD ASIGNADA";
        if (ciudadId == null) return "TODAS LAS CIUDADES";
        return ciudadService.findById(ciudadId)
                .map(c -> c.getDescripcion() != null ? c.getDescripcion() : "")
                .orElse("");
    }

    private String nombreFuncionario(Funcionario f) {
        if (f != null && f.getPersona() != null && f.getPersona().getNombre() != null) {
            return f.getPersona().getNombre();
        }
        return f != null && f.getId() != null ? "#" + f.getId() : "";
    }

    private String empresa(String periodo) {
        return empresa(periodo, null, false);
    }

    /**
     * Encabezado: nombre de la primera sucursal del período. Respeta el filtro de ciudad,
     * porque si no un reporte acotado a una ciudad quedaba encabezado con la sucursal de
     * otra. Para el corte "sin ciudad" no hay sucursal que mostrar y queda vacío.
     */
    private String empresa(String periodo, Long ciudadId, boolean soloSinCiudad) {
        if (soloSinCiudad) return "";
        for (LiquidacionSueldo l : liquidacionSueldoRepository.findByPeriodoOrderByIdAsc(periodo)) {
            if (l.getFuncionario() != null && l.getFuncionario().getSucursal() != null
                    && l.getFuncionario().getSucursal().getNombre() != null) {
                if (ciudadId != null && !ciudadId.equals(ciudadDe(l.getFuncionario()))) {
                    continue;
                }
                return l.getFuncionario().getSucursal().getNombre();
            }
        }
        return "";
    }
}
