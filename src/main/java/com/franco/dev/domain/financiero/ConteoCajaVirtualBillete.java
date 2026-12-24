package com.franco.dev.domain.financiero;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

import javax.persistence.*;
import java.io.Serializable;
import java.math.BigDecimal;

/** Cuántos billetes (o monedas) de un valor había en un {@link ConteoCajaVirtual}. */
@Data
@NoArgsConstructor
@Entity
@Table(name = "caja_virtual_conteo_detalle", schema = "financiero")
public class ConteoCajaVirtualBillete implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conteo_id", nullable = false)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private ConteoCajaVirtual conteo;

    /** El valor y no el id de la denominación: si se recrea, el conteo se sigue leyendo igual. */
    @Column(name = "valor", nullable = false)
    private BigDecimal valor;

    @Column(name = "cantidad", nullable = false)
    private Integer cantidad;
}
