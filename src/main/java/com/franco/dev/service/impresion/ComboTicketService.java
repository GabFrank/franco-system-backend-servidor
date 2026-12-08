package com.franco.dev.service.impresion;

import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.productos.Combo;
import com.franco.dev.domain.productos.ComboItem;
import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.service.financiero.CambioService;
import com.franco.dev.service.financiero.MonedaService;
import com.franco.dev.service.productos.ComboService;
import com.franco.dev.service.productos.PrecioPorSucursalService;
import com.franco.dev.service.utils.ImageService;
import com.franco.dev.utilitarios.print.ComboTicketEscPos;
import graphql.GraphQLException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static com.franco.dev.service.utils.PrintingService.resize;

/** Datos del ticket del combo (ticketEscpos COMBO): precio principal de hoy y cambio del PDV. */
@Slf4j
@Service
@AllArgsConstructor
public class ComboTicketService {

    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");

    private final ComboService comboService;
    private final PrecioPorSucursalService precioPorSucursalService;
    private final MonedaService monedaService;
    private final CambioService cambioService;
    private final ImageService imageService;

    @Transactional(readOnly = true)
    public void escribir(Long comboId, String local, OutputStream destino) throws Exception {
        Combo combo = comboService.findById(comboId)
                .orElseThrow(() -> new GraphQLException("El combo " + comboId + " no existe"));
        ComboTicketEscPos.Datos d = new ComboTicketEscPos.Datos();
        d.logo = logo();
        d.local = local;
        d.codigo = combo.getCodigo();
        d.descripcion = combo.getDescripcion();
        d.precio = combo.getPrecio();
        d.fecha = LocalDateTime.now().format(FECHA);
        for (ComboItem ci : comboService.items(comboId)) {
            Presentacion p = ci.getPresentacion();
            ComboTicketEscPos.Item it = new ComboTicketEscPos.Item();
            it.descripcion = descripcion(p);
            it.cantidad = ci.getCantidad();
            PrecioPorSucursal precio = precioPorSucursalService.findPrincipalByPrecionacionId(p.getId());
            it.precio = precio != null ? precio.getPrecio() : null;
            d.items.add(it);
        }
        // Mismo cambio que usa el PDV para sus totales en otra moneda (moneda.cambio por denominacion).
        d.cambioRs = cambio("REAL");
        d.cambioDs = cambio("DOLAR");
        ComboTicketEscPos.escribir(d, destino);
    }

    /** El producto, y la presentacion si no es la unidad (un pack de 6 no se confunde con una lata). */
    static String descripcion(Presentacion p) {
        String producto = p.getProducto() != null ? p.getProducto().getDescripcion() : "";
        Double cant = p.getCantidad();
        return cant != null && cant > 1 ? producto + " x" + cant.intValue() : producto;
    }

    private Double cambio(String denominacion) {
        List<Moneda> monedas = monedaService.findAll2();
        return monedas.stream()
                .filter(m -> denominacion.equalsIgnoreCase(m.getDenominacion()))
                .findFirst()
                .map(m -> cambioService.findLastValorEnGsByMonedaId(m.getId()))
                .orElse(null);
    }

    /** El logo de los tickets; sin el archivo sale el ticket sin logo. */
    private BufferedImage logo() {
        try {
            File f = new File(imageService.getImagePath() + "logo.png");
            return f.isFile() ? resize(ImageIO.read(f), 200, 100) : null;
        } catch (Exception e) {
            log.warn("Ticket del combo sin logo: {}", e.getMessage());
            return null;
        }
    }
}
