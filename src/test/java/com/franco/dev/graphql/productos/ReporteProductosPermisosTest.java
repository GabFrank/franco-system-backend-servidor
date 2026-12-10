package com.franco.dev.graphql.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.service.empresarial.SucursalService;
import com.franco.dev.service.personas.UsuarioService;
import com.franco.dev.service.productos.PrecioSecurityFalso;
import com.franco.dev.service.productos.ProductoService;
import graphql.GraphQLException;
import org.junit.jupiter.api.Test;
import org.springframework.objenesis.ObjenesisStd;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * #715: el reporte de productos decide qué mostrar con la sesión, no con el usuarioId ni el
 * nombre que manda el cliente.
 */
class ReporteProductosPermisosTest {

    private static final Long ID_ADMIN = 1L;
    private static final Long ID_COMPRAS = 7L;

    private ProductoService service;
    private UsuarioService usuarioService;

    private ProductoGraphQL resolver(PrecioSecurityFalso seg) {
        ProductoGraphQL r = new ObjenesisStd().newInstance(ProductoGraphQL.class);
        service = mock(ProductoService.class);
        usuarioService = mock(UsuarioService.class);
        SucursalService sucursalService = mock(SucursalService.class);
        Sucursal compras = new Sucursal();
        compras.setId(ID_COMPRAS);
        compras.setNombre("COMPRAS");
        when(sucursalService.findById(ID_COMPRAS)).thenReturn(Optional.of(compras));
        ReflectionTestUtils.setField(r, "seg", seg);
        ReflectionTestUtils.setField(r, "service", service);
        ReflectionTestUtils.setField(r, "usuarioService", usuarioService);
        ReflectionTestUtils.setField(r, "sucursalService", sucursalService);
        return r;
    }

    private static Usuario usuario(Long id, String nick) {
        Usuario u = new Usuario();
        u.setId(id);
        u.setNickname(nick);
        return u;
    }

    private static void exportar(ProductoGraphQL r, Long sucursalId, Long usuarioId, String usuario) throws Exception {
        r.exportarReporteConFiltros(null, false, null, null, null, null, null, null, null, null,
                sucursalId, usuarioId, usuario);
    }

    @Test
    void sinRolesElIdDeUnAdminNoAbreComprasNiCostos() throws Exception {
        ProductoGraphQL r = resolver(new PrecioSecurityFalso().conUsuario(usuario(20L, "CAJERO")));

        exportar(r, ID_COMPRAS, ID_ADMIN, "ADMIN");

        // COMPRAS se quita del filtro, sin costos, y el reporte sale a nombre de la sesión.
        verify(service).exportarReporteConFiltros(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                isNull(), eq(20L), eq("CAJERO"), eq(false), eq(false));
        verifyNoInteractions(usuarioService);
    }

    @Test
    void conLosRolesDeLaSesionVeComprasYCostos() throws Exception {
        ProductoGraphQL r = resolver(new PrecioSecurityFalso("VER STOCK COMPRAS", "EDITAR PRODUCTOS")
                .conUsuario(usuario(30L, "COMPRADOR")));

        exportar(r, ID_COMPRAS, 999L, "OTRO");

        verify(service).exportarReporteConFiltros(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                eq(ID_COMPRAS), eq(30L), eq("COMPRADOR"), eq(true), eq(true));
    }

    @Test
    void verStockComprasNoAlcanzaParaCostos() throws Exception {
        ProductoGraphQL r = resolver(new PrecioSecurityFalso("VER STOCK COMPRAS").conUsuario(usuario(31L, "DEPOSITO")));

        exportar(r, null, ID_ADMIN, "ADMIN");

        verify(service).exportarReporteConFiltros(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                isNull(), eq(31L), eq("DEPOSITO"), eq(true), eq(false));
    }

    @Test
    void sinSesionNoHayReporte() {
        ProductoGraphQL r = resolver(new PrecioSecurityFalso("ADMIN"));

        assertThrows(GraphQLException.class, () -> exportar(r, null, ID_ADMIN, "ADMIN"));
        verifyNoInteractions(service);
    }
}
