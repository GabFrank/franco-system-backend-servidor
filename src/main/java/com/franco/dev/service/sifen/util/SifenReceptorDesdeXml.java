package com.franco.dev.service.sifen.util;

import com.roshka.sifen.core.fields.request.de.TgDatRec;
import com.roshka.sifen.core.types.TiNatRec;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Receptor de una nota de credito: el mismo gDatRec que SIFEN aprobo en la factura que acredita.
 *
 * SIFEN exige que el receptor de la nota sea el de la factura (rechazo 2441). Armarlo de nuevo desde
 * el snapshot de la nota no alcanza: la factura decide contribuyente o no con `cliente.tributa` y
 * calcula el DV cuando el RUC se guardo sin guion, y el snapshot solo trae el texto del RUC
 * (produccion 2026-12-12: RUC `80162932` declarado como cedula, la factura lo tenia como RUC con DV).
 * Tampoco trae el pais ni el tipo de documento de un receptor extranjero (#666).
 */
public final class SifenReceptorDesdeXml {

    private SifenReceptorDesdeXml() {
    }

    /**
     * gDatRec de la factura, con todos los campos que declaro; null si no hay XML, no se puede leer o
     * le falta la identificacion obligatoria de su naturaleza (quien llama cae al snapshot).
     */
    public static TgDatRec receptor(String xmlFactura) {
        if (xmlFactura == null || xmlFactura.isEmpty()) return null;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true); // la libreria lee cada campo por getLocalName
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(xmlFactura.getBytes(StandardCharsets.UTF_8)));
            NodeList l = doc.getElementsByTagNameNS("*", "gDatRec");
            if (l.getLength() == 0) return null;

            TgDatRec r = new TgDatRec();
            NodeList campos = l.item(0).getChildNodes();
            for (int i = 0; i < campos.getLength(); i++) {
                if (campos.item(i).getNodeType() == Node.ELEMENT_NODE) {
                    r.setValueFromChildNode(campos.item(i));
                }
            }
            if (!identificado(r)) {
                log("El receptor de la factura no trae su identificacion completa: va el de la nota");
                return null;
            }
            return r;
        } catch (Exception e) {
            // solo la clase: el mensaje del parser puede citar el XML, con nombre y RUC del receptor
            log("No se pudo leer el receptor del XML de la factura: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /** El documento como se imprime en el KuDE: RUC con su DV, o el numero de identidad. */
    public static String documento(TgDatRec r) {
        return r.getiNatRec() == TiNatRec.CONTRIBUYENTE ? r.getdRucRec() + "-" + r.getdDVRec() : r.getdNumIDRec();
    }

    /** Los campos sin los que SIFEN rechaza el receptor, segun su naturaleza. */
    private static boolean identificado(TgDatRec r) {
        if (r.getiNatRec() == null || r.getiTiOpe() == null || r.getcPaisRec() == null || vacio(r.getdNomRec())) {
            return false;
        }
        if (r.getiNatRec() == TiNatRec.CONTRIBUYENTE) {
            return r.getiTiContRec() != null && !vacio(r.getdRucRec());
        }
        return r.getiTipIDRec() != null && !vacio(r.getdNumIDRec());
    }

    private static boolean vacio(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static void log(String mensaje) {
        org.slf4j.LoggerFactory.getLogger(SifenReceptorDesdeXml.class).warn(mensaje);
    }
}
