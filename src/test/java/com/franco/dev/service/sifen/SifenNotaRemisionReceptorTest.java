package com.franco.dev.service.sifen;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import com.franco.dev.domain.financiero.NotaRemision;
import com.franco.dev.domain.general.Pais;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.service.financiero.DocumentoElectronicoService;
import com.franco.dev.service.financiero.EventoNominacionDEService;
import com.franco.dev.service.sifen.util.SifenReceptorDesdeXml;
import com.franco.dev.service.sifen.util.SifenReceptorHelper;
import com.franco.dev.utilitarios.CalcularVerificadorRuc;
import com.roshka.sifen.core.fields.request.de.TgDatRec;
import com.roshka.sifen.core.types.*;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Receptor de la nota de remisión (#770): con las reglas de la factura y no con la de «guion = persona
 * jurídica, si no cédula», que en la nota de crédito terminó en el rechazo 2441 del 12/12.
 */
class SifenNotaRemisionReceptorTest {

    private static final String CDC = "01800123456001001000000122026091712345678901";

    private static NotaRemision nota(String nombre, String documento) {
        NotaRemision n = new NotaRemision();
        n.setFacturaLegalId(5L);
        n.setSucursalId(2L);
        n.setReceptorNombre(nombre);
        n.setReceptorRuc(documento);
        n.setReceptorDireccion("RUTA 1 KM 20");
        n.setReceptorDepartamento("CENTRAL");
        n.setReceptorCodigoCiudad(12);
        n.setReceptorCiudad("SAN LORENZO");
        return n;
    }

    private static Cliente cliente(Boolean tributa) {
        Cliente c = new Cliente();
        c.setPersona(new Persona());
        c.setTributa(tributa);
        return c;
    }

    // ---- reglas del receptor cargado en la nota ----

    @Test
    void unRucSinGuionDeUnClienteQueTributaEsContribuyenteConElDvCalculado() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("FRANCO SA", "80099482"), cliente(true));

        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTiOpe.B2B, r.getiTiOpe());
        assertEquals(TiTipCont.PERSONA_JURIDICA, r.getiTiContRec());
        assertEquals("80099482", r.getdRucRec());
        assertEquals(Short.valueOf((short) 5), r.getdDVRec());
        assertEquals("RUTA 1 KM 20", r.getdDirRec());
        assertEquals(12, r.getcCiuRec());
    }

    @Test
    void unaPersonaFisicaConRucNoSaleComoJuridica() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("JUAN PEREZ", "4043581"), cliente(true));

        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTipCont.PERSONA_FISICA, r.getiTiContRec());
        assertEquals(Short.valueOf((short) CalcularVerificadorRuc.getDigitoVerificador("4043581")), r.getdDVRec());
    }

    @Test
    void unRucEscritoConSuDvEsContribuyenteAunqueElClienteNoTribute() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("FRANCO SA", "80099482-5"), cliente(false));

        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals("80099482", r.getdRucRec());
        assertEquals(Short.valueOf((short) 5), r.getdDVRec());
    }

    @Test
    void laTransferenciaSinClienteDeclaraALaPropiaEmpresa() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("FRANCO SA", "80099482-5"), null);

        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTipCont.PERSONA_JURIDICA, r.getiTiContRec());
    }

    @Test
    void unRucConEspaciosAlrededorDelGuionSigueSiendoRuc() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("FRANCO SA", " 80099482 - 5 "), null);

        assertEquals(TiNatRec.CONTRIBUYENTE, r.getiNatRec());
        assertEquals("80099482", r.getdRucRec());
    }

    @Test
    void unDvMalCargadoSeRechazaAntesDeConsumirElCdcYNombraElDocumento() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SifenNotaRemisionBuilder.construirReceptor(nota("FRANCO SA", "80099482-1"), null));
        assertTrue(e.getMessage().contains("80099482-1"), e.getMessage());
    }

    @Test
    void unDocumentoSinGuionYSinClienteQueTributeEsCedula() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("JUAN PEREZ", "4567890"), cliente(false));

        assertEquals(TiNatRec.NO_CONTRIBUYENTE, r.getiNatRec());
        assertEquals(TiTiOpe.B2C, r.getiTiOpe());
        assertEquals(TiTipDocRec.CEDULA_PARAGUAYA, r.getiTipIDRec());
        assertEquals("4567890", r.getdNumIDRec());
    }

    @Test
    void unClienteExtranjeroSaleB2fConSuPais() {
        Cliente c = cliente(false);
        Pais brasil = new Pais();
        brasil.setCodigo("BR");
        c.getPersona().setPais(brasil);

        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("JOAO DA SILVA", "FX987654"), c);

        assertEquals(TiTiOpe.B2F, r.getiTiOpe());
        assertEquals(PaisType.BRA, r.getcPaisRec());
        assertEquals(TiTipDocRec.PASAPORTE, r.getiTipIDRec());
    }

    @Test
    void sinDocumentoSaleInnominadoYLoRechazaElValidador() {
        TgDatRec r = SifenNotaRemisionBuilder.construirReceptor(nota("JUAN PEREZ", null), null);
        assertEquals(TiTipDocRec.INNOMINADO, r.getiTipIDRec());
    }

    // ---- conversión que comparten la factura y la remisión ----

    @Test
    void laConversionDeLaFacturaQuedaIgual() {
        Cliente c = cliente(true);
        c.getPersona().setNombre("FRANCO SA");
        c.getPersona().setDocumento("80099482");
        TgDatRec contribuyente = SifenService.receptorSifen(SifenReceptorHelper.determinarConfiguracionReceptor(c, 100_000.0));
        assertEquals(TiNatRec.CONTRIBUYENTE, contribuyente.getiNatRec());
        assertEquals(PaisType.PRY, contribuyente.getcPaisRec());
        assertEquals("80099482", contribuyente.getdRucRec());
        assertEquals(Short.valueOf((short) 5), contribuyente.getdDVRec());
        // la factura siempre lo mando asi: tipo cedula con el RUC como numero
        assertEquals(TiTipDocRec.CEDULA_PARAGUAYA, contribuyente.getiTipIDRec());
        assertEquals("80099482", contribuyente.getdNumIDRec());
        assertNull(contribuyente.getdDirRec());

        Cliente ci = cliente(false);
        ci.getPersona().setNombre("juan perez");
        ci.getPersona().setDocumento("4567890");
        TgDatRec cedula = SifenService.receptorSifen(SifenReceptorHelper.determinarConfiguracionReceptor(ci, 100_000.0));
        assertEquals(TiNatRec.NO_CONTRIBUYENTE, cedula.getiNatRec());
        assertEquals("JUAN PEREZ", cedula.getdNomRec());
        assertEquals(TiTipDocRec.CEDULA_PARAGUAYA, cedula.getiTipIDRec());
        assertNull(cedula.getdRucRec());
    }

    // ---- receptor de la factura asociada ----

    private static String xmlFactura(String gDatRec) {
        return "<rDE xmlns=\"http://ekuatia.set.gov.py/sifen/xsd\"><DE Id=\"" + CDC + "\"><gDatGralOpe>"
                + "<gDatRec>" + gDatRec + "</gDatRec></gDatGralOpe></DE></rDE>";
    }

    private SifenService service(String xml) {
        SifenService s = new ObjenesisStd().newInstance(SifenService.class);
        EventoNominacionDEService eventos = mock(EventoNominacionDEService.class);
        when(eventos.findActivosByCdcDocumento(CDC)).thenReturn(Collections.emptyList());
        DocumentoElectronicoService des = mock(DocumentoElectronicoService.class);
        DocumentoElectronico de = new DocumentoElectronico();
        de.setXmlOriginal(xml);
        when(des.findByFacturaLegalId(5L, 2L)).thenReturn(Optional.of(de));
        ReflectionTestUtils.setField(s, "eventoNominacionDEService", eventos);
        ReflectionTestUtils.setField(s, "documentoElectronicoService", des);
        return s;
    }

    @Test
    void conFacturaElectronicaVaElReceptorQueLaFacturaDeclaro() {
        String rucConDv = "<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec><dDesPaisRe>Paraguay</dDesPaisRe>"
                + "<iTiContRec>2</iTiContRec><dRucRec>80162932</dRucRec><dDVRec>2</dDVRec><dNomRec>EMPRESA SA</dNomRec>";

        TgDatRec r = service(xmlFactura(rucConDv)).receptorDeLaFacturaDeRemision(nota("OTRO NOMBRE", "80162932"), CDC);

        assertEquals("80162932", r.getdRucRec());
        assertEquals(Short.valueOf((short) 2), r.getdDVRec());
        assertEquals("EMPRESA SA", r.getdNomRec());
    }

    @Test
    void elReceptorDeLaFacturaLlevaLaUbicacionDeLaNota() {
        // la factura a un nacional no declara direccion; la NRE la informa siempre
        TgDatRec deLaFactura = SifenReceptorDesdeXml.receptor(xmlFactura(
                "<iNatRec>1</iNatRec><iTiOpe>1</iTiOpe><cPaisRec>PRY</cPaisRec><dDesPaisRe>Paraguay</dDesPaisRe>"
                + "<iTiContRec>2</iTiContRec><dRucRec>80162932</dRucRec><dDVRec>2</dDVRec><dNomRec>EMPRESA SA</dNomRec>"));
        SifenNotaRemisionBuilder builder = new SifenNotaRemisionBuilder();
        builder.configurar(2, true, "info");
        NotaRemision n = SifenNotaRemisionBuilderTest.notaManual();

        TgDatRec r = builder.construir(n, SifenNotaRemisionBuilderTest.items(), SifenNotaRemisionBuilderTest.timbrado(),
                SifenNotaRemisionBuilderTest.sucursal(), CDC, deLaFactura, null).getgDatGralOpe().getgDatRec();

        assertEquals("80162932", r.getdRucRec());
        assertEquals(n.getReceptorDireccion(), r.getdDirRec());
        assertEquals(n.getReceptorCodigoCiudad(), r.getcCiuRec());
        assertEquals(n.getReceptorCiudad(), r.getdDesCiuRec());
        assertNotNull(r.getcDepRec());
    }

    @Test
    void unaFacturaInnominadaNoDaReceptor() {
        String innominado = "<iNatRec>2</iNatRec><iTiOpe>2</iTiOpe><cPaisRec>PRY</cPaisRec><dDesPaisRe>Paraguay</dDesPaisRe>"
                + "<iTipIDRec>5</iTipIDRec><dDTipIDRec>Innominado</dDTipIDRec><dNumIDRec>0</dNumIDRec><dNomRec>Sin Nombre</dNomRec>";

        assertNull(service(xmlFactura(innominado)).receptorDeLaFacturaDeRemision(nota("JUAN PEREZ", "4567890"), CDC));
    }
}
