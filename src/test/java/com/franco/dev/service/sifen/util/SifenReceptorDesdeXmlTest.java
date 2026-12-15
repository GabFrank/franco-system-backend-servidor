package com.franco.dev.service.sifen.util;

import com.roshka.sifen.core.fields.request.de.TgDatRec;
import com.roshka.sifen.core.types.PaisType;
import com.roshka.sifen.core.types.TDepartamento;
import com.roshka.sifen.core.types.TiNatRec;
import com.roshka.sifen.core.types.TiTiOpe;
import com.roshka.sifen.core.types.TiTipCont;
import com.roshka.sifen.core.types.TiTipDocRec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** El receptor de la NC es el que la SET aprobo en la factura, sea cual sea su tipo (rechazo 2441). */
public class SifenReceptorDesdeXmlTest {

    static String xml(String gDatRec) {
        return "<rDE xmlns=\"http://ekuatia.set.gov.py/sifen/xsd\"><DE Id=\"1\"><gDatGralOpe><gDatRec>"
                + gDatRec + "</gDatRec></gDatGralOpe></DE></rDE>";
    }

    /** El gDatRec de la factura 234397 de bodega, aprobada: la NC sobre ella salio como cedula. */
    public static final String FACTURA_VENTURIO = xml("<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec>"
            + "<dDesPaisRe>Paraguay</dDesPaisRe><iTiContRec>2</iTiContRec><dRucRec>80162932</dRucRec>"
            + "<dDVRec>2</dDVRec><dNomRec>VENTURIO SOCIEDAD ANONIMA</dNomRec>");

    @Test
    void unContribuyentePersonaJuridicaSeCopiaConSuRucYDv() {
        TgDatRec r = SifenReceptorDesdeXml.receptor(FACTURA_VENTURIO);
        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTiOpe.B2B, r.getiTiOpe());
        assertEquals(PaisType.PRY, r.getcPaisRec());
        assertEquals(TiTipCont.PERSONA_JURIDICA, r.getiTiContRec());
        assertEquals("80162932", r.getdRucRec());
        assertEquals(2, r.getdDVRec());
        assertEquals("VENTURIO SOCIEDAD ANONIMA", r.getdNomRec());
        assertNull(r.getiTipIDRec());
    }

    @Test
    void unContribuyentePersonaFisicaSigueSiendoFisica() {
        TgDatRec r = SifenReceptorDesdeXml.receptor(xml("<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec>"
                + "<iTiContRec>1</iTiContRec><dRucRec>3558966</dRucRec><dDVRec>0</dDVRec><dNomRec>JUAN PEREZ</dNomRec>"
                + "<dDirRec>CALLE 1</dDirRec><dNumCasRec>12</dNumCasRec><cDepRec>18</cDepRec><cCiuRec>3383</cCiuRec>"
                + "<dDesCiuRec>CURUGUATY</dDesCiuRec><dTelRec>0981000000</dTelRec>"));
        assertEquals(TiTipCont.PERSONA_FISICA, r.getiTiContRec());
        assertEquals(0, r.getdDVRec());
        assertEquals("CALLE 1", r.getdDirRec());
        assertEquals(12, r.getdNumCasRec());
        assertEquals(TDepartamento.CANINDEYU, r.getcDepRec());
        assertEquals(3383, r.getcCiuRec());
        assertEquals("CURUGUATY", r.getdDesCiuRec());
        assertEquals("0981000000", r.getdTelRec());
    }

    @Test
    void unNoContribuyenteConCedulaSeCopiaConSuDocumento() {
        TgDatRec r = SifenReceptorDesdeXml.receptor(xml("<iNatRec>2</iNatRec><iTiOpe>2</iTiOpe><cPaisRec>PRY</cPaisRec>"
                + "<iTipIDRec>1</iTipIDRec><dDTipIDRec>Cédula paraguaya</dDTipIDRec><dNumIDRec>4567890</dNumIDRec>"
                + "<dNomRec>MARIA GOMEZ</dNomRec>"));
        assertEquals(TiNatRec.NO_CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTipDocRec.CEDULA_PARAGUAYA, r.getiTipIDRec());
        assertEquals("4567890", r.getdNumIDRec());
        assertNull(r.getdRucRec());
    }

    @Test
    void sinLaIdentificacionDeSuNaturalezaVaElSnapshot() {
        // contribuyente sin RUC
        assertNull(SifenReceptorDesdeXml.receptor(xml("<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec>"
                + "<iTiContRec>2</iTiContRec><dNomRec>X SA</dNomRec>")));
        // no contribuyente sin numero de documento
        assertNull(SifenReceptorDesdeXml.receptor(xml("<iNatRec>2</iNatRec><iTiOpe>2</iTiOpe><cPaisRec>PRY</cPaisRec>"
                + "<iTipIDRec>1</iTipIDRec><dNomRec>MARIA</dNomRec>")));
        // sin nombre
        assertNull(SifenReceptorDesdeXml.receptor(xml("<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec>"
                + "<iTiContRec>2</iTiContRec><dRucRec>80162932</dRucRec><dDVRec>2</dDVRec>")));
        // sin gDatRec
        assertNull(SifenReceptorDesdeXml.receptor("<rDE xmlns=\"http://ekuatia.set.gov.py/sifen/xsd\"><DE/></rDE>"));
        assertNull(SifenReceptorDesdeXml.receptor(""));
    }
}
