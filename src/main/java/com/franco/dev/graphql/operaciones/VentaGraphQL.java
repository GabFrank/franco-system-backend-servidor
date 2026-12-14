package com.franco.dev.graphql.operaciones;

import com.franco.dev.service.financiero.CotizacionesDeVentas;
import com.franco.dev.service.financiero.MonedaDeSalida;
import com.franco.dev.service.financiero.MonedaDeSalidaService;
import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.FacturaLegal;
import com.franco.dev.domain.financiero.FormaPago;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.operaciones.Cobro;
import com.franco.dev.domain.operaciones.Venta;

import com.franco.dev.domain.operaciones.VentaItem;

import com.franco.dev.domain.operaciones.VentaPorFuncionario;
import com.franco.dev.domain.operaciones.VentaPorSucursal;
import com.franco.dev.domain.operaciones.dto.LucroPorFuncionarioDto;
import com.franco.dev.domain.operaciones.dto.MovimientoReporteDetalladoDto;
import com.franco.dev.domain.operaciones.dto.ReporteVentaDetalladoDto;
import com.franco.dev.domain.operaciones.dto.VentaItemReporteDetalladoDto;
import com.franco.dev.domain.operaciones.dto.VentaObservacionReporteDetalladoDto;
import com.franco.dev.domain.operaciones.dto.VentaPorPeriodoV1Dto;
import com.franco.dev.domain.operaciones.enums.VentaEstado;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.Familia;
import com.franco.dev.domain.productos.Subfamilia;
import com.franco.dev.graphql.financiero.FacturaLegalGraphQL;
import com.franco.dev.graphql.financiero.PdvCajaGraphQL;
import com.franco.dev.graphql.financiero.VentaCreditoGraphQL;
import com.franco.dev.graphql.operaciones.input.LucroPorFuncionarioResponse;
import com.franco.dev.graphql.operaciones.input.LucroPorFuncionarioSummary;
import com.franco.dev.graphql.operaciones.input.CobroDetalleInput;
import com.franco.dev.graphql.operaciones.input.CobroInput;
import com.franco.dev.graphql.operaciones.input.VentaInput;
import com.franco.dev.graphql.operaciones.input.VentaItemInput;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.FormaPagoService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.financiero.MovimientoCajaService;
import com.franco.dev.service.financiero.PdvCajaService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.operaciones.DeliveryService;
import com.franco.dev.service.operaciones.PrecioCobrado;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaObservacionService;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.impresion.DatosCajaReporte;
import com.franco.dev.service.financiero.ConteoService;
import com.franco.dev.domain.financiero.Conteo;
import com.franco.dev.domain.financiero.PdvCaja;
import com.franco.dev.service.operaciones.VentaService;
import com.franco.dev.domain.operaciones.CobroDetalle;
import com.franco.dev.domain.operaciones.dto.ReporteVentaItemDto;
import com.franco.dev.domain.operaciones.VentaObservacion;
import com.franco.dev.service.operaciones.CobroDetalleService;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.productos.CostosPorProductoService;
import com.franco.dev.service.productos.FamiliaService;
import com.franco.dev.service.productos.ProductoService;
import com.franco.dev.service.productos.SubFamiliaService;
import com.franco.dev.service.reports.TicketReportService;
import com.franco.dev.service.utils.ImageService;
import com.franco.dev.service.utils.PrintingService;
import com.franco.dev.utilitarios.print.TicketFormato;
import com.franco.dev.utilitarios.print.escpos.EscPos;
import com.franco.dev.utilitarios.print.escpos.EscPosConst;
import com.franco.dev.utilitarios.print.escpos.Style;
import com.franco.dev.utilitarios.print.escpos.barcode.QRCode;
import com.franco.dev.utilitarios.print.escpos.image.*;
import com.franco.dev.utilitarios.print.output.PrinterOutputStream;
import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import net.sf.jasperreports.engine.data.JRBeanCollectionDataSource;
import org.modelmapper.ModelMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.franco.dev.utilitarios.Paginacion;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.print.PrintService;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.OutputStream;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static com.franco.dev.service.utils.PrintingService.resize;

@Component
public class VentaGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver {

    private static final Logger log = LoggerFactory.getLogger(VentaGraphQL.class);
    @Autowired
    public VentaItemGraphQL ventaItemGraphQL;
    @Autowired
    public CobroGraphQL cobroGraphQL;
    @Autowired
    private VentaService service;
    @Autowired
    private TesoreriaSecurityService seg;
    @Autowired
    private VentaItemService ventaItemService;
    @Autowired
    private UsuarioService usuarioService;
    @Autowired
    private ClienteService clienteService;
    @Autowired
    private FormaPagoService formaPagoService;
    @Autowired
    private PdvCajaService pdvCajaService;
    @Autowired
    private TicketReportService ticketReportService;
    @Autowired
    private ImageService imageService;
    @Autowired
    private SucursalService sucursalService;
    @Autowired
    private MovimientoCajaService movimientoCajaService;

    @Autowired
    private ProductoService productoService;
    @Autowired
    private PrintingService printingService;
    @Autowired
    private DeliveryService deliveryService;
    @Autowired
    private CostosPorProductoService costosPorProductoService;

    @Autowired
    private VentaCreditoGraphQL ventaCreditoGraphQL;

    @Autowired
    private FacturaLegalGraphQL facturaLegalGraphQL;

    @Autowired
    private MultiTenantService multiTenantService;

    @Autowired
    private ImpresionService impresionService;
    @Autowired
    private MonedaDeSalidaService monedaDeSalidaService;

    @Autowired
    private CobroDetalleService cobroDetalleService;

    @Autowired
    private ConteoService conteoService;

    @Autowired
    private VentaObservacionService ventaObservacionService;

    @Autowired
    private MonedaService monedaService;

    @Autowired
    private FamiliaService familiaService;

    @Autowired
    private SubFamiliaService subFamiliaService;

    private Sucursal sucursal;

    public Optional<Venta> venta(Long id, Long sucId) {
        return service.findById(new EmbebedPrimaryKey(id, sucId));
    }

    public List<Venta> ventas(int page, int size, Long sucId) {
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    // public List<Venta> ventaSearch(String texto){
    // return service.findByAll(texto);
    // }

    public Venta saveVenta(VentaInput ventaInput, List<VentaItemInput> ventaItemList, CobroInput cobroInput,
            List<CobroDetalleInput> cobroDetalleList, Boolean ticket, String printerName, String local)
            throws Exception {
        seg.requireSuperusuario(); // antes de crear el cobro: ningún cliente la llama al central
        Venta venta = null;
        Cobro cobro = cobroGraphQL.saveCobro(cobroInput, cobroDetalleList, ventaInput.getCajaId());
        List<VentaItem> ventaItemList1 = new ArrayList<>();
        if (cobro != null) {
            ModelMapper m = new ModelMapper();
            Venta e = m.map(ventaInput, Venta.class);
            if (ventaInput.getUsuarioId() != null)
                e.setUsuario(usuarioService.findById(ventaInput.getUsuarioId()).orElse(null));
            if (ventaInput.getClienteId() != null)
                e.setCliente(clienteService.findById(ventaInput.getClienteId()).orElse(null));
            if (ventaInput.getFormaPagoId() != null)
                e.setFormaPago(formaPagoService.findById(ventaInput.getFormaPagoId()).orElse(null));
            if (ventaInput.getCajaId() != null)
                e.setCaja(pdvCajaService.findById(e.getCaja().getId(), e.getCaja().getSucursalId()));
            if (ventaInput.getDeliveryId() != null)
                e.setDelivery(deliveryService
                        .findById(new EmbebedPrimaryKey(ventaInput.getDeliveryId(), ventaInput.getSucursalId()))
                        .orElse(null));
            e.setCobro(cobro);
            venta = service.save(e);
            if (venta != null) {
                ventaItemList1 = ventaItemGraphQL.saveVentaItemList(ventaItemList, venta.getId());
            }
        }
        if (venta.getId() == null) {
            deshacerVenta(venta, cobro, venta.getSucursalId());
        } else {
            try {
                if (ticket)
                    printTicket58mm(venta, cobro, ventaItemList1, cobroDetalleList, false, printerName, local);
            } catch (Exception e) {
                // La venta ya quedo guardada: un fallo de impresion no la deshace, y por eso no se
                // relanza. Pero tiene que quedar rastro, o el unico aviso es el reclamo del cliente
                // por un ticket que no salio.
                log.warn("saveVenta: la venta {}/{} se guardo pero el ticket no se imprimio",
                        venta.getId(), venta.getSucursalId(), e);
                return venta;
            }
        }
        return venta;
    }

    public Boolean deleteVenta(Long id, Long sucId) {
        seg.requireCancelarVenta();
        Boolean ok = service.deleteById(new EmbebedPrimaryKey(id, sucId));
        return ok;
    }

    public Long countVenta() {
        return service.count();
    }

    public void deshacerVenta(Venta venta, Cobro cobro, Long sucId) {
        if (cobro != null) {
            cobroGraphQL.borrarCobro(cobro.getId(), sucId);
        }
    }

    /** Imprime en la cola {@code printerName} del host. Devuelve false si esa impresora no existe. */
    public boolean printTicket58mm(Venta venta, Cobro cobro, List<VentaItem> ventaItemList,
            List<CobroDetalleInput> cobroDetalleList, Boolean reimpresion, String printerName, String local)
            throws Exception {
        PrintService selectedPrintService = printingService.getPrintService(printerName);
        if (selectedPrintService == null) {
            selectedPrintService = printingService.setPrintService(printerName);
        }
        if (selectedPrintService == null) {
            return false;
        }
        PrinterOutputStream printerOutputStream = new PrinterOutputStream(selectedPrintService);
        printTicket58mm(venta, cobro, ventaItemList, cobroDetalleList, reimpresion, local, printerOutputStream);
        printerOutputStream.close();
        return true;
    }

    /**
     * El mismo ticket escrito en {@code destino}, sin buscar impresora ("Imprimir desde esta PC" lo pide en
     * memoria: ticketEscpos VENTA).
     */
    public void printTicket58mm(Venta venta, Cobro cobro, List<VentaItem> ventaItemList,
            List<CobroDetalleInput> cobroDetalleList, Boolean reimpresion, String local, OutputStream destino)
            throws Exception {
        // if (sucursal == null) {
        // sucursal = sucursalService.sucursalActual();
        // }
        Double descuento = 0.0;
        Double aumento = 0.0;
        Double vueltoGs = 0.0;
        Double vueltoRs = 0.0;
        Double vueltoDs = 0.0;
        Double pagadoGs = 0.0;
        Double pagadoRs = 0.0;
        Double pagadoDs = 0.0;
        for (CobroDetalleInput cdi : cobroDetalleList) {
            if (cdi.getAumento()) {
                aumento += cdi.getValor() * cdi.getCambio();
            }
            if (cdi.getDescuento()) {
                aumento += cdi.getValor() * cdi.getCambio();
            }
            if (cdi.getVuelto()) {
                if (cdi.getMonedaId() == 1) {
                    vueltoGs = cdi.getValor();
                }
                if (cdi.getMonedaId() == 2) {
                    vueltoRs = cdi.getValor();
                }
                if (cdi.getMonedaId() == 3) {
                    vueltoDs = cdi.getValor();
                }
            }
        }
        {
            // creating the EscPosImage, need buffered image and algorithm.
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");
            // Styles
            Style center = new Style().setJustification(EscPosConst.Justification.Center);

            QRCode qrCode = new QRCode();

            BufferedImage imageBufferedImage = ImageIO.read(new File(imageService.getImagePath() + "logo.png"));
            imageBufferedImage = resize(imageBufferedImage, 200, 100);
            RasterBitImageWrapper imageWrapper = new RasterBitImageWrapper();
            EscPos escpos = null;
            escpos = new EscPos(destino);
            Bitonal algorithm = new BitonalThreshold();
            EscPosImage escposImage = new EscPosImage(new CoffeeImageImpl(imageBufferedImage), algorithm);
            imageWrapper.setJustification(EscPosConst.Justification.Center);
            escpos.write(imageWrapper, escposImage);
            // escpos.writeLF(center, "Av. Paraguay c/ 30 de julio");
            // escpos.writeLF(center, "Salto del Guairá");
            if (reimpresion == true) {
                escpos.writeLF(center.setBold(true), "REIMPRESION");
            }
            if (sucursal != null) {
                escpos.writeLF(center, "Suc: " + sucursal.getNombre());
            }
            if (local != null) {
                escpos.writeLF(center, "Local: " + local);
            }
            escpos.writeLF(center.setBold(true), "Venta: " + venta.getId());

            if (venta.getUsuario().getPersona().getNombre().length() > 23) {
                escpos.writeLF("Cajero: " + venta.getUsuario().getPersona().getNombre().substring(0, 23));

            } else {
                escpos.writeLF("Cajero: " + venta.getUsuario().getPersona().getNombre());
            }

            escpos.writeLF("Fecha: " + venta.getCreadoEn().format(formatter));
            escpos.writeLF("--------------------------------");

            String lineaCliente = lineaCliente(venta.getCliente());
            if (lineaCliente != null) {
                escpos.writeLF(lineaCliente);
            }
            escpos.writeLF("Producto");
            escpos.writeLF("Cant    P.U                 P.T");
            escpos.writeLF("--------------------------------");
            for (VentaItem vi : ventaItemList) {
                String cantidad = vi.getCantidad().intValue() + " (" + vi.getPresentacion().getCantidad() + ")";
                escpos.writeLF(vi.getProducto().getDescripcion());
                escpos.write(new Style().setBold(true), cantidad);
                String valorUnitario = NumberFormat.getNumberInstance(Locale.GERMAN)
                        .format(PrecioCobrado.de(vi).intValue());
                String valorTotal = String
                        .valueOf(PrecioCobrado.de(vi).intValue() * vi.getCantidad().intValue());
                for (int i = 10; i > cantidad.length(); i--) {
                    escpos.write(" ");
                }
                escpos.write(valorUnitario);
                for (int i = 20 - valorUnitario.length(); i > valorTotal.length(); i--) {
                    escpos.write(" ");
                }
                escpos.writeLF(NumberFormat.getNumberInstance(Locale.GERMAN)
                        .format(PrecioCobrado.de(vi).intValue() * vi.getCantidad().intValue()));
            }
            escpos.writeLF("--------------------------------");
            String valorGs = NumberFormat.getNumberInstance(Locale.GERMAN).format(venta.getTotalGs().intValue());
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorGs);
            log.info(valorGs);
            escpos.write("Total Rs: ");
            String valorRs = TicketFormato.formatearTotalMoneda(venta.getTotalRs(), null);
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorRs);
            escpos.write("Total Ds: ");
            // String valorDs = NumberFormat.getNumberInstance(new Locale("sk",
            // "SK")).format(venta.getTotalDs());
            String valorDs = TicketFormato.formatearTotalMoneda(venta.getTotalDs(), null);
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorDs);

            if (sucursal != null && sucursal.getNroDelivery() != null) {
                escpos.write(center, "Delivery? Escaneá el código qr o escribinos al ");
                escpos.writeLF(center, sucursal.getNroDelivery());
            }
            // escpos.write(qrCode.setSize(5).setJustification(EscPosConst.Justification.Center),
            // "wa.me/595986128000");
            escpos.feed(1);
            escpos.writeLF(center.setBold(true), "GRACIAS POR LA PREFERENCIA");
            escpos.feed(5);
            escpos.close();
        }
    }

    /**
     * La venta a reimprimir desde la caja (por servidor o ticketEscpos VENTA): el dueño de su caja o ANALISIS
     * DE CAJA, como "Imprimir Cierre". Lanza si no existe o no tiene cobro.
     */
    public Venta ventaParaReimprimir(Long id, Long sucId) {
        Venta venta = sucId != null ? service.findById(new EmbebedPrimaryKey(id, sucId)).orElse(null) : null;
        if (venta == null) {
            throw new GraphQLException("La venta " + id + " (sucursal " + sucId + ") no existe");
        }
        seg.requireUsuarioORol(PdvCajaGraphQL.duenio(venta.getCaja()), TesoreriaSecurityService.ANALISIS_DE_CAJA);
        if (venta.getCobro() == null) {
            throw new GraphQLException("La venta " + id + " no tiene cobro: no se puede reimprimir");
        }
        return venta;
    }

    public Boolean reimprimirVenta(Long id, String printerName, String local, Long sucId) throws Exception {
        Venta venta = ventaParaReimprimir(id, sucId);
        FacturaLegal facturaLegal = facturaLegalGraphQL.facturaLegalPorVenta(venta.getId(), venta.getSucursalId());
        if (facturaLegal != null) {
            if (!Boolean.TRUE.equals(facturaLegalGraphQL.reimprimirFacturaLegal(facturaLegal.getId(),
                    venta.getSucursalId(), printerName))) {
                throw new GraphQLException("No se pudo reimprimir la factura");
            }
            return true;
        }
        List<VentaItem> ventaItemList = ventaItemGraphQL.ventaItemListPorVentaId(venta.getId(), sucId);
        if (!printTicket58mm(venta, venta.getCobro(), ventaItemList, new ArrayList<>(), true, printerName, local)) {
            throw new GraphQLException("No se encontró la impresora " + printerName + " en el servidor");
        }
        return true;
    }

    public Page<Venta> ventasPorCajaId(
            Long idVenta,
            Long idCaja,
            Integer page,
            Integer size,
            Boolean asc,
            Long sucId,
            Long formaPago,
            VentaEstado estado,
            Boolean isDelivery,
            Long monedaId,
            Boolean conDescuento,
            Boolean conAumento) {
        PdvCajaGraphQL.exigirLecturaDeCaja(seg, pdvCajaService, idCaja, sucId);

        // Sin page o sin size: primera pagina de 15 (antes, page sin size daba error) (#582)
        Pageable pageable = Paginacion.of(page, size);
        return service.onSearch(idVenta, idCaja, pageable, asc, sucId, formaPago, estado, isDelivery, monedaId,
                conDescuento, conAumento);
    }

    public Page<Venta> searchVenta(
            Long idVenta,
            Long idCaja,
            int page,
            int size,
            Boolean asc,
            Long sucId,
            Long formaPago,
            VentaEstado estado,
            Boolean isDelivery,
            Long monedaId,
            Boolean conDescuento,
            Boolean conAumento) {

        Pageable pageable = PageRequest.of(page, size);
        return service.onSearch(idVenta, idCaja, pageable, asc, sucId, formaPago, estado, isDelivery, monedaId,
                conDescuento, conAumento);
    }

    public List<VentaPorPeriodoV1Dto> ventaPorPeriodo(String inicio, String fin, Long sucId, Long monedaSalidaId) {
        CotizacionesDeVentas cotizaciones = monedaDeSalidaService.resolver(monedaSalidaId)
                .map(monedaDeSalidaService::cotizaciones).orElse(null);
        return service.ventaPorPeriodo(inicio, fin, sucId, cotizaciones);
    }

    public List<VentaPorSucursal> ventasPorSucursal(String inicio, String fin) {
        return service.ventaPorSucursal(inicio, fin);
    }

    public List<VentaPorSucursal> ventasPorSucursalAndUsuario(Long usuarioId, String inicio, String fin) {
        return service.ventaPorSucursalAndUsuario(usuarioId, inicio, fin);
    }

    public List<VentaPorFuncionario> ventasPorFuncionario(String inicio, String fin, Long sucId, Long usuarioId) {
        return service.ventasPorFuncionario(inicio, fin, sucId, usuarioId);
    }

    public List<com.franco.dev.domain.operaciones.VentaPorHora> ventasPorHora(String fecha, Long sucId) {
        return service.ventasPorHora(fecha, sucId);
    }

    public List<com.franco.dev.domain.operaciones.VentaPorMes> ventasPorMes(Integer anio, Long sucId) {
        return service.ventasPorMes(anio, sucId);
    }

    public Boolean cancelarVenta(Long id, Long sucId) {
        // Alterna: tambien reactiva una venta cancelada. Antes solo lo frenaba el desktop (issue #340).
        seg.requireCancelarVenta();
        Venta venta = service.findByIdAndSucursalId(id, sucId);
        return service.cancelarVenta(venta);
    }

    public Page<Venta> ventasGenericFilter(
            Long idVenta,
            Long idCaja,
            Integer page,
            Integer size,
            Boolean asc,
            Long sucId,
            Long formaPago,
            VentaEstado estado,
            Boolean isDelivery,
            Long monedaId,
            Boolean conDescuento,
            Boolean conAumento,
            Boolean conObservacion,
            Long clienteId,
            String fechaInicio,
            String fechaFin) {
        // Con caja es el detalle de esa caja (#562): mismo control que ventasPorCajaId
        if (idCaja != null) PdvCajaGraphQL.exigirLecturaDeCaja(seg, pdvCajaService, idCaja, sucId);

        // Sin page o sin size: primera pagina de 15 (antes, page sin size daba error) (#582)
        Pageable pageable = Paginacion.of(page, size);
        return service.onGenericSearch(
                idVenta,
                idCaja,
                pageable,
                asc,
                sucId,
                formaPago,
                estado,
                isDelivery,
                monedaId,
                conDescuento,
                conAumento,
                conObservacion,
                clienteId,
                fechaInicio, fechaFin);
    }

    /**
     * Acumulador de totales por forma de pago para los reportes de ventas.
     * Cada venta reparte su neto entre las formas de pago que realmente se
     * usaron, de modo que una venta mixta (parte efectivo, parte tarjeta) no
     * se imputa entera a la forma de pago del primer movimiento de cobro.
     */
    static class TotalesPorFormaPago {
        double general       = 0.0;
        double efectivo      = 0.0;
        double tarjeta       = 0.0;
        double convenio      = 0.0;
        double transferencia = 0.0;
        double otros         = 0.0;

        void acumular(String claveFormaPago, double valorGs) {
            general += valorGs;
            String desc = claveFormaPago != null ? claveFormaPago : "";
            if (desc.contains("EFECTIVO")) {
                efectivo += valorGs;
            } else if (desc.contains("TARJETA")) {
                tarjeta += valorGs;
            } else if (desc.contains("CONVENIO")) {
                convenio += valorGs;
            } else if (desc.contains("TRANSFERENCIA")) {
                transferencia += valorGs;
            } else {
                otros += valorGs;
            }
        }
    }

    /** Descuento y aumento (en Gs.) registrados en los movimientos de un cobro. */
    static class AjustesCobro {
        double descuento = 0.0;
        double aumento   = 0.0;
    }

    private static boolean esVerdadero(Boolean valor) {
        return valor != null && valor;
    }

    private static double valorEnGs(CobroDetalle cd) {
        double valor = cd.getValor() != null ? cd.getValor() : 0.0;
        double cambio = cd.getCambio() != null ? cd.getCambio() : 1.0;
        return valor * cambio;
    }

    private static String claveFormaPago(FormaPago fp) {
        return fp != null && fp.getDescripcion() != null
                ? fp.getDescripcion().toUpperCase() : "";
    }

    /**
     * Suma los descuentos y aumentos aplicados a una venta.
     *
     * No se usan los movimientos de PAGO para reconstruir el neto: hay cobros
     * que quedaron con dos juegos de movimientos (un recobro posterior sobre
     * el mismo cobro_id), asi que sumarlos duplica lo cobrado en alrededor del
     * 5% de las ventas. El descuento y el aumento, en cambio, son un unico
     * movimiento por cobro en mas del 99,8% de los casos.
     */
    static AjustesCobro ajustesDe(List<CobroDetalle> cobroDetalleList) {
        AjustesCobro ajustes = new AjustesCobro();
        if (cobroDetalleList == null) {
            return ajustes;
        }
        for (CobroDetalle cd : cobroDetalleList) {
            if (esVerdadero(cd.getPago()) || esVerdadero(cd.getVuelto())) {
                continue;
            }
            if (esVerdadero(cd.getDescuento())) {
                ajustes.descuento += valorEnGs(cd);
            } else if (esVerdadero(cd.getAumento())) {
                // Antes de 2024-10 la línea quedaba en negativo, pero el pago lo incluía igual.
                ajustes.aumento += Math.abs(valorEnGs(cd));
            }
        }
        return ajustes;
    }

    /** Totales de los movimientos de un cobro para la fila del reporte detallado. */
    static class TotalesMovimientos {
        double recibidoGs = 0.0;
        double recibidoRs = 0.0;
        double recibidoDs = 0.0;
        /** Pagos + vuelto, en Gs. */
        double recibido   = 0.0;
        double descuento  = 0.0;
        double aumento    = 0.0;
        double totalFinal = 0.0;
    }

    /**
     * Linea "Cliente: " del ticket de 58 mm (32 columnas): el nombre recortado a 22 caracteres solo si es mas largo.
     * {@code null} si no hay cliente o no tiene nombre: el ticket sale sin esa linea.
     */
    static String lineaCliente(Cliente cliente) {
        if (cliente == null || cliente.getPersona() == null || cliente.getPersona().getNombre() == null) {
            return null;
        }
        String nombre = cliente.getPersona().getNombre();
        return "Cliente: " + (nombre.length() > 22 ? nombre.substring(0, 22) : nombre);
    }

    /**
     * Suma los movimientos de un cobro por moneda. Solo cuentan GUARANI, REAL y
     * DOLAR; en guaranies se usa el valor tal cual, sin el cambio. El Total
     * final es lo recibido (pagos + vuelto): el descuento y el aumento ya
     * estan dentro del pago.
     */
    static TotalesMovimientos totalesDeMovimientos(List<CobroDetalle> cobroDetalleList) {
        TotalesMovimientos t = new TotalesMovimientos();
        if (cobroDetalleList == null) {
            return t;
        }
        for (CobroDetalle cd : cobroDetalleList) {
            String denominacion = cd.getMoneda() != null ? cd.getMoneda().getDenominacion() : null;
            boolean gs = "GUARANI".equals(denominacion);
            boolean rs = "REAL".equals(denominacion);
            boolean ds = "DOLAR".equals(denominacion);
            if (!gs && !rs && !ds) {
                continue;
            }
            double valor = cd.getValor() != null ? cd.getValor() : 0.0;
            double enGs = gs ? valor : valorEnGs(cd);
            if (esVerdadero(cd.getPago()) || esVerdadero(cd.getVuelto())) {
                if (gs) {
                    t.recibidoGs += valor;
                } else if (rs) {
                    t.recibidoRs += valor;
                } else {
                    t.recibidoDs += valor;
                }
                t.recibido += enGs;
                t.totalFinal += enGs;
            } else if (esVerdadero(cd.getAumento())) {
                // El pago ya trae el excedente: el aumento no suma al Total final (#454).
                t.aumento += Math.abs(enGs);
            } else if (esVerdadero(cd.getDescuento())) {
                t.descuento += enGs;
            }
        }
        return t;
    }

    /**
     * Reparte el neto de una venta entre las formas de pago efectivamente
     * usadas, en proporcion a lo pagado con cada una. Las proporciones salen
     * de los movimientos de cobro, pero el monto repartido es siempre el neto
     * de la venta, de modo que un cobro con movimientos duplicados desvia el
     * reparto entre columnas pero nunca el total.
     */
    static void repartirPorFormaPago(List<CobroDetalle> cobroDetalleList,
                                      FormaPago formaPagoVenta,
                                      double netoVenta,
                                      TotalesPorFormaPago totales) {
        Map<String, Double> pagadoPorFormaPago = new LinkedHashMap<>();
        double totalPagos = 0.0;
        if (cobroDetalleList != null) {
            for (CobroDetalle cd : cobroDetalleList) {
                if (!esVerdadero(cd.getPago()) && !esVerdadero(cd.getVuelto())) {
                    continue;
                }
                double valorGs = valorEnGs(cd);
                String clave = cd.getFormaPago() != null
                        ? claveFormaPago(cd.getFormaPago())
                        : claveFormaPago(formaPagoVenta);
                pagadoPorFormaPago.merge(clave, valorGs, Double::sum);
                totalPagos += valorGs;
            }
        }

        // Sin movimientos de pago utilizables, todo va a la forma de pago de la venta.
        if (pagadoPorFormaPago.size() <= 1 || totalPagos == 0.0) {
            String clave = pagadoPorFormaPago.isEmpty()
                    ? claveFormaPago(formaPagoVenta)
                    : pagadoPorFormaPago.keySet().iterator().next();
            totales.acumular(clave, netoVenta);
            return;
        }

        List<String> claves = new ArrayList<>(pagadoPorFormaPago.keySet());
        String ultima = claves.get(claves.size() - 1);
        double asignado = 0.0;
        for (String clave : claves) {
            if (clave.equals(ultima)) {
                continue;
            }
            double parte = netoVenta * (pagadoPorFormaPago.get(clave) / totalPagos);
            totales.acumular(clave, parte);
            asignado += parte;
        }
        // La ultima forma de pago absorbe el redondeo para que el reparto cierre.
        totales.acumular(ultima, netoVenta - asignado);
    }

    public String reporteGenericVentas(
            Long idVenta,
            Long idCaja,
            Long sucId,
            Long formaPago,
            VentaEstado estado,
            Boolean isDelivery,
            Long monedaId,
            Boolean conDescuento,
            Boolean conAumento,
            Boolean conObservacion,
            Long clienteId,
            String fechaInicio,
            String fechaFin,
            Long usuarioId,
            Long monedaSalidaId) {
        // La caja se filtra solo por id: sin sucursal se mezclaría la caja de igual número de todas las sucursales
        if (idCaja != null && sucId == null) {
            throw new GraphQLException("Para el reporte de una caja hace falta su sucursal");
        }
        // Con caja, el mismo acceso que su lista de ventas (dueño o lectura de caja): el PDF lleva sus conteos y balance
        if (idCaja != null) PdvCajaGraphQL.exigirLecturaDeCaja(seg, pdvCajaService, idCaja, sucId);

        // Cargar todas las ventas sin límite de paginación
        Pageable allPages = PageRequest.of(0, Integer.MAX_VALUE);
        Page<Venta> ventaPage = service.onGenericSearch(
                idVenta, idCaja, allPages, false,
                sucId, formaPago, estado, isDelivery, monedaId,
                conDescuento, conAumento, conObservacion, clienteId,
                fechaInicio, fechaFin);

        List<Venta> ventas = ventaPage.getContent();

        // Moneda de salida (#745): cada venta pasa a esa moneda con su propia cotización.
        Optional<MonedaDeSalida> salida = monedaDeSalidaService.resolver(monedaSalidaId);
        CotizacionesDeVentas cotizaciones = salida.map(monedaDeSalidaService::cotizaciones).orElse(null);

        // Acumuladores de totales por forma de pago (en Gs.)
        TotalesPorFormaPago totales = new TotalesPorFormaPago();
        double totalDescuentos = 0.0;
        double totalCanceladas = 0.0;

        List<ReporteVentaItemDto> itemList = new ArrayList<>();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

        for (Venta v : ventas) {
            double ventaTotalGs = v.getTotalGs() != null ? v.getTotalGs() : 0.0;
            double f = cotizaciones != null ? cotizaciones.factor(v) : 1.0;

            // Resolver forma de pago y moneda usando la lógica del VentaResolver:
            // si la venta no tiene formaPago directo, buscar en el cobro
            FormaPago fp = v.getFormaPago();
            Moneda moneda = null;
            List<CobroDetalle> cobroDetalleList = new ArrayList<>();
            if (v.getCobro() != null) {
                List<CobroDetalle> detalles = cobroDetalleService.findByCobroId(
                        v.getCobro().getId(), v.getSucursalId());
                if (detalles != null && !detalles.isEmpty()) {
                    cobroDetalleList = detalles;
                    CobroDetalle primerDetalle = detalles.get(0);
                    if (fp == null) {
                        fp = primerDetalle.getFormaPago();
                    }
                    moneda = primerDetalle.getMoneda();
                }
            }

            // Las ventas canceladas se siguen listando, pero no suman al total:
            // se acumulan aparte para mostrarlas como línea propia del resumen.
            if (v.getEstado() == VentaEstado.CANCELADA) {
                totalCanceladas += ventaTotalGs * f;
            } else {
                AjustesCobro ajustes = ajustesDe(cobroDetalleList);
                totalDescuentos += ajustes.descuento * f;
                repartirPorFormaPago(cobroDetalleList, fp,
                        (ventaTotalGs - ajustes.descuento + ajustes.aumento) * f, totales);
            }

            // Construir fila para el reporte
            ReporteVentaItemDto dto = new ReporteVentaItemDto();
            dto.setVentaId(v.getId());
            dto.setSucursal(v.getSucursal() != null ? v.getSucursal().getNombre() : "");
            dto.setCliente(v.getCliente() != null && v.getCliente().getPersona() != null
                    ? v.getCliente().getPersona().getNombre() : "");
            dto.setFecha(v.getCreadoEn() != null ? v.getCreadoEn().format(formatter) : "");
            dto.setFormaPago(fp != null && fp.getDescripcion() != null ? fp.getDescripcion() : "");
            dto.setMoneda(moneda != null && moneda.getDenominacion() != null ? moneda.getDenominacion() : "");
            dto.setEstado(v.getEstado() != null ? v.getEstado().toString() : "");
            dto.setTotalGs(ventaTotalGs * f);
            itemList.add(dto);
        }

        if (cotizaciones != null) cotizaciones.exigirCotizaciones();

        // Resolver nombres reales de los filtros
        Usuario usuario = usuarioId != null
                ? usuarioService.findById(usuarioId).orElse(null) : null;

        String filtroSucursalStr;
        if (sucId != null) {
            Sucursal suc = sucursalService.findById(sucId).orElse(null);
            filtroSucursalStr = suc != null ? suc.getNombre() : "Sucursal " + sucId;
        } else {
            filtroSucursalStr = "Todas";
        }

        String filtroFpStr;
        if (formaPago != null) {
            FormaPago fp = formaPagoService.findById(formaPago).orElse(null);
            filtroFpStr = fp != null ? fp.getDescripcion() : "FormaPago " + formaPago;
        } else {
            filtroFpStr = "Todas";
        }

        String filtroMonedaStr;
        if (monedaId != null) {
            Moneda m = monedaService.findById(monedaId).orElse(null);
            filtroMonedaStr = m != null ? m.getDenominacion() : "Moneda " + monedaId;
        } else {
            filtroMonedaStr = "Todas";
        }

        String filtroEstadoStr  = estado    != null ? estado.toString() : "Todos";
        String filtroClienteStr;
        if (clienteId != null) {
            Cliente c = clienteService.findById(clienteId).orElse(null);
            filtroClienteStr = (c != null && c.getPersona() != null) ? c.getPersona().getNombre() : "ID: " + clienteId;
        } else {
            filtroClienteStr = "Todos";
        }

        String filtroModoStr;
        if (isDelivery == null) {
            filtroModoStr = "Todos";
        } else if (isDelivery) {
            filtroModoStr = "Delivery";
        } else {
            filtroModoStr = "Local";
        }

        String filtroConObsStr   = conObservacion != null && conObservacion ? "Sí" : "Todos";
        String filtroConDescStr  = conDescuento   != null && conDescuento   ? "Sí" : "Todos";
        String filtroConAumStr   = conAumento     != null && conAumento     ? "Sí" : "Todos";
        
        String filtroIdVentaStr  = idVenta        != null ? idVenta.toString() : "Todos";

        return impresionService.imprimirReporteGenericVentas(
                itemList,
                filtroIdVentaStr,
                fechaInicio != null ? fechaInicio : "-",
                fechaFin    != null ? fechaFin    : "-",
                filtroSucursalStr, filtroFpStr, filtroMonedaStr,
                filtroEstadoStr, filtroClienteStr,
                filtroModoStr, filtroConObsStr, filtroConDescStr, filtroConAumStr,
                totales.general, totales.efectivo, totales.tarjeta,
                totales.convenio, totales.transferencia, totales.otros,
                totalDescuentos, totalCanceladas,
                usuario,
                idCaja != null ? datosCajaReporte(idCaja, sucId) : null,
                salida.orElse(null));
    }

    /**
     * Costo de una unidad base de cada ítem de la venta en la moneda de salida (#745), por id del ítem,
     * con la misma regla que el lucro en esa moneda. Sin cotización, vacío (el reporte se corta igual).
     */
    private Map<Long, Double> costosEnSalida(Venta v, CotizacionesDeVentas cotizaciones) {
        Map<Long, Double> costos = new HashMap<>();
        Double cotiz = cotizaciones.cotizacionDe(v);
        if (cotiz == null) return costos;
        MonedaDeSalida s = cotizaciones.getSalida();
        for (Object[] fila : ventaItemService.getRepository().findCostoEnMonedaPorItem(s.getMonedaId(),
                s.getCosteoDesde(), s.getPartida(), cotiz, v.getId(), v.getSucursalId())) {
            if (fila[0] != null && fila[1] != null) {
                costos.put(((Number) fila[0]).longValue(), ((Number) fila[1]).doubleValue());
            }
        }
        return costos;
    }

    /**
     * Bloque «Caja» del reporte de ventas: los mismos números que la pestaña de la caja (conteos por moneda y el
     * «Total General» del balance). Una caja que el central todavía no tiene sale sin bloque.
     */
    private DatosCajaReporte datosCajaReporte(Long cajaId, Long sucId) {
        PdvCaja caja = pdvCajaService.findById(cajaId, sucId);
        if (caja == null) return null;
        Double totalVentas = null;
        List<Object[]> sumario = service.getRepository().sumarioVentasPorCajaAndSurusal(cajaId, sucId);
        if (!sumario.isEmpty() && sumario.get(0)[15] != null) {
            totalVentas = ((Number) sumario.get(0)[15]).doubleValue(); // totalGeneral, como PdvCajaService.generarBalance
        }
        return DatosCajaReporte.de(caja, totalesConteo(caja.getConteoApertura()),
                totalesConteo(caja.getConteoCierre()), totalVentas);
    }

    /** {Gs, Rs, Ds} del conteo, como ConteoResolver.totalGs/Rs/Ds; null sin conteo. */
    private Double[] totalesConteo(Conteo conteo) {
        if (conteo == null) return null;
        return new Double[]{
                conteoService.getTotalPorMoneda(conteo.getId(), 1L, conteo.getSucursalId()),
                conteoService.getTotalPorMoneda(conteo.getId(), 2L, conteo.getSucursalId()),
                conteoService.getTotalPorMoneda(conteo.getId(), 3L, conteo.getSucursalId())};
    }

    public String reporteGenericVentasDetallado(
            Long idVenta,
            Long idCaja,
            Long sucId,
            Long formaPago,
            VentaEstado estado,
            Boolean isDelivery,
            Long monedaId,
            Boolean conDescuento,
            Boolean conAumento,
            Boolean conObservacion,
            Long clienteId,
            String fechaInicio,
            String fechaFin,
            Long usuarioId,
            Long monedaSalidaId) {

        // Cargar todas las ventas sin límite de paginación
        Pageable allPages = PageRequest.of(0, Integer.MAX_VALUE);
        Page<Venta> ventaPage = service.onGenericSearch(
                idVenta, idCaja, allPages, false,
                sucId, formaPago, estado, isDelivery, monedaId,
                conDescuento, conAumento, conObservacion, clienteId,
                fechaInicio, fechaFin);

        List<Venta> ventas = ventaPage.getContent();

        // Moneda de salida (#745): cada venta pasa a esa moneda con su propia cotización.
        Optional<MonedaDeSalida> salida = monedaDeSalidaService.resolver(monedaSalidaId);
        CotizacionesDeVentas cotizaciones = salida.map(monedaDeSalidaService::cotizaciones).orElse(null);

        // Acumuladores de totales por forma de pago (en Gs.)
        TotalesPorFormaPago totales = new TotalesPorFormaPago();
        double totalDescuentos = 0.0;
        double totalCanceladas = 0.0;

        List<ReporteVentaDetalladoDto> itemList = new ArrayList<>();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

        for (Venta v : ventas) {
            double ventaTotalGs = v.getTotalGs() != null ? v.getTotalGs() : 0.0;
            double f = cotizaciones != null ? cotizaciones.factor(v) : 1.0;

            // Resolver forma de pago y moneda usando la lógica del VentaResolver:
            // si la venta no tiene formaPago directo, buscar en el cobro
            FormaPago fp = v.getFormaPago();
            Moneda moneda = null;
            List<CobroDetalle> cobroDetalleList = new ArrayList<>();
            if (v.getCobro() != null) {
                cobroDetalleList = cobroDetalleService.findByCobroId(
                        v.getCobro().getId(), v.getSucursalId());
                if (cobroDetalleList != null && !cobroDetalleList.isEmpty()) {
                    CobroDetalle primerDetalle = cobroDetalleList.get(0);
                    if (fp == null) {
                        fp = primerDetalle.getFormaPago();
                    }
                    moneda = primerDetalle.getMoneda();
                }
            }

            // Las ventas canceladas se siguen listando, pero no suman al total:
            // se acumulan aparte para mostrarlas como línea propia del resumen.
            if (v.getEstado() == VentaEstado.CANCELADA) {
                totalCanceladas += ventaTotalGs * f;
            } else {
                AjustesCobro ajustes = ajustesDe(cobroDetalleList);
                totalDescuentos += ajustes.descuento * f;
                repartirPorFormaPago(cobroDetalleList, fp,
                        (ventaTotalGs - ajustes.descuento + ajustes.aumento) * f, totales);
            }

            // Items de la venta (producto, presentación, cantidad, precio, costo unitario/total)
            List<VentaItem> ventaItemList = ventaItemService.findByVentaId(v.getId(), v.getSucursalId());
            List<VentaItemReporteDetalladoDto> itemsDto = new ArrayList<>();
            double costoTotalVenta = 0.0;
            Map<Long, Double> costosEnSalida = cotizaciones != null ? costosEnSalida(v, cotizaciones) : null;
            for (VentaItem vi : ventaItemList) {
                double cantidad = vi.getCantidad() != null ? vi.getCantidad() : 0.0;
                double precioCosto = vi.getPrecioCosto() != null ? vi.getPrecioCosto() : 0.0;
                double precio = vi.getPrecio() != null ? vi.getPrecio() : 0.0;
                if (cotizaciones != null) {
                    precio = cotizaciones.enSalida(v) && vi.getPrecioEnMoneda() != null
                            ? vi.getPrecioEnMoneda().doubleValue() : precio * f;
                    precioCosto = costosEnSalida.getOrDefault(vi.getId(), precioCosto * f);
                }
                double costoTotalItem = precioCosto * cantidad;
                costoTotalVenta += costoTotalItem;
                itemsDto.add(new VentaItemReporteDetalladoDto(
                        vi.getProducto() != null ? vi.getProducto().getDescripcion() : "",
                        vi.getPresentacion() != null ? vi.getPresentacion().getDescripcion() : "",
                        cantidad,
                        precio,
                        precioCosto,
                        costoTotalItem,
                        vi.getPrecio() != null && vi.getCantidad() != null ? precio * cantidad : 0.0));
            }

            // Movimientos de cobro (operación, forma de pago, moneda, valor en moneda/Gs) y totales
            List<MovimientoReporteDetalladoDto> movimientosDto = new ArrayList<>();
            for (CobroDetalle cd : cobroDetalleList) {
                String operacion = cd.getPago() != null && cd.getPago() ? "PAGO"
                        : cd.getDescuento() != null && cd.getDescuento() ? "DESCUENTO"
                        : cd.getAumento() != null && cd.getAumento() ? "AUMENTO"
                        : cd.getVuelto() != null && cd.getVuelto() ? "VUELTO"
                        : "PROBLEMA";
                double valor = cd.getValor() != null ? cd.getValor() : 0.0;
                double cambio = cd.getCambio() != null ? cd.getCambio() : 1.0;
                String denominacion = cd.getMoneda() != null && cd.getMoneda().getDenominacion() != null
                        ? cd.getMoneda().getDenominacion() : "";

                movimientosDto.add(new MovimientoReporteDetalladoDto(
                        operacion,
                        cd.getFormaPago() != null ? cd.getFormaPago().getDescripcion() : "",
                        denominacion,
                        valor,
                        cotizaciones == null ? valor * cambio
                                : cd.getMoneda() != null && salida.get().getMonedaId().equals(cd.getMoneda().getId())
                                ? valor : valor * cambio * f));
            }
            TotalesMovimientos totalesMov = totalesDeMovimientos(cobroDetalleList);

            // Observaciones de la venta (descripción + motivo)
            List<VentaObservacion> ventaObservacionList = ventaObservacionService
                    .findByVentaIdAndSucursalId(v.getId(), v.getSucursalId());
            List<VentaObservacionReporteDetalladoDto> observacionesDto = new ArrayList<>();
            for (VentaObservacion vo : ventaObservacionList) {
                observacionesDto.add(new VentaObservacionReporteDetalladoDto(
                        vo.getCreadoEn() != null ? vo.getCreadoEn().format(formatter) : "",
                        vo.getDescripcion() != null ? vo.getDescripcion() : "",
                        vo.getMotivoObservacion() != null && vo.getMotivoObservacion().getDescripcion() != null
                                ? vo.getMotivoObservacion().getDescripcion() : ""));
            }
            if (observacionesDto.isEmpty()) {
                observacionesDto.add(new VentaObservacionReporteDetalladoDto("", "Sin observaciones", "Sin motivos"));
            }

            ReporteVentaDetalladoDto dto = new ReporteVentaDetalladoDto();
            dto.setVentaId(v.getId());
            dto.setSucursal(v.getSucursal() != null ? v.getSucursal().getNombre() : "");
            dto.setCliente(v.getCliente() != null && v.getCliente().getPersona() != null
                    ? v.getCliente().getPersona().getNombre() : "");
            dto.setFecha(v.getCreadoEn() != null ? v.getCreadoEn().format(formatter) : "");
            dto.setFormaPago(fp != null && fp.getDescripcion() != null ? fp.getDescripcion() : "");
            dto.setMoneda(moneda != null && moneda.getDenominacion() != null ? moneda.getDenominacion() : "");
            dto.setEstado(v.getEstado() != null ? v.getEstado().toString() : "");
            dto.setResponsable(v.getUsuario() != null && v.getUsuario().getNickname() != null
                    ? v.getUsuario().getNickname() : "");
            dto.setTotalGs(ventaTotalGs * f);
            dto.setTotalRecibidoGs(totalesMov.recibidoGs);
            dto.setTotalRecibidoRs(totalesMov.recibidoRs);
            dto.setTotalRecibidoDs(totalesMov.recibidoDs);
            dto.setTotalRecibido(totalesMov.recibido * f);
            dto.setTotalDescuento(totalesMov.descuento * f);
            dto.setTotalAumento(totalesMov.aumento * f);
            dto.setTotalFinal(totalesMov.totalFinal * f);
            dto.setCostoTotalVenta(costoTotalVenta);
            dto.setItemsDataSource(new JRBeanCollectionDataSource(itemsDto));
            dto.setMovimientosDataSource(new JRBeanCollectionDataSource(movimientosDto));
            dto.setObservacionesDataSource(new JRBeanCollectionDataSource(observacionesDto));
            itemList.add(dto);
        }

        if (cotizaciones != null) cotizaciones.exigirCotizaciones();

        // Resolver nombres reales de los filtros (idéntico a reporteGenericVentas)
        Usuario usuario = usuarioId != null
                ? usuarioService.findById(usuarioId).orElse(null) : null;

        String filtroSucursalStr;
        if (sucId != null) {
            Sucursal suc = sucursalService.findById(sucId).orElse(null);
            filtroSucursalStr = suc != null ? suc.getNombre() : "Sucursal " + sucId;
        } else {
            filtroSucursalStr = "Todas";
        }

        String filtroFpStr;
        if (formaPago != null) {
            FormaPago fp = formaPagoService.findById(formaPago).orElse(null);
            filtroFpStr = fp != null ? fp.getDescripcion() : "FormaPago " + formaPago;
        } else {
            filtroFpStr = "Todas";
        }

        String filtroMonedaStr;
        if (monedaId != null) {
            Moneda m = monedaService.findById(monedaId).orElse(null);
            filtroMonedaStr = m != null ? m.getDenominacion() : "Moneda " + monedaId;
        } else {
            filtroMonedaStr = "Todas";
        }

        String filtroEstadoStr  = estado    != null ? estado.toString() : "Todos";
        String filtroClienteStr;
        if (clienteId != null) {
            Cliente c = clienteService.findById(clienteId).orElse(null);
            filtroClienteStr = (c != null && c.getPersona() != null) ? c.getPersona().getNombre() : "ID: " + clienteId;
        } else {
            filtroClienteStr = "Todos";
        }

        String filtroModoStr;
        if (isDelivery == null) {
            filtroModoStr = "Todos";
        } else if (isDelivery) {
            filtroModoStr = "Delivery";
        } else {
            filtroModoStr = "Local";
        }

        String filtroConObsStr   = conObservacion != null && conObservacion ? "Sí" : "Todos";
        String filtroConDescStr  = conDescuento   != null && conDescuento   ? "Sí" : "Todos";
        String filtroConAumStr   = conAumento     != null && conAumento     ? "Sí" : "Todos";

        String filtroIdVentaStr  = idVenta        != null ? idVenta.toString() : "Todos";

        return impresionService.imprimirReporteGenericVentasDetallado(
                itemList,
                filtroIdVentaStr,
                fechaInicio != null ? fechaInicio : "-",
                fechaFin    != null ? fechaFin    : "-",
                filtroSucursalStr, filtroFpStr, filtroMonedaStr,
                filtroEstadoStr, filtroClienteStr,
                filtroModoStr, filtroConObsStr, filtroConDescStr, filtroConAumStr,
                totales.general, totales.efectivo, totales.tarjeta,
                totales.convenio, totales.transferencia, totales.otros,
                totalDescuentos, totalCanceladas,
                usuario, salida.orElse(null));
    }

    public String lucroPorFuncionario(String fechaInicio, String fechaFin, List<Long> sucursalIdList, Long usuarioId,
            List<Long> usuarioIdList, List<Long> productoIdList, Long subfamiliaId, Long familiaId,
            Long monedaSalidaId) {
        seg.requireSuperusuario(); // costos: solo ADMIN, como el menú (#730)
        MonedaDeSalida salida = monedaDeSalidaService.resolver(monedaSalidaId).orElse(null);
        Usuario usuario = usuarioService.findById(usuarioId).orElse(null);
        StringBuilder filtro = new StringBuilder();
        // Los ids pueden venir null («Todas» llega como [null]) y findById(null) devuelve null, no un
        // Optional vacío: hay que saltearlos antes del .orElse() (#615).
        List<String> funcionarios = new ArrayList<>();
        if (usuarioIdList != null) {
            for (Long id : usuarioIdList) {
                Usuario u = id != null ? usuarioService.findById(id).orElse(null) : null;
                if (u != null) {
                    funcionarios.add(u.getNickname());
                }
            }
        }
        if (!funcionarios.isEmpty()) {
            filtro.append("Funcionario: ").append(String.join(", ", funcionarios)).append("\n");
        }
        List<Long> sucursales = new ArrayList<>();
        if (sucursalIdList != null) {
            for (Long id : sucursalIdList) {
                if (id != null) {
                    sucursales.add(id);
                }
            }
        }
        if (sucursales.isEmpty()) {
            filtro.append("Sucursales: Todas");
        } else if (sucursales.size() > 1) {
            filtro.append("Sucursales: ");
        } else {
            filtro.append("Sucursal: ");
        }
        for (Long sucId : sucursales) {
            Sucursal suc = sucursalService.findById(sucId).orElse(null);
            if (suc != null)
                filtro.append(suc.getNombre() + ", ");
        }
        if (familiaId != null) {
            Familia familia = familiaService.findById(familiaId).orElse(null);
            if (familia != null && familia.getNombre() != null) {
                filtro.append("\nFamilia: " + familia.getNombre());
            }
        }
        if (subfamiliaId != null) {
            Subfamilia subfamilia = subFamiliaService.findById(subfamiliaId).orElse(null);
            if (subfamilia != null && subfamilia.getNombre() != null) {
                filtro.append("\nSubfamilia: " + subfamilia.getNombre());
            }
        }
        List<LucroPorFuncionarioDto> lucroPorFuncionarioDtoList = service.findLucroPorFuncionarios(fechaInicio, fechaFin,
                sucursalIdList, usuarioIdList, productoIdList, subfamiliaId, familiaId, salida);
        return impresionService.imprimirReporteLucroPorFuncionario(lucroPorFuncionarioDtoList, fechaInicio, fechaFin, "",
                filtro.toString(), usuario, salida);
    }

    public LucroPorFuncionarioResponse lucroPorFuncionarioList(
            String fechaInicio,
            String fechaFin,
            List<Long> sucursalIdList,
            List<Long> usuarioIdList,
            List<Long> productoIdList,
            Long subfamiliaId,
            Integer page,
            Integer size,
            Long familiaId,
            Long monedaSalidaId) {
        seg.requireSuperusuario(); // costos: solo ADMIN, como el menú (#730)
        MonedaDeSalida salida = monedaDeSalidaService.resolver(monedaSalidaId).orElse(null);

        List<LucroPorFuncionarioDto> fullList = service.findLucroPorFuncionarios(fechaInicio, fechaFin,
                sucursalIdList, usuarioIdList, productoIdList, subfamiliaId, familiaId, salida);

        LucroPorFuncionarioSummary summary = new LucroPorFuncionarioSummary();
        summary.setCantidad(0.0);
        summary.setCostoTotal(0.0);
        summary.setTotalVenta(0.0);
        summary.setLucro(0.0);
        summary.setTotalDescuento(0.0);
        summary.setTotalAumento(0.0);

        for (LucroPorFuncionarioDto dto : fullList) {
            summary.setCantidad(summary.getCantidad() + (dto.getCantidad() != null ? dto.getCantidad() : 0));
            summary.setCostoTotal(summary.getCostoTotal() + (dto.getCostoTotal() != null ? dto.getCostoTotal() : 0));
            summary.setTotalVenta(summary.getTotalVenta() + (dto.getTotalVenta() != null ? dto.getTotalVenta() : 0));
            summary.setLucro(summary.getLucro() + (dto.getLucro() != null ? dto.getLucro() : 0));
            summary.setTotalDescuento(
                    summary.getTotalDescuento() + (dto.getTotalDescuento() != null ? dto.getTotalDescuento() : 0));
            summary.setTotalAumento(
                    summary.getTotalAumento() + (dto.getTotalAumento() != null ? dto.getTotalAumento() : 0));
        }

        if (summary.getTotalVenta() > 0) {
            summary.setMargen((summary.getLucro() / summary.getTotalVenta()) * 100);
        } else {
            summary.setMargen(0.0);
        }
        if (summary.getCostoTotal() > 0) {
            summary.setMargenCosto((summary.getLucro() / summary.getCostoTotal()) * 100);
        } else {
            summary.setMargenCosto(0.0);
        }

        int start = 0;
        int end = fullList.size();

        if (page != null && size != null) {
            start = page * size;
            end = Math.min(start + size, fullList.size());
        }

        List<LucroPorFuncionarioDto> pagedContent;
        if (start >= fullList.size()) {
            pagedContent = new ArrayList<>();
        } else {
            pagedContent = fullList.subList(start, end);
        }

        LucroPorFuncionarioResponse response = new LucroPorFuncionarioResponse();
        response.setContent(pagedContent);
        response.setTotalElements((long) fullList.size());
        response.setSummary(summary);

        return response;
    }
}
