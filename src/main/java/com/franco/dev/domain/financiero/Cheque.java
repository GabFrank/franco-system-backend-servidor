package com.franco.dev.domain.financiero;

import com.franco.dev.config.Identifiable;
import com.franco.dev.domain.operaciones.PagoDetalleCuota;
import com.franco.dev.domain.personas.Persona;
import com.franco.dev.domain.personas.Usuario;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.GenericGenerator;

import javax.persistence.*;
import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
@Entity
@Table(name = "cheque", schema = "financiero")
public class Cheque implements Identifiable<Long> {

    private static final long serialVersionUID = 1L;

    @Id
    @GenericGenerator(
            name = "assigned-identity",
            strategy = "com.franco.dev.config.AssignedIdentityGenerator"
    )
    @GeneratedValue(
            generator = "assigned-identity",
            strategy = GenerationType.IDENTITY
    )
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "chequera_id", nullable = true)
    private Chequera chequera;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "pago_detalle_cuota_id", nullable = true)
    private PagoDetalleCuota pagoDetalleCuota;

    private Double numero;

    @Column(name = "fecha_entrega")
    private LocalDateTime fechaEntrega;

    @Column(name = "fecha_pago")
    private LocalDateTime fechaPago;

    private String orden;

    private String concepto;

    private Boolean diferido;

    private Double total;

    @javax.persistence.Enumerated(javax.persistence.EnumType.STRING)
    @Column(name = "estado", length = 20)
    private com.franco.dev.domain.financiero.enums.EstadoCheque estado;

    @ManyToOne(fetch = FetchType.LAZY)
    @javax.persistence.JoinColumn(name = "moneda_id", nullable = true)
    private Moneda moneda;

    @ManyToOne(fetch = FetchType.LAZY)
    @javax.persistence.JoinColumn(name = "cuenta_bancaria_id", nullable = true)
    private CuentaBancaria cuentaBancaria;

    @Column(name = "fecha_cobro")
    private LocalDateTime fechaCobro;

    @Column(name = "motivo_anulacion", length = 200)
    private String motivoAnulacion;

    /** Motivo de la lista (#807). Null = anulado antes de V289.1 o desde un desktop viejo. */
    @javax.persistence.Enumerated(javax.persistence.EnumType.STRING)
    @Column(name = "motivo_anulacion_tipo", length = 30)
    private com.franco.dev.domain.financiero.enums.MotivoAnulacionCheque motivoAnulacionTipo;

    @Column(name = "observacion_anulacion")
    private String observacionAnulacion;

    @Column(name = "fecha_anulacion")
    private LocalDateTime fechaAnulacion;

    /** Quien anuló (el {@link #usuario} es quien emitió). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_anulacion_id", nullable = true)
    private Usuario usuarioAnulacion;

    @Column(name = "movimiento_bancario_id")
    private Long movimientoBancarioId;

    /**
     * Anulado con la hoja sin usar (issue #786): el número queda libre y lo toma la próxima emisión. Null o false =
     * el cheque ocupa su número (todos los anteriores a V305.3).
     */
    @Column(name = "numero_liberado")
    private Boolean numeroLiberado;

    /** Nombre del beneficiario/destinatario (editable; default = nombre del proveedor). */
    private String beneficiario;

    /** true = nominal (a nombre del beneficiario); false = al portador. */
    private Boolean nominal;

    /** Proveedor al que se emitió (issue #601). Null = beneficiario libre, o cheque anterior a V278.5. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "proveedor_id", nullable = true)
    private com.franco.dev.domain.personas.Proveedor proveedor;

    /** Id del primer cheque de su emisión en cuotas ({@code emitirCheques}); null = emitido solo. */
    @Column(name = "lote_id")
    private Long loteId;

    /** Aviso de la emisión para quien emitió (fondos insuficientes en un EMITIDO). No se guarda. */
    @Transient
    private String avisoFondos;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "firmante", nullable = true)
    private Persona firmante;

    @Column(name = "creado_en")
    private LocalDateTime creadoEn;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "usuario_id", nullable = true)
    private Usuario usuario;
} 