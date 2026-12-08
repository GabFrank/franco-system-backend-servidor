package com.franco.dev.domain.productos;

import com.franco.dev.config.Identifiable;
import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import javax.persistence.*;
import java.time.LocalDateTime;

/** Combo por codigo para el PDV: lista de presentaciones que el cajero carga de una vez. MAIN_TO_ALL. */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "combo", schema = "productos")
public class Combo implements Identifiable<Long> {

    private static final long serialVersionUID = 1L;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String codigo;

    private String descripcion;

    private Boolean activo = true;

    @Column(name = "todas_sucursales")
    private Boolean todasSucursales = true;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id")
    private Usuario usuario;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;

    /** Precio del combo en guaranies; null = la suma de sus productos. El PDV reparte la rebaja por linea. */
    private Double precio;
}
