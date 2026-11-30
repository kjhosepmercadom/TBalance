package sistemainventario.service;

import sistemainventario.manejo.InventoryHandling;
import sistemainventario.manejo.InventoryHandlingFactory;
import sistemainventario.manejo.StockLine;
import sistemainventario.exception.ValidationException;
import sistemainventario.model.ProductVariant;
import sistemainventario.model.Sale;
import sistemainventario.model.SaleItem;
import sistemainventario.model.StockEntry;
import sistemainventario.model.InventoryMovement;
import sistemainventario.model.Product;
import sistemainventario.model.StockExit;
import sistemainventario.repository.Repository;
import sistemainventario.util.DateUtil;
import sistemainventario.util.IdGenerator;
import sistemainventario.util.QuantityUtil;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Registro de entradas y salidas de inventario.
 *
 * <p><b>Bajo acoplamiento:</b> en P2 esta clase creaba sus propios
 * repositorios con {@code new StockEntryRepository(dir)}, duplicando las cachés
 * que ya existían en {@code AppContext}. Ahora los recibe por constructor
 * (inyección de dependencias) como interfaces {@link Repository}.</p>
 *
 * <p><b>Polimorfismo:</b> {@link #registrar} trabaja con
 * {@link InventoryMovement}; cada subclase decide si suma o resta stock.</p>
 */
public class MovementService implements InventoryService.RegistroDeStock {

    /** Observación de la entrada que se crea sola al registrar un producto con unidades. */
    public static final String OBS_INICIAL = "Inventario inicial";
    /** Observación de la entrada que completa el historial de productos creados antes de esta versión. */
    public static final String OBS_MIGRACION = "Inventario inicial (migración)";
    /** Observación de la entrada que se crea sola al subir el stock desde la ficha del producto. */
    public static final String OBS_AJUSTE = "Ajuste desde la ficha del producto";
    /** Tipo y motivo de la salida que se crea sola al bajar el stock desde la ficha. */
    public static final String TIPO_AJUSTE = "AJUSTE";


    private final InventoryService inventario;
    private final Repository<StockEntry> entradas;
    private final Repository<StockExit> salidas;

    public MovementService(InventoryService inventario,
                             Repository<StockEntry> entradas,
                             Repository<StockExit> salidas) {
        this.inventario = Objects.requireNonNull(inventario);
        this.entradas = Objects.requireNonNull(entradas);
        this.salidas = Objects.requireNonNull(salidas);
    }

    /** @return entradas vigentes (sin las anuladas) */
    public List<StockEntry> listarEntradas() {
        return entradas.filtrar(e -> !e.isAnulada());
    }

    /** @return salidas vigentes (sin las anuladas) */
    public List<StockExit> listarSalidas() {
        return salidas.filtrar(s -> !s.isAnulada());
    }

    /** @return entradas anuladas */
    public List<StockEntry> listarEntradasAnuladas() {
        return entradas.filtrar(StockEntry::isAnulada);
    }

    /** @return salidas anuladas */
    public List<StockExit> listarSalidasAnuladas() {
        return salidas.filtrar(StockExit::isAnulada);
    }

    /**
     * Anula una entrada y quita del stock las unidades que había sumado.
     *
     * @param id     ID de la entrada
     * @param motivo por qué se anula
     * @return la entrada anulada
     * @throws ValidationException si ya se vendieron o sacaron esas unidades (el stock quedaría negativo)
     */
    public StockEntry anularEntrada(String id, String motivo) {
        return anularEntrada(id, motivo, null);
    }

    /**
     * Igual que la anulación sin nombre, dejando anotado quién anuló.
     *
     * @param id     ID
     * @param motivo por qué se anula
     * @param quien  nombre de quien anula (puede ser {@code null})
     * @return el movimiento anulado
     */
    public StockEntry anularEntrada(String id, String motivo, String quien) {
        StockEntry entrada = entradas.buscarPorId(id).orElseThrow(() -> new ValidationException("Entrada no encontrada"));
        Product producto = inventario.obtener(entrada.getProductoId());
        if (!entrada.isAnulada() && producto.getStock().compareTo(entrada.getCantidad()) < 0) {
            throw new ValidationException("No se puede anular: ya salieron unidades de esa entrada (stock actual "
                    + QuantityUtil.texto(producto.getStock()) + ", la entrada sumó "
                    + QuantityUtil.texto(entrada.getCantidad()) + ")");
        }
        entrada.anular(DateUtil.ahora(), motivo);
        entrada.setAnuladaPor(quien);
        InventoryHandling estrategia = InventoryHandlingFactory.para(producto);
        estrategia.descontar(producto, estrategia.reservar(producto, entrada.getVarianteId(), entrada.getCantidad()));
        inventario.registrarCambioDeStock(producto);
        entradas.actualizar(entrada);
        return entrada;
    }

    /**
     * Anula una salida y devuelve al stock las unidades que había quitado.
     *
     * @param id     ID de la salida
     * @param motivo por qué se anula
     * @return la salida anulada
     */
    public StockExit anularSalida(String id, String motivo) {
        return anularSalida(id, motivo, null);
    }

    /**
     * Igual que la anulación sin nombre, dejando anotado quién anuló.
     *
     * @param id     ID
     * @param motivo por qué se anula
     * @param quien  nombre de quien anula (puede ser {@code null})
     * @return el movimiento anulado
     */
    public StockExit anularSalida(String id, String motivo, String quien) {
        StockExit salida = salidas.buscarPorId(id).orElseThrow(() -> new ValidationException("Salida no encontrada"));
        salida.anular(DateUtil.ahora(), motivo);
        salida.setAnuladaPor(quien);
        Product producto = inventario.obtener(salida.getProductoId());
        InventoryHandlingFactory.para(producto).reponer(producto,
                StockLine.de(producto.getId(), salida.getVarianteId(), salida.getCantidad()));
        inventario.registrarCambioDeStock(producto);
        salidas.actualizar(salida);
        return salida;
    }

    /**
     * @param entrada datos de la entrada
     * @return la entrada registrada
     * @throws ValidationException si el producto no existe o la cantidad no es válida
     */
    public StockEntry registrarEntrada(StockEntry entrada) {
        return registrar(entrada, entradas);
    }

    /**
     * @param salida datos de la salida
     * @return la salida registrada
     * @throws ValidationException si el stock es insuficiente o los datos no son válidos
     */
    public StockExit registrarSalida(StockExit salida) {
        return registrar(salida, salidas);
    }

    /**
     * Algoritmo común para cualquier movimiento: validar, aplicar al
     * producto, persistir el producto y guardar el movimiento.
     */
    private <M extends InventoryMovement> M registrar(M movimiento, Repository<M> repositorio) {
        if (movimiento == null) {
            throw new ValidationException("No se recibieron datos del movimiento");
        }
        inventario.refrescar();
        movimiento.validar();
        Product producto = inventario.obtenerHabilitado(movimiento.getProductoId());
        movimiento.aplicarA(producto);
        inventario.registrarCambioDeStock(producto);
        movimiento.registrar(IdGenerator.conPrefijo(movimiento.getPrefijoId()), DateUtil.ahora());
        repositorio.agregar(movimiento);
        return movimiento;
    }

    /**
     * @param entrada una entrada vigente
     * @return {@code true} si la creó TBalance sola (inventario inicial o ajuste de la ficha): no es una compra
     */
    public static boolean esEntradaAutomatica(StockEntry entrada) {
        String obs = entrada.getObservacion();
        return obs != null && (obs.equals(OBS_INICIAL) || obs.equals(OBS_MIGRACION) || obs.equals(OBS_AJUSTE));
    }

    @Override
    public void productoCreado(Product nuevo) {
        for (Map.Entry<String, BigDecimal> par : stockPorLinea(nuevo).entrySet()) {
            anotarEntrada(nuevo.getId(), par.getKey(), par.getValue(), OBS_INICIAL);
        }
    }

    @Override
    public void stockCorregido(Product anterior, Product nuevo) {
        Map<String, BigDecimal> antes = stockPorLinea(anterior);
        Map<String, BigDecimal> despues = stockPorLinea(nuevo);
        Map<String, BigDecimal> todas = new HashMap<>(antes);
        despues.forEach((k, v) -> todas.putIfAbsent(k, BigDecimal.ZERO));
        for (String linea : todas.keySet()) {
            BigDecimal diferencia = despues.getOrDefault(linea, BigDecimal.ZERO)
                    .subtract(antes.getOrDefault(linea, BigDecimal.ZERO));
            if (diferencia.signum() > 0) {
                anotarEntrada(nuevo.getId(), linea, diferencia, OBS_AJUSTE);
            } else if (diferencia.signum() < 0) {
                anotarSalida(nuevo.getId(), linea, diferencia.negate());
            }
        }
    }

    /**
     * Completa el historial de los productos creados antes de que TBalance anotara el inventario
     * inicial: si un producto tiene más unidades de las que explican sus entradas, sus salidas y sus
     * ventas, la diferencia se anota una sola vez como "Inventario inicial (migración)". Si ya cuadra,
     * no hace nada, así que se puede llamar cada vez que se abre el negocio.
     *
     * @param ventas las ventas del negocio (cuentan como unidades que salieron)
     * @return cuántas entradas de migración se crearon
     */
    public int conciliarInventarioInicial(List<Sale> ventas) {
        Map<String, BigDecimal> explicado = new HashMap<>();
        for (StockEntry e : listarEntradas()) {
            explicado.merge(clave(e.getProductoId(), e.getVarianteId()), e.getCantidad(), BigDecimal::add);
        }
        for (StockExit s : listarSalidas()) {
            explicado.merge(clave(s.getProductoId(), s.getVarianteId()), s.getCantidad().negate(), BigDecimal::add);
        }
        for (Sale venta : ventas) {
            if (venta.isAnulada()) {
                continue;
            }
            for (SaleItem item : venta.getItems()) {
                explicado.merge(clave(item.getProductoId(), item.getVarianteId()), item.getCantidad().negate(), BigDecimal::add);
            }
        }
        int creadas = 0;
        for (Product producto : inventario.listarTodos()) {
            for (Map.Entry<String, BigDecimal> par : stockPorLinea(producto).entrySet()) {
                BigDecimal falta = par.getValue().subtract(
                        explicado.getOrDefault(clave(producto.getId(), par.getKey()), BigDecimal.ZERO));
                if (falta.signum() > 0) {
                    anotarEntrada(producto.getId(), par.getKey(), falta, OBS_MIGRACION);
                    creadas++;
                }
            }
        }
        return creadas;
    }

    /** Stock por línea: la clave es el ID de la variante, o "" si el producto es simple. */
    private static Map<String, BigDecimal> stockPorLinea(Product producto) {
        Map<String, BigDecimal> lineas = new HashMap<>();
        if (producto.tieneVariantes()) {
            for (ProductVariant v : producto.variantesActivas()) {
                if (v.getStock() != null && v.getStock().signum() > 0) {
                    lineas.put(v.getId(), v.getStock());
                }
            }
        } else if (producto.getStock() != null && producto.getStock().signum() > 0) {
            lineas.put("", producto.getStock());
        }
        return lineas;
    }

    private static String clave(String productoId, String varianteId) {
        return productoId + "|" + (varianteId == null ? "" : varianteId);
    }

    /** Anota la entrada sin tocar el stock: el producto ya quedó con esas unidades al guardarse. */
    private void anotarEntrada(String productoId, String linea, BigDecimal cantidad, String observacion) {
        StockEntry entrada = new StockEntry(null, productoId, null, cantidad, 0, null, observacion);
        entrada.setVarianteId(linea.isEmpty() ? null : linea);
        entrada.registrar(IdGenerator.conPrefijo(entrada.getPrefijoId()), DateUtil.ahora());
        entradas.agregar(entrada);
    }

    private void anotarSalida(String productoId, String linea, BigDecimal cantidad) {
        StockExit salida = new StockExit(null, productoId, cantidad, OBS_AJUSTE, null, TIPO_AJUSTE);
        salida.setVarianteId(linea.isEmpty() ? null : linea);
        salida.registrar(IdGenerator.conPrefijo(salida.getPrefijoId()), DateUtil.ahora());
        salidas.agregar(salida);
    }
}
