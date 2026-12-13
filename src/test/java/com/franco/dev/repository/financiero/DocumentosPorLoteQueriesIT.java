package com.franco.dev.repository.financiero;

import com.franco.dev.domain.financiero.DocumentoElectronico;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Documentos de un lote contra Postgres real. La JPQL anterior fallaba siempre («no se pudo determinar
 * el tipo del parametro») y, sin sucursal, mezclaba lotes con el mismo id (la PK de lote_de es
 * (id, sucursal_id) y los ids se repiten entre sucursales). Se pide a mano:
 *
 *   ./mvnw test -Dit.loteDe=true -Dtest=DocumentosPorLoteQueriesIT \
 *       -Dspring.datasource.url=jdbc:postgresql://localhost:5551/una_base
 *
 * Ids de 900 millones e impares (el central rechaza los pares, V226.1). Transaccional: lo sembrado se
 * revierte al terminar.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.flyway.enabled=false",
                "spring.jpa.hibernate.ddl-auto=none"
        })
@ActiveProfiles({"dev", "user-dev"})
@Transactional
@EnabledIfSystemProperty(named = "it.loteDe", matches = "true")
class DocumentosPorLoteQueriesIT {

    private static final long LOTE = 900000001L;

    @Autowired
    private DocumentoElectronicoRepository repository;

    @Autowired
    private EntityManager em;

    private long sucursalA;
    private long sucursalB;

    @BeforeEach
    void sembrar() {
        Number ocupados = (Number) em.createNativeQuery("select " +
                        "(select count(*) from financiero.lote_de where id >= " + LOTE + ") + " +
                        "(select count(*) from financiero.documento_electronico where id >= " + LOTE + ")")
                .getSingleResult();
        assertEquals(0, ocupados.intValue(), "los ids de prueba tienen que estar libres en la base");

        @SuppressWarnings("unchecked")
        List<Number> sucursales = em.createNativeQuery(
                "select s.id from empresarial.sucursal s where (select count(*) from financiero.factura_legal f " +
                "where f.sucursal_id = s.id and not exists (select 1 from financiero.documento_electronico d " +
                "where d.factura_legal_id = f.id and d.sucursal_id = f.sucursal_id)) >= 2 order by s.id limit 2").getResultList();
        sucursalA = sucursales.get(0).longValue();
        sucursalB = sucursales.get(1).longValue();

        // El mismo id de lote en dos sucursales; dos documentos en A y uno en B, cada uno colgado de una
        // factura real sin documento (FK a factura_legal y un solo DE por factura).
        List<Number> facturasA = facturasSinDocumento(sucursalA, 2);
        List<Number> facturasB = facturasSinDocumento(sucursalB, 1);
        lote(sucursalA);
        lote(sucursalB);
        documento(900000001L, sucursalA, facturasA.get(0).longValue());
        documento(900000003L, sucursalA, facturasA.get(1).longValue());
        documento(900000005L, sucursalB, facturasB.get(0).longValue());
    }

    @Test
    void devuelveSoloLosDocumentosDelLoteDeEsaSucursal() {
        List<DocumentoElectronico> deA = repository.findByLoteDeIdAndSucursalId(LOTE, sucursalA);
        List<DocumentoElectronico> deB = repository.findByLoteDeIdAndSucursalId(LOTE, sucursalB);

        assertEquals(2, deA.size());
        deA.forEach(d -> assertEquals(sucursalA, d.getSucursalId()));
        assertEquals(1, deB.size());
        assertEquals(900000005L, deB.get(0).getId());
    }

    private void lote(long sucursalId) {
        em.createNativeQuery("insert into financiero.lote_de (id, sucursal_id, estado) values (?1, ?2, 'PROCESADO')")
                .setParameter(1, LOTE).setParameter(2, sucursalId).executeUpdate();
    }

    @SuppressWarnings("unchecked")
    private List<Number> facturasSinDocumento(long sucursalId, int cuantas) {
        List<Number> ids = em.createNativeQuery("select f.id from financiero.factura_legal f " +
                        "where f.sucursal_id = ?1 and not exists (select 1 from financiero.documento_electronico d " +
                        "where d.factura_legal_id = f.id and d.sucursal_id = f.sucursal_id) order by f.id limit ?2")
                .setParameter(1, sucursalId).setParameter(2, cuantas).getResultList();
        assertEquals(cuantas, ids.size(), "la sucursal " + sucursalId + " necesita facturas sin documento electronico");
        return ids;
    }

    private void documento(long id, long sucursalId, long facturaLegalId) {
        em.createNativeQuery("insert into financiero.documento_electronico " +
                        "(id, sucursal_id, factura_legal_id, lote_de_id, estado) values (?1, ?2, ?3, ?4, 'APROBADO')")
                .setParameter(1, id).setParameter(2, sucursalId).setParameter(3, facturaLegalId)
                .setParameter(4, LOTE).executeUpdate();
    }
}
