# Plan — la app pide la entrada ya marcada cuando se cambia de sucursal

Pieza: solo **central**. Rama `fix/marcacion-jornada-relevante-entre-sucursales`, desde `develop`.

## Problema

`JornadaMarcacionRules.seleccionarJornadaRelevante` elige entre las jornadas abiertas la de **id mas
alto**. El id de `administrativo.jornada` se numera por sucursal (PK `id, sucursal_id`), asi que
entre sucursales no dice cual es la mas nueva.

Caso real (bodega, 31/12/2026):

| Jornada | Sucursal | Fecha | Estado |
|---|---|---|---|
| 4337 | 13 | 30/12 | abierta, turno DIA, sin salida |
| 37 | 14 | 31/12 | abierta, entrada 08:19 |

Gana la 4337, que por ser de DIA ya vencio: el estado sale `ENTRADA`, el central rechaza esa entrada
(«Ya registro entrada en la jornada del dia») y la app no ofrece ni el almuerzo ni la salida. En
diciembre hubo otros 4 dias con el mismo cruce, los 4 con la jornada sin salida.

## Fase 1 (unica)

- En `JornadaMarcacionRules`, un comparador unico: `fecha`, hora de la marcacion de entrada (sin
  entrada, primero) y recien despues `id`. Lo usan las dos ramas de `seleccionarJornadaRelevante`
  (abiertas y cerradas).
- Una jornada cuenta como abierta solo si sigue activa (`esJornadaActiva`): la de DIA de ayer sin
  salida ya vencio y no le gana a la de hoy, ni abierta ni cerrada.
- La preferencia por las nocturnas abiertas no cambia.
- Tests nuevos (`JornadaRelevanteEntreSucursalesTest`). Todos menos el 4, que es de no regresion, deben
  fallar con el codigo viejo:
  1. ayer abierta con id alto en una sucursal y hoy abierta con id bajo en otra: ofrece la salida;
  2. dos cerradas el mismo dia en distinta sucursal: la relevante es la de entrada mas tarde;
  3. ayer abierta y vencida, hoy ya cerrada en otra: la relevante es la de hoy;
  4. nocturna de ayer abierta y otra de hoy: sigue ganando la nocturna;
  5. jornadas sin marcacion de entrada: no rompe;
  6. dos nocturnas abiertas de distinto dia: gana la mas nueva, la misma que cierra la salida.

## Lo que no cambia

- Sin migracion, sin campos nuevos, sin cambio de schema GraphQL ni de clientes. Tabla de datos
  nuevos: N/A.
- Las jornadas de DIA sin salida siguen quedando INCOMPLETO: cerrarlas es decision de RRHH.
- Los `ORDER BY j.id` de `JornadaRepository` tampoco ordenan bien entre sucursales dentro de un mismo
  dia, pero solo importa con dos jornadas abiertas ese dia, y `validarEntrada` impide la segunda.
  Quedan como estan.
- `MarcacionService.marcacionVinculadaAJornada` compara marcaciones por id sin la sucursal
  (preexistente). Queda fuera.

## Despliegue y rollback

Solo el central, con el Deploy manual. Rollback: volver al jar anterior, sin estado que revertir.

## Sin verificar

Que los 4 casos anteriores de diciembre sean este mismo error: encajan los datos, no se miraron logs.

## Auditoria del plan

Dos auditores (propagacion; reversibilidad y estado), ninguno bloquea. Se tomaron: el filtro de
jornadas vencidas, el caso sin entrada y la correccion de la frase sobre los `ORDER BY`.
