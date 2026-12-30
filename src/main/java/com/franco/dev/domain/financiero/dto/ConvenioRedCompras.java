package com.franco.dev.domain.financiero.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** Compras abiertas de la persona en sesión en una empresa de la red (red de convenios, lista para la PWA). */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConvenioRedCompras {
    /** Mismo nombre que {@link ConvenioRemoto#getEmpresa()} de {@code convenioRedMisCreditos}. */
    private String empresa;
    /** Cuántas hay en total; si es mayor que {@code compras.size()}, la lista se cortó en el tope. */
    private Integer total;
    private List<ConvenioRedCompra> compras;
}
