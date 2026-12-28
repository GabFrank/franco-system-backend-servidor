# Plan: editar la cabecera de una nota de recepcion no debe borrar `valor`

## Problema
`NotaRecepcionGraphQL.saveNotaRecepcion` arma una entidad nueva desde `NotaRecepcionInput` y la guarda con merge.
El input no tiene `valor`, asi que toda edicion de cabecera (numero, fecha, timbrado...) deja
`operaciones.nota_recepcion.valor` en NULL. Visto en bodega el 28/12/2026: nota 5936 (pedido 3546) tenia 1.970.015
y quedo en NULL al corregir el numero. Es la misma causa que #439 (`creadoEn`, `esNotaRechazo`).

## Cambio (una sola fase, solo central)
En el bloque que ya conserva campos de la nota guardada: buscar la nota siempre que venga `id` y copiar su `valor`.
El input no puede traerlo, por eso no hay condicion. Los items no cambian al editar la cabecera, asi que el valor
guardado sigue siendo correcto; si viene `assignAllItems`, `actualizarValorNota` lo recalcula despues.

## Datos
| Campo | Escribe | Lee |
|---|---|---|
| `nota_recepcion.valor` (existente) | `NotaRecepcionService.actualizarValorNota`; ahora `saveNotaRecepcion` lo conserva | `ComprasMobileService` (valor y total facturado en compras movil, factura repetida). El schema expone `valorTotal`, que se calcula desde los items |

Sin migracion, sin cambios de schema GraphQL ni de clientes. Filial, desktop, mobile y PWA: N/A, no cambian.

## Tests
En `NotaRecepcionGraphQLSaveTest`: editar con todos los campos del input (`creadoEn` y `esNotaRechazo` incluidos, el
caso que antes ni siquiera buscaba la nota guardada) conserva `valor`. Falla sin el arreglo.

## Runtime
Central local: editar el numero de una nota con valor desde el desktop y comprobar en la base que `valor` no cambia.
Hecho el 28/12/2026 con la nota 28 local: dos ediciones del numero, `valor` siguio en 19,5.

## Fuera de alcance
- Corregir las notas que ya quedaron en NULL (3 en bodega desde noviembre): se completan al tocar un item.
- Mostrar el total neto de las notas en el encabezado del pedido.

- `RecepcionMercaderiaItemGraphQL` no llama a `actualizarValorNota`: un rechazo cargado ahi podria no descontarse de
  `valor`. Preexistente, visto por lectura, sin reproducir.

## Auditoria (paso 5)
- Contrato: ningun llamador depende de `valor` NULL. Se corrigio arriba quien lo lee.
- Reversibilidad: si un item se recalcula entre la lectura y el guardado de la cabecera, queda el valor anterior
  (hoy queda NULL). Ventana de milisegundos, se acepta.

## Rollback
Volver al jar anterior. No hay cambios de datos ni de esquema.
