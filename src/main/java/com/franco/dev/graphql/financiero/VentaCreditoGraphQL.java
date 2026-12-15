package com.franco.dev.graphql.financiero;

import com.franco.dev.config.multitenant.CustomPage;
import com.franco.dev.config.multitenant.CustomPageImpl;
import com.franco.dev.config.multitenant.MultiPage;
import com.franco.dev.config.multitenant.MultiTenantService;
import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.financiero.VentaCredito;
import com.franco.dev.domain.financiero.VentaCreditoCuota;
import com.franco.dev.domain.financiero.enums.EstadoVentaCredito;
import com.franco.dev.domain.operaciones.Delivery;
import com.franco.dev.domain.operaciones.Venta;
import com.franco.dev.domain.operaciones.VentaItem;
import com.franco.dev.domain.operaciones.enums.VentaEstado;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.graphql.financiero.input.ClienteVentaCreditoInput;
import com.franco.dev.graphql.financiero.input.VentaCreditoCuotaInput;
import com.franco.dev.graphql.financiero.input.VentaCreditoInput;
import com.franco.dev.graphql.financiero.publisher.VentaCreditoQRAuthPublisher;
import com.franco.dev.graphql.financiero.publisher.VentaCreditoQRAuthUpdate;
import com.franco.dev.security.Unsecured;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.financiero.CambioService;
import com.franco.dev.service.financiero.TesoreriaSecurityService;
import com.franco.dev.service.financiero.VentaCreditoCuotaService;
import com.franco.dev.service.financiero.VentaCreditoService;
import com.franco.dev.service.general.PaisService;
import com.franco.dev.service.impresion.ImpresionService;
import com.franco.dev.service.operaciones.DeliveryService;
import com.franco.dev.service.operaciones.PrecioCobrado;
import com.franco.dev.service.operaciones.VentaItemService;
import com.franco.dev.service.operaciones.VentaService;
import com.franco.dev.service.personas.ClienteService;
import com.franco.dev.service.personas.ConvenioSecurityService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.utils.ImageService;
import com.franco.dev.utilitarios.print.TicketFormato;
import com.franco.dev.utilitarios.print.escpos.EscPos;
import com.franco.dev.utilitarios.print.escpos.EscPosConst;
import com.franco.dev.utilitarios.print.escpos.Style;
import com.franco.dev.utilitarios.print.escpos.barcode.QRCode;
import com.franco.dev.utilitarios.print.escpos.image.*;
import com.franco.dev.utilitarios.print.output.PrinterOutputStream;
import org.springframework.data.domain.Page;

import graphql.GraphQLException;
import graphql.kickstart.tools.GraphQLMutationResolver;
import graphql.kickstart.tools.GraphQLQueryResolver;
import graphql.kickstart.tools.GraphQLSubscriptionResolver;
import org.modelmapper.ModelMapper;
import org.reactivestreams.Publisher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import com.franco.dev.utilitarios.Paginacion;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import javax.print.PrintService;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import static com.franco.dev.service.utils.PrintingService.resize;
import static com.franco.dev.utilitarios.CalcularVerificadorRuc.getDigitoVerificadorString;
import static com.franco.dev.utilitarios.DateUtils.stringToDate;

@Component
public class VentaCreditoGraphQL implements GraphQLQueryResolver, GraphQLMutationResolver, GraphQLSubscriptionResolver {

    @Autowired
    private VentaCreditoService service;

    @Autowired
    private TesoreriaSecurityService seg;

    @Autowired
    private UsuarioService usuarioService;

    @Autowired
    private PaisService paisService;

    @Autowired
    private ClienteService clienteService;

    @Autowired
    private VentaService ventaService;

    @Autowired
    private SucursalService sucursalService;


    @Autowired
    private VentaCreditoCuotasGraphQL ventaCreditoCuotasGraphQL;

    @Autowired
    private VentaCreditoQRAuthPublisher qrAuthPublisher;

    @Autowired
    private VentaCreditoCuotaService ventaCreditoCuotaService;

    @Autowired
    private DeliveryService deliveryService;

    @Autowired
    private VentaItemService ventaItemService;

    @Autowired
    private ImageService imageService;

    @Autowired
    private CambioService cambioService;

    @Autowired
    private ImpresionService impresionService;

    @Autowired
    private MultiTenantService multiTenantService;

    @Unsecured
    public Publisher<VentaCreditoQRAuthUpdate> ventaCreditoAuthQrSub() {
        return qrAuthPublisher.getPublisher();
    }

    public Optional<VentaCredito> ventaCredito(Long id, Long sucId) {
        return service.findById(new EmbebedPrimaryKey(id, sucId));
    }

    public VentaCredito findByVentaIdAndSucId(Long id, Long sucId) {
        return service.findByVentaIdAndSucId(id, sucId);
    }

    public List<VentaCredito> ventaCreditos(int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        return service.findAll(pageable);
    }

    @Transactional
    public VentaCredito saveVentaCredito(VentaCreditoInput input,
            List<VentaCreditoCuotaInput> ventaCreditoCuotaInputList) {
        seg.requireSuperusuario();
        ModelMapper m = new ModelMapper();
        VentaCredito e = m.map(input, VentaCredito.class);
        if (input.getUsuarioId() != null)
            e.setUsuario(usuarioService.findById(input.getUsuarioId()).orElse(null));
        if (input.getClienteId() != null)
            e.setCliente(clienteService.findById(input.getClienteId()).orElse(null));
        if (input.getSucursalId() != null)
            e.setSucursalId(input.getSucursalId());
        if (input.getFechaCobro() != null)
            e.setFechaCobro(stringToDate(input.getFechaCobro()));
        e = service.save(e);
        if (e.getId() != null) {

            for (VentaCreditoCuotaInput vc : ventaCreditoCuotaInputList) {
                vc.setVentaCreditoId(e.getId());
                vc.setUsuarioId(input.getUsuarioId());
                ventaCreditoCuotasGraphQL.saveVentaCreditoCuota(vc);
            }
        }
        return e;
    }

    public List<VentaCredito> ventaCreditoPorClienteAndVencimiento(Long id, String inicio, String fin) {
        return service.findByClienteAndVencimiento(id, stringToDate(inicio), stringToDate(fin));
    }

    public CustomPage<VentaCredito> ventaCreditoPorClientePage(Long id, EstadoVentaCredito estado, Integer page, Integer size) {
        Pageable pageable = Paginacion.of(page, size);
        Page<VentaCredito> pageResult = service.findByClienteId(id, estado, pageable);
        return new CustomPageImpl<>(
                pageResult.getContent(),
                pageResult.getPageable(),
                pageResult.getTotalElements(),
                null);
    }

    public List<VentaCredito> ventaCreditoPorCliente(Long id, EstadoVentaCredito estado) {
        return service.findByClienteId(id, estado);
    }

    public List<VentaCredito> findWithFilters(Long id, String fechaInicio, String fechaFin, EstadoVentaCredito estado,
            Boolean cobro) {
        List<VentaCredito> response = service.findWithFilters(id, stringToDate(fechaInicio), stringToDate(fechaFin),
                estado, cobro);
        return response;
    }

    public Boolean deleteVentaCredito(Long id, Long sucId) {
        seg.requireSuperusuario();
        Boolean ok = service.deleteById(new EmbebedPrimaryKey(id, sucId));
        return ok;
    }

    public Long resumentByClienteIdAndEstado(Long id, EstadoVentaCredito estado) {
        return service.countByClienteIdAndEstado(id, estado);
    }

    public Long countVentaCredito() {
        return service.count();
    }

    public Boolean cancelarVentaCredito(Long id, Long sucId) {
        // Mismo rol que cancelarVenta (issue #340).
        seg.requireCancelarVenta();
        VentaCredito ventaCredito = service.findByIdAndSucursalId(id, sucId);
        if (ventaCredito == null) {
            throw new GraphQLException("Venta credito no encontrada");
        }
        Venta venta = ventaCredito.getVenta() == null ? null
                : ventaService.findByIdAndSucursalId(ventaCredito.getVenta().getId(), ventaCredito.getSucursalId());
        if (venta == null) {
            throw new GraphQLException("No se encontro la venta de la venta credito");
        }
        // Solo cancela. cancelarVenta alterna, y al reactivar tambien cancela la factura en SIFEN y
        // deja la venta credito en ABIERTO: reactivar queda en cancelarVenta (issue #339).
        if (venta.getEstado() == VentaEstado.CANCELADA) {
            throw new GraphQLException("La venta ya esta cancelada");
        }
        // Por la cadena completa: caja, stock, tarjeta, delivery, venta credito y factura (issue #339).
        return ventaService.cancelarVenta(venta);
    }

    /** Rol para cobrar (finalizar) ventas a credito, el mismo que el cobro por grupo de convenio (issue #717). */
    public static final String COBRAR_CREDITO = ConvenioSecurityService.COBRAR;

    public Boolean finalizarVentaCredito(Long id, Long sucId) {
        seg.requireAnyRole(COBRAR_CREDITO);
        VentaCredito ventaCredito = service.findByIdAndSucursalId(id, sucId);
        if (ventaCredito == null) throw new GraphQLException("Venta credito no encontrada");
        try {
            ventaCredito.setEstado(EstadoVentaCredito.FINALIZADO);
            ventaCredito.setFechaCobro(LocalDateTime.now());
            service.save(ventaCredito);
            return true;
        } catch (GraphQLException e) {
            throw e;
        } catch (Exception e) {
            throw new GraphQLException("No se pudo finalizar la venta: " + motivo(e));
        }
    }

    @Transactional
    public Boolean finalizarVentaCreditos(List<VentaCreditoInput> ventaCreditoInputList) {
        seg.requireAnyRole(COBRAR_CREDITO);
        try {
            for (VentaCreditoInput input : ventaCreditoInputList) {
                VentaCredito ventaCredito = service.findByIdAndSucursalId(input.getId(),
                        Long.valueOf(input.getSucursalId()));
                if (ventaCredito != null) {
                    ventaCredito.setEstado(EstadoVentaCredito.FINALIZADO);
                    ventaCredito.setFechaCobro(LocalDateTime.now());
                    service.save(ventaCredito);
                }
            }
            return true;
        } catch (GraphQLException e) {
            throw e;
        } catch (Exception e) {
            throw new GraphQLException("No se pudo finalizar las ventas: " + motivo(e));
        }
    }

    /** El mensaje de la causa mas profunda, para no tapar el error real (issue #717). */
    private static String motivo(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }

    @Unsecured
    public Boolean ventaCreditoQrAuth(Long id, String timestamp, Long sucursalId, String secretKey) {
        try {
            VentaCreditoQRAuthUpdate entity = new VentaCreditoQRAuthUpdate();
            entity.setClienteId(id);
            entity.setTimestamp(timestamp);
            entity.setSucursalId(sucursalId);
            entity.setSecretKey(secretKey);
            qrAuthPublisher.publish(entity);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public Boolean imprimirVentaCredito(Long id, Long sucId, String printerName) throws GraphQLException {
        VentaCredito ventaCredito = ventaCreditoParaImprimir(id, sucId);
        List<VentaCreditoCuota> ventaCreditoCuotaList = cuotasDe(ventaCredito);
        Delivery delivery = ventaCredito.getVenta().getDelivery();
        Boolean impreso;
        try {
            impreso = printTicket58mm(ventaCredito, ventaCredito.getVenta(), null, printerName, ventaCreditoCuotaList, delivery);
        } catch (Exception e) {
            throw new GraphQLException("Error al imprimir");
        }
        // false: fallo el envio; null: no encontro la impresora. En los dos casos no salio nada.
        if (!Boolean.TRUE.equals(impreso)) {
            throw new GraphQLException("Error al imprimir");
        }
        return true;
    }

    /**
     * El mismo pagaré que imprimirVentaCredito, escrito en {@code destino} sin buscar impresora
     * ("Imprimir desde esta PC": ticketEscpos VENTA_CREDITO). Mismo acceso: solo ADMIN.
     */
    public void ticketVentaCredito(Long id, Long sucId, OutputStream destino) throws Exception {
        VentaCredito ventaCredito = ventaCreditoParaImprimir(id, sucId);
        printTicket58mm(ventaCredito, ventaCredito.getVenta(), null, cuotasDe(ventaCredito),
                ventaCredito.getVenta().getDelivery(), destino);
    }

    private VentaCredito ventaCreditoParaImprimir(Long id, Long sucId) {
        seg.requireSuperusuario();
        VentaCredito ventaCredito = service.findById(new EmbebedPrimaryKey(id, sucId)).orElse(null);
        if (ventaCredito == null)
            throw new GraphQLException("Venta credito no encontrada");
        return ventaCredito;
    }

    private List<VentaCreditoCuota> cuotasDe(VentaCredito ventaCredito) {
        return ventaCreditoCuotaService.findByVentaCreditoId(ventaCredito.getId(), ventaCredito.getSucursalId());
    }

    /** Imprime en la cola {@code printerName} del host: null si no existe, false si falló el envío. */
    public Boolean printTicket58mm(VentaCredito ventaCredito, Venta venta, List<VentaItem> ventaItemList,
            String printerName, List<VentaCreditoCuota> itens, Delivery delivery) throws Exception {
        PrintService selectedPrintService = PrinterOutputStream.getPrintServiceByName(printerName);
        if (selectedPrintService == null) {
            return null;
        }
        PrinterOutputStream printerOutputStream = new PrinterOutputStream(selectedPrintService);
        printTicket58mm(ventaCredito, venta, ventaItemList, itens, delivery, printerOutputStream);
        try {
            printerOutputStream.close();
            return true;
        } catch (IOException ioe) {
            ioe.printStackTrace();
            return false;
        }
    }

    /** El ticket escrito en {@code destino}. No lo cierra: es de quien lo abrió. */
    public void printTicket58mm(VentaCredito ventaCredito, Venta venta, List<VentaItem> ventaItemList,
            List<VentaCreditoCuota> itens, Delivery delivery, OutputStream destino) throws Exception {
        Sucursal sucursal = sucursalService.findById(ventaCredito.getSucursalId()).orElse(null);

        Double descuento = 0.0;
        Double aumento = 0.0;
        Double vueltoGs = 0.0;
        Double vueltoRs = 0.0;
        Double vueltoDs = 0.0;
        Double pagadoGs = 0.0;
        Double pagadoRs = 0.0;
        Double pagadoDs = 0.0;
        Double precioDeliveryGs = 0.0;
        Double precioDeliveryRs = 0.0;
        Double precioDeliveryDs = 0.0;
        // Divisor seguro: evita NPE / división por cero cuando REAL/DÓLAR no
        // tienen cotización registrada. No frena la venta ni el total en Gs.
        Double cambioRs = cambioService.findLastValorEnGsByMonedaIdOrDefault(Long.valueOf(2), 1.0);
        Double cambioDs = cambioService.findLastValorEnGsByMonedaIdOrDefault(Long.valueOf(3), 1.0);

        if (delivery != null) {
            precioDeliveryGs = delivery.getPrecio().getValor();
            precioDeliveryRs = precioDeliveryGs / cambioRs;
            precioDeliveryDs = precioDeliveryGs / cambioDs;
        }

        {
            DateTimeFormatter formatter = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");
            Style center = new Style().setJustification(EscPosConst.Justification.Center);
            Style factura = new Style().setJustification(EscPosConst.Justification.Center)
                    .setFontSize(Style.FontSize._1, Style.FontSize._1);
            QRCode qrCode = new QRCode();

            BufferedImage imageBufferedImage = ImageIO.read(new File(imageService.getImagePath() + "logo.png"));
            imageBufferedImage = resize(imageBufferedImage, 200, 100);
            BitImageWrapper imageWrapper = new BitImageWrapper();
            EscPos escpos = null;
            escpos = new EscPos(destino);
            Bitonal algorithm = new BitonalThreshold();
            EscPosImage escposImage = new EscPosImage(new CoffeeImageImpl(imageBufferedImage), algorithm);
            imageWrapper.setJustification(EscPosConst.Justification.Center);
            escpos.writeLF("--------------------------------");
            escpos.write(imageWrapper, escposImage);
            escpos.writeLF(factura, "FRANCO AREVALOS S.A.");
            if (sucursal != null) {
                escpos.writeLF(center, "Suc: " + sucursal.getNombre());
                if (sucursal.getCiudad() != null) {
                    escpos.writeLF(center, sucursal.getCiudad().getDescripcion());
                }
            }
            if (delivery != null) {
                escpos.writeLF("--------------------------------");
                escpos.writeLF(center, "Modo: Delivery");
                if (delivery.getTelefono() != null)
                    escpos.writeLF("Telefono: " + delivery.getTelefono());
                if (delivery.getDireccion() != null)
                    escpos.writeLF("Direccion: " + delivery.getDireccion());
                escpos.writeLF("--------------------------------");
            }
            escpos.writeLF(center.setBold(true), "Venta: " + venta.getId());

            if (venta.getUsuario().getPersona().getNombre().length() > 23) {
                escpos.writeLF("Cajero: " + venta.getUsuario().getPersona().getNombre());

            } else {
                escpos.writeLF("Cajero: " + venta.getUsuario().getPersona().getNombre());
            }

            escpos.writeLF("Fecha: " + venta.getCreadoEn().format(formatter));
            escpos.writeLF("--------------------------------");
            escpos.writeLF("Producto");
            escpos.writeLF("Cant  IVA   P.U              P.T");
            escpos.writeLF("--------------------------------");
            if (ventaItemList == null) {
                ventaItemList = ventaItemService.findByVentaId(venta.getId(), venta.getSucursalId());
            }
            for (VentaItem vi : ventaItemList) {
                String cantidad = vi.getCantidad().intValue() + " (" + vi.getPresentacion().getCantidad().intValue()
                        + ") " + "10%";
                escpos.writeLF(vi.getProducto().getDescripcion());
                escpos.write(new Style().setBold(true), cantidad);
                String valorUnitario = NumberFormat.getNumberInstance(Locale.GERMAN)
                        .format(PrecioCobrado.de(vi).intValue() - vi.getValorDescuento().intValue());
                String valorTotal = String
                        .valueOf((PrecioCobrado.de(vi).intValue() - vi.getValorDescuento().intValue())
                                * vi.getCantidad().intValue());
                for (int i = 14; i > cantidad.length(); i--) {
                    escpos.write(" ");
                }
                escpos.write(valorUnitario);
                for (int i = 16 - valorUnitario.length(); i > valorTotal.length(); i--) {
                    escpos.write(" ");
                }
                escpos.writeLF(NumberFormat.getNumberInstance(Locale.GERMAN)
                        .format(PrecioCobrado.de(vi).intValue() * vi.getCantidad().intValue()));
            }
            if (delivery != null) {
                escpos.writeLF("--------------------------------");
                escpos.write("Delivery: ");
                String deliveryGs = NumberFormat.getNumberInstance(Locale.GERMAN).format(precioDeliveryGs.intValue());
                for (int i = 22; i > deliveryGs.length(); i--) {
                    escpos.write(" ");
                }
                escpos.writeLF(deliveryGs);
            }
            escpos.writeLF("--------------------------------");
            escpos.write("Total Gs: ");
            String valorGs = NumberFormat.getNumberInstance(Locale.GERMAN)
                    .format(venta.getTotalGs().intValue() + precioDeliveryGs.intValue());
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorGs);
            escpos.write("Total Rs: ");
            String valorRs = TicketFormato.formatearTotalMoneda(venta.getTotalRs(), precioDeliveryRs);
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorRs);
            escpos.write("Total Ds: ");
            String valorDs = TicketFormato.formatearTotalMoneda(venta.getTotalDs(), precioDeliveryDs);
            for (int i = 22; i > valorGs.length(); i--) {
                escpos.write(" ");
            }
            escpos.writeLF(valorDs);
            escpos.writeLF("--------------------------------");
            for (int x = 0; x < itens.size(); x++) {
                escpos.writeLF(center, "PAGARE A LA ORDEN " + (x + 1) + "/" + itens.size());
                escpos.feed(1);
                escpos.write("Total Gs: ");
                String valorPagare = NumberFormat.getNumberInstance(Locale.GERMAN)
                        .format(itens.get(x).getValor().intValue());
                for (int i = 22; i > valorPagare.length(); i--) {
                    escpos.write(" ");
                }
                escpos.writeLF(valorPagare);
                escpos.writeLF("Fecha: " + venta.getCreadoEn().format(formatter));
                escpos.writeLF(center.setBold(true), "Venta: " + venta.getId());
                if (sucursal != null) {
                    escpos.writeLF(center, "Suc: " + sucursal.getNombre());
                    if (sucursal.getCiudad() != null) {
                        escpos.writeLF(center, sucursal.getCiudad().getDescripcion());
                    }
                }

                StringBuilder sb = new StringBuilder();
                sb.append("El dia ");
                sb.append(itens.get(x).getVencimiento().format(formatter));
                sb.append(" pagare solidariamente al Sr. FRANCO AREVALOS S.A. la suma de G$ ");
                sb.append(valorPagare);
                sb.append(
                        " por el valor recibido a mi/nuestra entera satisfaccion. En caso de retardo o incumplimiento total o parcial a la fecha de su vencimiento quedara constituida la MORA automatica, sin necesidad de interpelacion alguna.");
                escpos.write(sb.toString());
                escpos.feed(4);
                escpos.writeLF("   --------------------------   ");
                escpos.writeLF(center, "FIRMA");
                escpos.writeLF(center, "Deudor: " + venta.getCliente().getPersona().getNombre().toUpperCase());
                escpos.writeLF(center, "RUC: " + venta.getCliente().getPersona().getDocumento()
                        + getDigitoVerificadorString(venta.getCliente().getPersona().getDocumento()));
            }

            escpos.feed(1);
            escpos.writeLF(center.setBold(true), "GRACIAS POR LA PREFERENCIA");
            escpos.feed(5);
            escpos.flush();
        }
    }

    public String imprimirRecibo(Long clienteId, List<VentaCreditoInput> ventaCreditoInputList, Long usuarioId)
            throws GraphQLException {
        Cliente cliente = clienteService.findById(clienteId).orElse(null);
        Usuario usuario = usuarioService.findById(usuarioId).orElse(null);
        Double total = 0.0;
        if (cliente != null) {
            List<VentaCredito> ventaCreditoList = new ArrayList<>();
            for (VentaCreditoInput vci : ventaCreditoInputList) {
                VentaCredito vi = service.findById(new EmbebedPrimaryKey(vci.getId(), vci.getSucursalId()))
                        .orElse(null);
                if (vi != null) {
                    ventaCreditoList.add(vi);
                    total += vi.getValorTotal();
                }
            }
            return impresionService.imprimirReporteCobroVentaCredito(cliente, ventaCreditoList, total, usuario, false,
                    "");
        } else {
            throw new GraphQLException("Error al generar reporte");
        }
    }

    public String imprimirReciboMultiplesClientes(List<ClienteVentaCreditoInput> clienteVentaCreditoList,
            Long usuarioId) throws GraphQLException {
        Usuario usuario = usuarioService.findById(usuarioId).orElse(null);
        if (usuario == null) {
            throw new GraphQLException("Usuario no encontrado");
        }

        List<Cliente> clientesList = new ArrayList<>();
        Map<Long, List<VentaCredito>> ventaCreditoMap = new HashMap<>();

        for (ClienteVentaCreditoInput clienteVentaCreditoInput : clienteVentaCreditoList) {
            Long clienteId = clienteVentaCreditoInput.getClienteId();
            Cliente cliente = clienteService.findById(clienteId).orElse(null);
            if (cliente != null) {
                clientesList.add(cliente);
                List<VentaCreditoInput> ventaCreditoInputList = clienteVentaCreditoInput.getVentaCreditoInputList();
                if (ventaCreditoInputList != null && !ventaCreditoInputList.isEmpty()) {
                    List<VentaCredito> ventaCreditoList = new ArrayList<>();
                    for (VentaCreditoInput vci : ventaCreditoInputList) {
                        VentaCredito vi = service.findById(new EmbebedPrimaryKey(vci.getId(), vci.getSucursalId()))
                                .orElse(null);
                        if (vi != null) {
                            ventaCreditoList.add(vi);
                        }
                    }
                    ventaCreditoMap.put(clienteId, ventaCreditoList);
                }
            }
        }

        if (clientesList.isEmpty()) {
            throw new GraphQLException("No se encontraron clientes válidos");
        }

        return impresionService.imprimirReporteCobroVentaCreditoMultiplesClientes(clientesList, ventaCreditoMap,
                usuario);
    }

}
