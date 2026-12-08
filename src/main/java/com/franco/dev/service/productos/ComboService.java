package com.franco.dev.service.productos;

import com.franco.dev.domain.empresarial.Sucursal;
import com.franco.dev.domain.personas.Usuario;
import com.franco.dev.domain.productos.Combo;
import com.franco.dev.domain.productos.ComboItem;
import com.franco.dev.domain.productos.ComboSucursal;
import com.franco.dev.domain.productos.Presentacion;
import com.franco.dev.graphql.productos.input.ComboInput;
import com.franco.dev.graphql.productos.input.ComboItemInput;
import com.franco.dev.repository.empresarial.SucursalRepository;
import com.franco.dev.repository.productos.ComboItemRepository;
import com.franco.dev.repository.productos.ComboRepository;
import com.franco.dev.repository.productos.ComboSucursalRepository;
import com.franco.dev.repository.productos.PresentacionRepository;
import com.franco.dev.service.CrudService;
import graphql.GraphQLException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Combos por codigo para el PDV. El central los administra y bajan a las filiales por replicacion;
 * la filial los lee con comboPorCodigo. Ver docs/manuales-implementacion/productos/PLAN-COMBOS.md
 */
@Service
public class ComboService extends CrudService<Combo, ComboRepository, Long> {

    private final ComboRepository repository;
    private final ComboItemRepository itemRepository;
    private final ComboSucursalRepository sucursalComboRepository;
    private final PresentacionRepository presentacionRepository;
    private final SucursalRepository sucursalRepository;

    public ComboService(ComboRepository repository, ComboItemRepository itemRepository,
                        ComboSucursalRepository sucursalComboRepository,
                        PresentacionRepository presentacionRepository, SucursalRepository sucursalRepository) {
        this.repository = repository;
        this.itemRepository = itemRepository;
        this.sucursalComboRepository = sucursalComboRepository;
        this.presentacionRepository = presentacionRepository;
        this.sucursalRepository = sucursalRepository;
    }

    @Override
    public ComboRepository getRepository() {
        return repository;
    }

    public Page<Combo> filtrar(String texto, Boolean activo, int page, int size) {
        String t = texto == null || texto.trim().isEmpty() ? null : texto.trim().toUpperCase();
        return repository.filtrar(t, activo, PageRequest.of(page, size));
    }

    public List<ComboItem> items(Long comboId) {
        return itemRepository.findByComboIdOrderById(comboId);
    }

    public List<Sucursal> sucursales(Long comboId) {
        return sucursalComboRepository.findByComboIdOrderById(comboId).stream()
                .map(ComboSucursal::getSucursal).collect(Collectors.toList());
    }

    @Transactional
    public Combo guardar(ComboInput input, Usuario usuario) {
        if (input == null) throw new GraphQLException("Faltan los datos del combo.");
        String codigo = input.getCodigo() == null ? "" : input.getCodigo().trim().toUpperCase();
        if (codigo.isEmpty()) throw new GraphQLException("El combo necesita un código.");
        // Solo digitos: el lector escribe como un teclado ingles y con la PC en espanol el guion llegaba
        // como apostrofo (ZZ-TICKET1 -> ZZ'TICKET1); los numeros salen iguales con cualquier teclado.
        if (!codigo.matches("[0-9]+"))
            throw new GraphQLException("El código solo puede tener números, sin espacios, letras ni guiones.");
        String descripcion = input.getDescripcion() == null ? "" : input.getDescripcion().trim().toUpperCase();
        if (descripcion.isEmpty()) throw new GraphQLException("El combo necesita una descripción.");
        if (repository.existeOtroConCodigo(codigo, input.getId()))
            throw new GraphQLException("Ya hay otro combo con el código " + codigo + ".");
        if (repository.existeCodigoDeProducto(codigo))
            throw new GraphQLException("El código " + codigo + " es de un producto: el PDV encontraría el producto y no el combo.");

        Double precio = input.getPrecio();
        if (precio != null && (precio <= 0 || precio % 1 != 0))
            throw new GraphQLException("El precio del combo va en guaraníes, sin decimales y mayor a 0 (o vacío para cobrar la suma).");

        Map<Long, Double> cantidades = validarItems(input.getItems());
        boolean todas = !Boolean.FALSE.equals(input.getTodasSucursales());
        Set<Long> sucursalIds = todas || input.getSucursalIds() == null ? Collections.emptySet()
                : input.getSucursalIds().stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (!todas && sucursalIds.isEmpty())
            throw new GraphQLException("Elegí al menos una sucursal, o marcá «Todas las sucursales».");

        Combo combo;
        if (input.getId() != null) {
            combo = repository.findById(input.getId())
                    .orElseThrow(() -> new GraphQLException("El combo " + input.getId() + " no existe."));
        } else {
            combo = new Combo();
            combo.setUsuario(usuario);
            combo.setCreadoEn(LocalDateTime.now());
        }
        combo.setCodigo(codigo);
        combo.setDescripcion(descripcion);
        combo.setPrecio(precio);
        combo.setActivo(!Boolean.FALSE.equals(input.getActivo()));
        combo.setTodasSucursales(todas);
        combo = repository.save(combo);

        guardarItems(combo, cantidades, usuario);
        guardarSucursales(combo, sucursalIds);
        return combo;
    }

    /** Rango de fechas mas largo que acepta ventas(): un año y un dia (el 29 de febrero). */
    static final int MAX_DIAS_VENTAS = 366;

    /**
     * Cuantos combos se vendieron por sucursal entre inicio y fin (fechas yyyy-MM-dd, las dos incluidas).
     * Cuenta combo_cantidad, que el PDV guarda al vender: no depende de la receta actual del combo.
     */
    @Transactional(readOnly = true)
    public List<ComboRepository.VentasPorSucursal> ventas(Long id, String inicio, String fin) {
        if (id == null || !repository.existsById(id)) throw new GraphQLException("El combo " + id + " no existe.");
        LocalDate desde, hasta;
        try {
            desde = LocalDate.parse(inicio);
            hasta = LocalDate.parse(fin);
        } catch (Exception e) {
            throw new GraphQLException("Las fechas van como año-mes-día (por ejemplo 2026-12-01).");
        }
        if (hasta.isBefore(desde)) throw new GraphQLException("La fecha final es anterior a la inicial.");
        if (ChronoUnit.DAYS.between(desde, hasta) >= MAX_DIAS_VENTAS)
            throw new GraphQLException("El rango puede ser de hasta un año.");
        return repository.ventasPorSucursal(id, desde.atStartOfDay(), hasta.plusDays(1).atStartOfDay());
    }

    @Transactional
    public Boolean borrar(Long id) {
        if (id == null || !repository.existsById(id)) throw new GraphQLException("El combo " + id + " no existe.");
        // La lista de ventas muestra el nombre del combo por su id: borrado, sus ventas quedarian sin nombre.
        if (repository.tieneVentas(id))
            throw new GraphQLException("El combo ya se vendió: desactivalo en vez de borrarlo.");
        // los items y las sucursales se van por ON DELETE CASCADE (y se replican como DELETE)
        repository.deleteById(id);
        return true;
    }

    /** presentacionId -> cantidad, validado. Cantidad entera salvo productos de balanza (el PDV redondea a 1). */
    private Map<Long, Double> validarItems(List<ComboItemInput> items) {
        if (items == null || items.isEmpty()) throw new GraphQLException("El combo necesita al menos un producto.");
        Map<Long, Double> cantidades = new LinkedHashMap<>();
        for (ComboItemInput it : items) {
            if (it == null || it.getPresentacionId() == null) throw new GraphQLException("Hay un producto sin presentación.");
            Presentacion p = presentacionRepository.findById(it.getPresentacionId())
                    .orElseThrow(() -> new GraphQLException("La presentación " + it.getPresentacionId() + " no existe."));
            String nombre = p.getProducto() != null ? p.getProducto().getDescripcion() : ("presentación " + p.getId());
            if (cantidades.containsKey(p.getId())) throw new GraphQLException(nombre + " está repetido en el combo.");
            Double cantidad = it.getCantidad();
            if (cantidad == null || cantidad <= 0) throw new GraphQLException("La cantidad de " + nombre + " tiene que ser mayor a 0.");
            boolean balanza = p.getProducto() != null && Boolean.TRUE.equals(p.getProducto().getBalanza());
            if (!balanza && cantidad % 1 != 0)
                throw new GraphQLException("La cantidad de " + nombre + " tiene que ser entera: no es un producto de balanza.");
            cantidades.put(p.getId(), cantidad);
        }
        return cantidades;
    }

    /**
     * Guarda por diferencia: borra primero lo que sobra, despues actualiza y agrega. Un reemplazo
     * completo choca con el UNIQUE (combo_id, presentacion_id): con IDENTITY el INSERT sale antes
     * que los DELETE pendientes.
     */
    private void guardarItems(Combo combo, Map<Long, Double> cantidades, Usuario usuario) {
        Map<Long, ComboItem> actuales = itemRepository.findByComboIdOrderById(combo.getId()).stream()
                .collect(Collectors.toMap(i -> i.getPresentacion().getId(), Function.identity(), (a, b) -> a, LinkedHashMap::new));
        List<ComboItem> sobran = actuales.values().stream()
                .filter(i -> !cantidades.containsKey(i.getPresentacion().getId())).collect(Collectors.toList());
        if (!sobran.isEmpty()) {
            itemRepository.deleteAll(sobran);
            itemRepository.flush();
        }
        for (Map.Entry<Long, Double> e : cantidades.entrySet()) {
            ComboItem item = actuales.get(e.getKey());
            if (item == null) {
                item = new ComboItem();
                item.setCombo(combo);
                item.setPresentacion(presentacionRepository.getById(e.getKey()));
                item.setUsuario(usuario);
                item.setCreadoEn(LocalDateTime.now());
            } else if (Objects.equals(item.getCantidad(), e.getValue())) {
                continue;
            }
            item.setCantidad(e.getValue());
            itemRepository.save(item);
        }
    }

    private void guardarSucursales(Combo combo, Set<Long> sucursalIds) {
        List<ComboSucursal> actuales = sucursalComboRepository.findByComboIdOrderById(combo.getId());
        List<ComboSucursal> sobran = actuales.stream()
                .filter(cs -> !sucursalIds.contains(cs.getSucursal().getId())).collect(Collectors.toList());
        if (!sobran.isEmpty()) {
            sucursalComboRepository.deleteAll(sobran);
            sucursalComboRepository.flush();
        }
        Set<Long> yaEstan = actuales.stream().map(cs -> cs.getSucursal().getId()).collect(Collectors.toSet());
        for (Long sucursalId : sucursalIds) {
            if (yaEstan.contains(sucursalId)) continue;
            Sucursal s = sucursalRepository.findById(sucursalId)
                    .orElseThrow(() -> new GraphQLException("La sucursal " + sucursalId + " no existe."));
            ComboSucursal cs = new ComboSucursal();
            cs.setCombo(combo);
            cs.setSucursal(s);
            sucursalComboRepository.save(cs);
        }
    }
}
