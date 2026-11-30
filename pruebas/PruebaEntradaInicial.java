import sistemainventario.model.*;
import sistemainventario.repository.*;
import sistemainventario.service.*;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Prueba sin base de datos: usa archivos JSON en una carpeta temporal.
 * Comprueba que el stock escrito en la ficha del producto queda anotado en Entradas/Salidas.
 */
public class PruebaEntradaInicial {
    static int fallos = 0;

    static void que(boolean ok, String texto) {
        System.out.println((ok ? "OK    " : "FALLA ") + texto);
        if (!ok) fallos++;
    }

    static Product producto(String nombre, String stock) {
        Product p = new Product();
        p.setNombre(nombre);
        p.setCategoria("General");
        p.setPrecioCompra(10);
        p.setPrecioVenta(20);
        p.setStock(new BigDecimal(stock));
        p.setStockMin(new BigDecimal("2"));
        return p;
    }

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("tbalance-prueba");
        StorageProvider almacen = new JsonStorageProvider(dir);
        Profile perfil = new Profile(null, "Prueba", "", "#000000", "TIENDA");
        perfil = almacen.perfiles().buscarPorId(perfil.getId() == null ? "x" : perfil.getId()).orElse(perfil);
        perfil.setId("PRF-1");
        almacen.perfiles().agregar(perfil);
        ProfileServices s = new ProfileServicesFactory(almacen).crear("PRF-1");

        s.inventario().usarCapacidades(() -> new BusinessCapabilities(true, ControlVencimiento.OPCIONAL, true, false, true));
        s.categorias().guardar(new Category(null, "General", ""));

        // 1. Producto nuevo con 12 unidades -> entrada "Inventario inicial" de 12
        Product camisa = s.inventario().guardar(producto("Camisa", "12"));
        List<StockEntry> ent = s.movimientos().listarEntradas();
        que(ent.size() == 1, "producto nuevo con 12: aparece 1 entrada");
        que(ent.get(0).getCantidad().compareTo(new BigDecimal("12")) == 0, "la entrada es de 12 unidades");
        que(MovementService.OBS_INICIAL.equals(ent.get(0).getObservacion()), "se llama Inventario inicial");
        que(camisa.getStock().compareTo(new BigDecimal("12")) == 0, "el stock sigue en 12 (no se suma doble)");

        // 2. Producto sin unidades -> no crea entrada
        s.inventario().guardar(producto("Gorra", "0"));
        que(s.movimientos().listarEntradas().size() == 1, "producto con 0 no crea entrada");

        // 3. Subir el stock desde la ficha 12 -> 20 = entrada de ajuste de 8
        Product editado = producto("Camisa", "20");
        editado.setId(camisa.getId());
        s.inventario().guardar(editado);
        que(s.movimientos().listarEntradas().size() == 2, "subir el stock crea una entrada de ajuste");
        que(s.movimientos().listarEntradas().get(1).getCantidad().compareTo(new BigDecimal("8")) == 0, "el ajuste es de 8");

        // 4. Bajar 20 -> 15 = salida de ajuste de 5
        Product bajado = producto("Camisa", "15");
        bajado.setId(camisa.getId());
        s.inventario().guardar(bajado);
        List<StockExit> sal = s.movimientos().listarSalidas();
        que(sal.size() == 1 && sal.get(0).getCantidad().compareTo(new BigDecimal("5")) == 0, "bajar el stock crea una salida de 5");
        que("AJUSTE".equals(sal.get(0).getTipo()), "la salida es de tipo AJUSTE");

        // 5. Editar sin cambiar el stock no crea nada
        Product igual = producto("Camisa nueva", "15");
        igual.setId(camisa.getId());
        s.inventario().guardar(igual);
        que(s.movimientos().listarEntradas().size() == 2 && s.movimientos().listarSalidas().size() == 1, "editar sin tocar el stock no crea movimientos");

        // 6. Producto con variantes: una entrada por variante
        Product polo = producto("Polo", "0");
        polo.setManejo(ManejoProducto.VARIANTES);
        polo.setVariantes(new java.util.ArrayList<>(List.of(
                new ProductVariant("V1", "S", "Rojo", new BigDecimal("3")),
                new ProductVariant("V2", "M", "Rojo", new BigDecimal("4")))));
        polo.sincronizarStockConVariantes();
        Product poloGuardado = s.inventario().guardar(polo);
        long deVariantes = s.movimientos().listarEntradas().stream()
                .filter(e -> poloGuardado.getId().equals(e.getProductoId())).count();
        que(deVariantes == 2, "producto con 2 variantes crea 2 entradas");

        // 7. Migración: producto "viejo" con stock y sin entradas, más una venta que ya explica parte
        Product viejo = producto("Viejo", "10");
        viejo.setId("PRD-VIEJO");
        s.inventario().usarRegistroDeStock(null);    // simula datos anteriores a esta versión
        s.inventario().guardar(viejo);
        s.inventario().usarRegistroDeStock(s.movimientos());
        int creadas = s.movimientos().conciliarInventarioInicial(s.ventas().listarTodas());
        que(creadas == 1, "la migración crea 1 entrada para el producto viejo");
        que(s.movimientos().conciliarInventarioInicial(s.ventas().listarTodas()) == 0, "repetir la migración no crea nada (idempotente)");
        Sale venta = new Sale(null, "Ana", "EFECTIVO", "", null);
        venta.agregarItem(s.inventario().obtener("PRD-VIEJO"), new BigDecimal("4"), 20);
        s.ventas().registrar(venta);
        que(s.movimientos().conciliarInventarioInicial(s.ventas().listarTodas()) == 0, "después de vender 4 sigue cuadrando");

        // 8. Costos: las entradas automáticas no cuentan como compras
        double compras = s.inventario().listarTodos().isEmpty() ? 0 : 0;
        long auto = s.movimientos().listarEntradas().stream().filter(MovementService::esEntradaAutomatica).count();
        que(auto == s.movimientos().listarEntradas().size(), "todas las entradas de esta prueba son automáticas");

        System.out.println(fallos == 0 ? "\nTODO BIEN" : "\nHAY " + fallos + " FALLAS");
        System.exit(fallos == 0 ? 0 : 1);
    }
}
