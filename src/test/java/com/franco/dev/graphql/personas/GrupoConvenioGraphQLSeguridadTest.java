package com.franco.dev.graphql.personas;

import com.franco.dev.domain.personas.GrupoConvenio;
import com.franco.dev.graphql.personas.input.GrupoConvenioInput;
import com.franco.dev.service.personas.ConvenioSecurityFalso;
import com.franco.dev.service.personas.ConvenioSecurityService;
import com.franco.dev.service.personas.GrupoConvenioService;
import graphql.GraphQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * #735 decision 1: crear y editar grupos pide GRUPOS CONVENIO; cambiar el tope de un grupo pide TESORERIA
 * GESTIONAR (como el tope del cliente) y cambiar su limite, superusuario (como el credito). Activar o desactivar
 * un grupo con reglas cuenta como cambiarlas.
 */
class GrupoConvenioGraphQLSeguridadTest {

    private GrupoConvenioService service;

    @BeforeEach
    void setUp() {
        service = mock(GrupoConvenioService.class);
    }

    private GrupoConvenioGraphQL resolver(String... roles) {
        return new GrupoConvenioGraphQL(service, new ConvenioSecurityFalso(roles));
    }

    private void guardado(String tope, String limite, boolean activo) {
        GrupoConvenio g = new GrupoConvenio();
        g.setId(1L);
        g.setNombre("Bodega");
        g.setDescuentoTopePorcentaje(tope == null ? null : new BigDecimal(tope));
        g.setLimiteCredito(limite == null ? null : new BigDecimal(limite));
        g.setActivo(activo);
        when(service.findById(1L)).thenReturn(Optional.of(g));
    }

    private static GrupoConvenioInput input(Long id, Double tope, Double limite, Boolean activo) {
        GrupoConvenioInput in = new GrupoConvenioInput();
        in.setId(id);
        in.setNombre("Bodega");
        in.setDescuentoTopePorcentaje(tope);
        in.setLimiteCredito(limite);
        in.setActivo(activo);
        return in;
    }

    @Test
    void sinGruposConvenioNoGuarda() {
        assertThrows(GraphQLException.class, () -> resolver("VER USUARIOS").saveGrupoConvenio(input(null, null, null, true)));
        verify(service, never()).save(any(), any());
    }

    @Test
    void conGruposConvenioGuardaSinReglas() {
        resolver(ConvenioSecurityService.GRUPOS).saveGrupoConvenio(input(null, null, null, true));
        verify(service).save(any(), any());
    }

    @Test
    void topeDelGrupoPideTesoreriaGestionar() {
        guardado(null, null, true);
        assertThrows(GraphQLException.class,
                () -> resolver(ConvenioSecurityService.GRUPOS).saveGrupoConvenio(input(1L, 20d, null, true)));
        verify(service, never()).save(any(), any());
        resolver(ConvenioSecurityService.GRUPOS, ConvenioSecurityService.TESORERIA_GESTIONAR)
                .saveGrupoConvenio(input(1L, 20d, null, true));
        verify(service).save(any(), any());
    }

    @Test
    void limiteDelGrupoPideSuperusuario() {
        guardado(null, null, true);
        assertThrows(GraphQLException.class, () -> resolver(ConvenioSecurityService.GRUPOS,
                ConvenioSecurityService.TESORERIA_GESTIONAR).saveGrupoConvenio(input(1L, null, 500000d, true)));
        verify(service, never()).save(any(), any());
        resolver(ConvenioSecurityService.ADMIN).saveGrupoConvenio(input(1L, null, 500000d, true));
        verify(service).save(any(), any());
    }

    @Test
    void editarNombreSinTocarReglasNoPideMas() {
        guardado("20", "500000", true);
        resolver(ConvenioSecurityService.GRUPOS).saveGrupoConvenio(input(1L, 20d, 500000d, true));
        verify(service).save(any(), any());
    }

    @Test
    void desactivarUnGrupoConLimitePideSuperusuario() {
        guardado(null, "500000", true);
        assertThrows(GraphQLException.class,
                () -> resolver(ConvenioSecurityService.GRUPOS).saveGrupoConvenio(input(1L, null, 500000d, false)));
        verify(service, never()).save(any(), any());
    }

    @Test
    void borrarUnGrupoConTopePideTesoreriaGestionar() {
        guardado("20", null, true);
        assertThrows(GraphQLException.class, () -> resolver(ConvenioSecurityService.GRUPOS).deleteGrupoConvenio(1L));
        verify(service, never()).delete(any());
        resolver(ConvenioSecurityService.GRUPOS, ConvenioSecurityService.TESORERIA_GESTIONAR).deleteGrupoConvenio(1L);
        verify(service).delete(1L);
    }

    @Test
    void leerConVerUsuarios() {
        resolver("VER USUARIOS").gruposConvenio(null, null, 0, 10);
        verify(service).buscar(null, null, 0, 10);
    }

    @Test
    void leerSinRolDeClientesSeRechaza() {
        assertThrows(GraphQLException.class, () -> resolver("VENTA TOUCH").gruposConvenio(null, null, 0, 10));
    }
}
