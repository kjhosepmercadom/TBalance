# Varios productos en una venta y entrada automática del stock (v3.10.0)

Dos mejoras para que el programa se comporte como la gente espera en el mostrador.

## 1. Varios productos en la misma cuenta
En **Nueva venta**, después de elegir producto, cantidad y precio, se pulsa **+ Agregar a la cuenta**. El producto pasa a la lista **En esta cuenta**, los campos quedan libres y se puede agregar otro. En la lista se puede cambiar la cantidad o quitar una línea. El **Total a cobrar** suma todo lo que hay en la cuenta.

- Si se escribe un producto y no se pulsa Agregar, entra solo al pulsar **Registrar venta**.
- Si se agrega dos veces el mismo producto (y la misma talla o color), las cantidades se juntan.
- Antes de agregar se revisa el stock, contando lo que ya está en la cuenta.
- Es **una sola venta** con un solo método de pago, un solo cliente y un solo comprobante.

## 2. Lo que se escribe en el stock queda en Entradas
Antes, al crear un producto con 12 unidades, el inventario las mostraba pero la sección **Entradas** quedaba vacía. Ahora:

| Qué se hace | Qué queda anotado |
|---|---|
| Crear un producto con unidades (también desde Excel, pegando la lista o en la alta ágil) | Una entrada **Inventario inicial** (una por talla o color si el producto tiene variantes) |
| Subir el stock desde la ficha del producto | Una entrada **Ajuste desde la ficha del producto** por la diferencia |
| Bajar el stock desde la ficha | Una salida de tipo **AJUSTE** por la diferencia |
| Editar el producto sin tocar el stock | Nada |

El stock **no se suma dos veces**: la entrada solo deja constancia de unidades que el producto ya tiene.

### Productos creados antes de esta versión
Al abrir el negocio, TBalance compara cada producto con lo que explican sus entradas, salidas y ventas. Si sobran unidades, anota **una sola vez** una entrada **Inventario inicial (migración)** por la diferencia. Si ya cuadra, no hace nada, así que se puede abrir cuantas veces se quiera. Si un producto tiene *menos* unidades de las que explican sus movimientos, no se inventa nada.

### Costos
Estas entradas automáticas **no cuentan como compras** en el módulo de costos (no traen precio de compra ni son una compra real).

## Por dentro (para la sustentación)
- `EntityService.guardar` sigue siendo el método plantilla; se le agregaron dos pasos opcionales, `despuesDeAgregar` y `despuesDeActualizar`, que por defecto no hacen nada (OCP: ninguna otra entidad cambia).
- `InventoryService` los usa para avisar a un `RegistroDeStock` (interfaz pequeña, **bajo acoplamiento**: no conoce a `MovementService`).
- `MovementService` implementa esa interfaz y escribe los movimientos **sin volver a tocar el stock** (`conciliarInventarioInicial` hace la migración).
- `ProfileServicesFactory.armar` conecta las piezas y ejecuta la conciliación al abrir el negocio.
- La venta con varias líneas no necesitó cambios en Java: `Sale` y `SaleService` ya aceptaban varios `SaleItem`; el cambio está en la pantalla (`SistemaInventario.html`).
- Pruebas: `pruebas/PruebaEntradaInicial.java` (usa archivos JSON, sin base de datos).
  ```
  javac -d out -cp gson.jar -sourcepath src/main/java pruebas/PruebaEntradaInicial.java
  java -cp out:gson.jar PruebaEntradaInicial
  ```
