package com.franco.dev.utilitarios.print;

import com.franco.dev.utilitarios.print.escpos.EscPos;
import com.franco.dev.utilitarios.print.escpos.EscPosConst;
import com.franco.dev.utilitarios.print.escpos.Style;
import com.franco.dev.utilitarios.print.escpos.barcode.BarCode;
import com.franco.dev.utilitarios.print.escpos.image.BitonalThreshold;
import com.franco.dev.utilitarios.print.escpos.image.CoffeeImageImpl;
import com.franco.dev.utilitarios.print.escpos.image.EscPosImage;
import com.franco.dev.utilitarios.print.escpos.image.BitImageWrapper;

import java.awt.image.BufferedImage;
import java.io.OutputStream;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.franco.dev.utilitarios.print.ReciboTicketEscPos.linea;
import static com.franco.dev.utilitarios.print.ReciboTicketEscPos.na;
import static com.franco.dev.utilitarios.print.ReciboTicketEscPos.wrapAncho;

/**
 * Ticket del combo para pegar en la canasta: productos, cantidades, total en guaranies, reales y
 * dolares, y al pie el codigo de barras que el cajero escanea en el PDV. Papel de 58 mm (32
 * columnas), con el logo y el formato de montos del ticket de venta. No imprime: escribe los bytes.
 */
public final class ComboTicketEscPos {

    static final int COLUMNAS = 32;
    /** Puntos por linea de una termica de 58 mm. */
    static final int PUNTOS_58MM = 384;

    private ComboTicketEscPos() {}

    public static class Item {
        public String descripcion;
        public Double cantidad;
        /** Precio principal; null si la presentacion no tiene. */
        public Double precio;
    }

    public static class Datos {
        /** Logo ya escalado; null no imprime logo. */
        public BufferedImage logo;
        public String local;
        public String codigo;
        public String descripcion;
        /** dd-MM-yyyy HH:mm de la impresion: los precios son de ese momento. */
        public String fecha;
        public List<Item> items = new ArrayList<>();
        /** Cotizacion en Gs de cada moneda; null imprime «-» en su total. */
        public Double cambioRs;
        public Double cambioDs;
    }

    public static void escribir(Datos d, OutputStream destino) throws Exception {
        EscPos esc = new EscPos(destino);
        Style center = new Style().setJustification(EscPosConst.Justification.Center);
        Style centerBold = new Style().setJustification(EscPosConst.Justification.Center).setBold(true);
        Style bold = new Style().setBold(true);
        TicketFormato f = new TicketFormato(COLUMNAS);

        if (d.logo != null) {
            BitImageWrapper logo = new BitImageWrapper();
            logo.setJustification(EscPosConst.Justification.Center);
            esc.write(logo, new EscPosImage(new CoffeeImageImpl(d.logo), new BitonalThreshold()));
        }
        for (String l : wrapAncho(na(d.descripcion), COLUMNAS, COLUMNAS)) esc.writeLF(centerBold, l);
        if (d.local != null && !d.local.trim().isEmpty()) esc.writeLF(center, na("Local: " + d.local.trim()));
        esc.writeLF("Fecha: " + d.fecha);
        esc.writeLF(linea(COLUMNAS));
        esc.writeLF("Producto");
        esc.writeLF(f.izqDer("Cant x P.U", "P.T"));
        esc.writeLF(linea(COLUMNAS));

        double totalGs = 0;
        for (Item it : d.items) {
            esc.writeLF(f.truncar(na(it.descripcion)));
            double precio = it.precio != null ? it.precio : 0d;
            double subtotal = precio * (it.cantidad != null ? it.cantidad : 0d);
            totalGs += subtotal;
            String izq = cantidad(it.cantidad) + " x " + (it.precio != null ? gs(precio) : "sin precio");
            esc.writeLF(f.izqDer(izq, gs(subtotal)));
        }
        esc.writeLF(linea(COLUMNAS));
        esc.writeLF(bold, f.izqDer("Total Gs:", gs(totalGs)));
        esc.writeLF(f.izqDer("Total Rs:", TicketFormato.formatearTotalMoneda(enMoneda(totalGs, d.cambioRs), null)));
        esc.writeLF(f.izqDer("Total Ds:", TicketFormato.formatearTotalMoneda(enMoneda(totalGs, d.cambioDs), null)));
        esc.feed(1);
        String aviso = "Precios al " + d.fecha.substring(0, 10) + ". En caja se cobra el precio del dia.";
        for (String l : wrapAncho(aviso, COLUMNAS, COLUMNAS)) esc.writeLF(center, l);
        esc.feed(1);

        BarCode barras = new BarCode()
                .setSystem(BarCode.BarCodeSystem.CODE128)
                .setBarCodeSize(anchoModulo(d.codigo), 120)
                .setHRIPosition(BarCode.BarCodeHRIPosition.NotPrinted_Default)
                .setJustification(EscPosConst.Justification.Center);
        esc.write(barras, "{B" + d.codigo);
        esc.feed(1);
        // El codigo grande abajo, por si el lector no lo toma y hay que tipearlo.
        esc.writeLF(new Style(centerBold).setFontSize(Style.FontSize._2, Style.FontSize._2), d.codigo);
        esc.feed(4);
        esc.cut(EscPos.CutMode.FULL);
        esc.close();
    }

    /** Puntos por modulo de barra: 3 (como la etiqueta que ya se lee) si el codigo entra en 58 mm, si no 2. */
    static int anchoModulo(String codigo) {
        // CODE128-B: inicio + datos + verificador = 11 modulos c/u, mas 13 de la parada.
        int modulos = 11 * (codigo.length() + 2) + 13;
        return modulos * 3 <= PUNTOS_58MM ? 3 : 2;
    }

    static Double enMoneda(double totalGs, Double cambio) {
        return cambio != null && cambio > 0 ? totalGs / cambio : null;
    }

    static String gs(double valor) {
        return NumberFormat.getNumberInstance(Locale.GERMAN).format(Math.round(valor));
    }

    /** Entera sin decimales; de balanza con hasta 3. */
    static String cantidad(Double c) {
        NumberFormat nf = NumberFormat.getNumberInstance(Locale.GERMAN);
        nf.setMaximumFractionDigits(3);
        return nf.format(c != null ? c : 0d);
    }
}
