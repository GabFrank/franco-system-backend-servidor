package com.franco.dev.domain.personas;

import com.franco.dev.config.Identifiable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Grupo de convenio de clientes (#735): Bodega, Restaurante, Farmacia... Sus reglas (tope de descuento y
 * limite de credito, NULL = sin regla) rigen para los clientes que lo tienen como principal y no tienen las
 * suyas. Lo escribe solo el central; baja MAIN_TO_ALL.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "grupo_convenio", schema = "personas")
public class GrupoConvenio implements Identifiable<Long> {

    @Id
    @GenericGenerator(name = "assigned-identity", strategy = "com.franco.dev.config.AssignedIdentityGenerator")
    @GeneratedValue(generator = "assigned-identity", strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String nombre;

    private String descripcion;

    @Column(name = "descuento_tope_porcentaje")
    private BigDecimal descuentoTopePorcentaje;

    @Column(name = "limite_credito")
    private BigDecimal limiteCredito;

    @Column(nullable = false)
    private Boolean activo = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;
}
