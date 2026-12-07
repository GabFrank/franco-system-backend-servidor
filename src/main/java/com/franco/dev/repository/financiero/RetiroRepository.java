package com.franco.dev.repository.financiero;

import com.franco.dev.domain.EmbebedPrimaryKey;
import com.franco.dev.domain.financiero.Banco;
import com.franco.dev.domain.financiero.Retiro;
import com.franco.dev.domain.personas.Cliente;
import com.franco.dev.domain.personas.enums.TipoCliente;
import com.franco.dev.repository.HelperRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface RetiroRepository extends HelperRepository<Retiro, EmbebedPrimaryKey> {

    default Class<Retiro> getEntityClass() {
        return Retiro.class;
    }

//    @Query("select m from Retiro m " +
//            "where UPPER(CAST(id as text)) like %?1% or UPPER(nombre) like %?1% or UPPER(codigo) like %?1%")
//    public List<Retiro> findByAll(String texto);

//    Moneda findByPaisId(Long id);

    public Retiro findByIdAndSucursalId(Long id, Long sucId);

    /**
     * Toma el retiro con lock pesimista para verificarlo.
     *
     * <p>Sin esto, dos tesoreros verificando el mismo retiro a la vez (o un doble click, o un
     * reintento de red) leen los dos que no hay verificación, cuentan cada uno lo suyo y
     * acreditan dos veces la misma plata en la caja mayor. El índice único sobre
     * {@code retiro_verificacion} es la red de abajo, pero falla con un error feo; el lock
     * serializa antes y el segundo ve la verificación que dejó el primero.</p>
     *
     * <p>Mismo patrón que {@code asegurarSolicitud} en RRHH, documentado ahí por la misma
     * razón: un doble click pagaba dos veces el mismo sueldo.</p>
     */
    @org.springframework.data.jpa.repository.Lock(javax.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select r from Retiro r where r.id = :id and r.sucursalId = :sucId")
    java.util.Optional<Retiro> lockByIdAndSucursalId(@org.springframework.data.repository.query.Param("id") Long id,
                                                     @org.springframework.data.repository.query.Param("sucId") Long sucId);

    /** ¿La caja del PDV tiene algún retiro que no esté cancelado? Un estado nulo cuenta como vigente. */
    @Query("select count(r) > 0 from Retiro r where r.cajaSalidaId = :cajaId and r.sucursalId = :sucId "
            + "and (r.estado is null or r.estado <> com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO)")
    boolean existsVigenteDeCaja(@Param("cajaId") Long cajaId, @Param("sucId") Long sucId);

    /** Estado y vínculo con la caja mayor, de la base (ver {@link RetiroSituacion}). Vacío si el retiro no existe. */
    @Query("select new com.franco.dev.repository.financiero.RetiroSituacion(r.estado, r.movimientoCajaVirtualId, r.cajaVirtualId) "
            + "from Retiro r where r.id = :id and r.sucursalId = :sucId")
    java.util.Optional<RetiroSituacion> findSituacion(@Param("id") Long id, @Param("sucId") Long sucId);

    /**
     * Cambian solo el estado. No se guarda la entidad: sin {@code @DynamicUpdate} eso reescribe la fila
     * entera con lo que la request tuviera cargado, y pisaría la caja mayor que asignó una verificación.
     * Limpian el contexto de persistencia: la instancia que quedó cargada tiene el estado anterior, y si
     * algo más la guardara en la misma request (dos mutations en un mismo pedido) lo volvería a escribir.
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Retiro r set r.estado = com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO "
            + "where r.id = :id and r.sucursalId = :sucId")
    int marcarCancelado(@Param("id") Long id, @Param("sucId") Long sucId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Retiro r set r.estado = com.franco.dev.domain.financiero.enums.EstadoRetiro.CONCLUIDO "
            + "where r.id = :id and r.sucursalId = :sucId")
    int marcarConcluido(@Param("id") Long id, @Param("sucId") Long sucId);

    public List<Retiro> findByCajaSalidaId(Long id);

    List<Retiro> findByCajaSalidaIdAndSucursalId(Long cajaSalidaId, Long sucursalId);

    /** Retiros destinados a una caja mayor, aún no posteados y ya concluidos (poller de tesorería, F3). */
    @Query("select r from Retiro r where r.cajaVirtualId is not null and r.movimientoCajaVirtualId is null " +
            "and r.estado in (com.franco.dev.domain.financiero.enums.EstadoRetiro.CONCLUIDO, " +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.VERIFICADO_CONCLUIDO_SIN_PROBLEMA, " +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.VERIFICADO_CONCLUIDO_CON_PROBLEMA)")
    List<Retiro> findPendientesIngresoCajaMayor(Pageable pageable);

    @Query("select r from Retiro r " +
            "left join r.cajaSalida ca " +
            "left join r.responsable res " +
            "left join r.usuario u " +
            "where " +
            "(r.id = :id or :id is null) and " +
            "(ca.id = :cajaId or :cajaId is null) and " +
            "(r.sucursalId = :sucId or :sucId is null) and " +
            "(res.id = :responsableId or :responsableId is null) and " +
            "(u.id = :cajeroId or :cajeroId is null) " +
            "order by r.id desc, r.sucursalId desc")
    List<Retiro> findByAll(Long id, Long cajaId, Long sucId, Long responsableId, Long cajeroId, Pageable pageable);

    @Query("select r from Retiro r " +
            "left join r.cajaSalida ca " +
            "left join r.responsable res " +
            "left join r.usuario u " +
            "where " +
            "(r.id = :id or :id is null) and " +
            "(ca.id = :cajaId or :cajaId is null) and " +
            "(r.sucursalId = :sucId or :sucId is null) and " +
            "(res.id = :responsableId or :responsableId is null) and " +
            "(u.id = :cajeroId or :cajeroId is null) " +
            "order by r.id desc, r.sucursalId desc")
    Page<Retiro> findByAllPage(Long id, Long cajaId, Long sucId, Long responsableId, Long cajeroId, Pageable pageable);

    /**
     * Retiros "flotantes": replicados desde el PDV pero aún NO asignados a una caja mayor
     * ({@code cajaVirtualId IS NULL}) y sin postear ({@code movimientoCajaVirtualId IS NULL}).
     * Se excluyen los EN_PROCESO (retiro todavía abierto en el PDV) y los CANCELADO (la plata volvió a
     * la caja del PDV: no hay nada que ingresar). El {@code estado is null} va aparte porque un
     * {@code not in} descartaría los nulos, que son casi todos los retiros. Filtrable por sucursal,
     * caja de salida (PdvCaja) y rango de fechas (creado_en).
     */
    @Query("select r from Retiro r " +
            "where r.cajaVirtualId is null and r.movimientoCajaVirtualId is null " +
            "and (r.estado is null or r.estado not in (" +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.EN_PROCESO, " +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO)) " +
            "and (:sucId is null or r.sucursalId = :sucId) " +
            "and (:cajaId is null or r.cajaSalidaId = :cajaId) " +
            "and (cast(:desde as timestamp) is null or r.creadoEn >= :desde) " +
            "and (cast(:hasta as timestamp) is null or r.creadoEn <= :hasta) " +
            "order by r.creadoEn desc, r.id desc, r.sucursalId desc")
    Page<Retiro> findFlotantes(@Param("sucId") Long sucId, @Param("cajaId") Long cajaId,
                               @Param("desde") java.time.LocalDateTime desde,
                               @Param("hasta") java.time.LocalDateTime hasta, Pageable pageable);

    /**
     * Lo mismo que {@link #findFlotantes}, limitado a un conjunto de sucursales: es el listado del rol
     * acotado, que solo ve los retiros de las sucursales de sus cajas. {@code sucIds} no puede venir
     * vacía: sin sucursales el servicio devuelve la página vacía sin consultar.
     */
    @Query("select r from Retiro r " +
            "where r.cajaVirtualId is null and r.movimientoCajaVirtualId is null " +
            "and (r.estado is null or r.estado not in (" +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.EN_PROCESO, " +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO)) " +
            "and r.sucursalId in :sucIds " +
            "and (:cajaId is null or r.cajaSalidaId = :cajaId) " +
            "and (cast(:desde as timestamp) is null or r.creadoEn >= :desde) " +
            "and (cast(:hasta as timestamp) is null or r.creadoEn <= :hasta) " +
            "order by r.creadoEn desc, r.id desc, r.sucursalId desc")
    Page<Retiro> findFlotantesEnSucursales(@Param("sucIds") java.util.List<Long> sucIds, @Param("cajaId") Long cajaId,
                                           @Param("desde") java.time.LocalDateTime desde,
                                           @Param("hasta") java.time.LocalDateTime hasta, Pageable pageable);

    /**
     * Retiros de una caja del PDV que ya no flotan: tienen marcador de procesado. Se une por el marcador y
     * no por el origen del movimiento: un retiro con varias monedas tiene un movimiento por moneda y daría
     * filas repetidas. Todo es left join porque el marcador puede ser {@code -1} (sin movimiento) y la caja
     * mayor puede faltar (limpieza histórica). Ver {@link RetiroIngresadoDto}. Como en los flotantes, quedan
     * afuera los EN_PROCESO y CANCELADO: un {@code -1} de limpieza sobre ellos no es un retiro procesado.
     */
    String SELECT_INGRESADOS = "select new com.franco.dev.repository.financiero.RetiroIngresadoDto(" +
            "r.id, r.sucursalId, s.nombre, r.cajaSalidaId, cv.id, cv.nombre, m.id, " +
            "coalesce(p.nombre, u.nickname), m.creadoEn) " +
            "from Retiro r " +
            "left join MovimientoCajaVirtual m on m.id = r.movimientoCajaVirtualId " +
            "left join CajaVirtual cv on cv.id = coalesce(r.cajaVirtualId, m.cajaVirtual.id) " +
            "left join m.usuario u left join u.persona p " +
            "left join Sucursal s on s.id = r.sucursalId " +
            "where r.movimientoCajaVirtualId is not null and r.cajaSalidaId = :cajaId " +
            "and (r.estado is null or r.estado not in (" +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.EN_PROCESO, " +
            "com.franco.dev.domain.financiero.enums.EstadoRetiro.CANCELADO)) ";

    @Query(SELECT_INGRESADOS + "and (:sucId is null or r.sucursalId = :sucId) order by r.creadoEn desc, r.id desc, r.sucursalId desc")
    List<RetiroIngresadoDto> findIngresadosDeCaja(@Param("cajaId") Long cajaId, @Param("sucId") Long sucId,
                                                  Pageable pageable);

    /** Lo mismo, limitado a las sucursales del rol acotado. {@code sucIds} no puede venir vacía. */
    @Query(SELECT_INGRESADOS + "and r.sucursalId in :sucIds order by r.creadoEn desc, r.id desc, r.sucursalId desc")
    List<RetiroIngresadoDto> findIngresadosDeCajaEnSucursales(@Param("cajaId") Long cajaId,
                                                              @Param("sucIds") List<Long> sucIds,
                                                              Pageable pageable);

}