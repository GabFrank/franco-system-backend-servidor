package com.franco.dev.domain.financiero;

import com.franco.dev.domain.personas.Usuario;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.CreationTimestamp;

import javax.persistence.*;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Un conteo de efectivo de una caja mayor en una moneda (issue #815). No se edita ni se borra: cada
 * conteo es un registro nuevo. No confundir con {@link Conteo}, que es la apertura o el cierre del PDV.
 *
 * No se replica a las filiales (no lleva fila en {@code configuraciones.replication_table}).
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "caja_virtual_conteo", schema = "financiero")
public class ConteoCajaVirtual implements Serializable {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "caja_virtual_id", nullable = false)
    private CajaVirtual cajaVirtual;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "moneda_id", nullable = false)
    private Moneda moneda;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @CreationTimestamp
    @Column(name = "creado_en", nullable = false)
    private LocalDateTime creadoEn;

    /** Saldo de (caja, moneda) al guardar, leído con lock: no es el que tenía el cliente en pantalla. */
    @Column(name = "saldo_sistema", nullable = false)
    private BigDecimal saldoSistema;

    @Column(name = "contado", nullable = false)
    private BigDecimal contado;

    /** contado − saldoSistema. Negativo = faltante. */
    @Column(name = "diferencia", nullable = false)
    private BigDecimal diferencia;

    /** El AJUSTE que generó. Null = se contó y no se ajustó. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "movimiento_id")
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private MovimientoCajaVirtual movimiento;

    /** Vacío en una caja vacía y en el ajuste de un desktop anterior al #815, que no manda los billetes. */
    @OneToMany(mappedBy = "conteo", cascade = CascadeType.PERSIST, fetch = FetchType.LAZY)
    @OrderBy("valor DESC")
    @BatchSize(size = 50)
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    private List<ConteoCajaVirtualBillete> billetes = new ArrayList<>();

    public void agregarBillete(ConteoCajaVirtualBillete b) {
        b.setConteo(this);
        billetes.add(b);
    }

    public Long getMovimientoId() {
        return movimiento != null ? movimiento.getId() : null;
    }

    /** Anular el AJUSTE no toca el conteo: se contó igual. */
    public Boolean getAjusteAnulado() {
        return movimiento != null && Boolean.FALSE.equals(movimiento.getActivo());
    }
}
