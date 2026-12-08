package com.franco.dev.domain.operaciones;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.Moneda;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.PrecioPorSucursal;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.domain.productos.Producto;
import com.franco.dev.domain.productos.enums.UnidadMedida;
import com.franco.dev.utilitarios.PostgreSQLEnumType;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.*;

import javax.persistence.*;
import javax.persistence.Entity;
import javax.persistence.Table;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "venta_item", schema = "operaciones")
@TypeDef(
        name = "unidad_medida",
        typeClass = PostgreSQLEnumType.class
)
@IdClass(EmbebedPrimaryKey.class)
public class VentaItem implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    private Long id;
    @Id
    @Column(name = "sucursal_id", insertable = false, updatable = false)
    private Long sucursalId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumnsOrFormulas(value = {
            @JoinColumnOrFormula(formula = @JoinFormula(value = "sucursal_id", referencedColumnName = "sucursal_id")),
            @JoinColumnOrFormula(column = @JoinColumn(name = "venta_id", referencedColumnName = "id"))
    })
    private Venta venta;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "producto_id", nullable = true)
    private Producto producto;


    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "presentacion_id", nullable = true)
    private Presentacion presentacion;

    private Double cantidad;

    private Double existencia;

    @Column(name = "costo_unitario")
    private Double precioCosto;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "precio_id", nullable = true)
    private PrecioPorSucursal precioVenta;

    private Double precio;

    @Column(name = "descuento_unitario")
    private Double valorDescuento;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;

    @Enumerated(EnumType.STRING)
    @Column(name = "unidad_medida")
    @Type(type = "unidad_medida")
    private UnidadMedida unidadMedida;


    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id", nullable = true)
    private Usuario usuario;

    private Boolean activo;

    // Rastro de la conversion del precio de lista (V260.5). precio sigue en la moneda en que se cobro.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "precio_moneda_id", nullable = true)
    private Moneda precioMoneda;

    /** Combo con el que el PDV cargo este item (V300.1); null = item suelto. Sin relacion: no hay FK. */
    @Column(name = "combo_id")
    private Long comboId;

    /** Cuantos combos de comboId tiene la venta (V300.1); igual en cada linea del combo. */
    @Column(name = "combo_cantidad")
    private Integer comboCantidad;

    @Column(name = "precio_lista")
    private BigDecimal precioLista;

    /** Unidades de la moneda de cobro por unidad de precioMoneda. */
    @Column(name = "precio_cotizacion")
    private BigDecimal precioCotizacion;

    /** Precio unitario cobrado en la moneda de la venta (V267.5); precio es su equivalente en la de la empresa. */
    @Column(name = "precio_en_moneda")
    private BigDecimal precioEnMoneda;


}