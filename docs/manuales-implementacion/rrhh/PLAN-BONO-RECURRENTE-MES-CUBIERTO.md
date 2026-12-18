# Plan — el job de bonos recurrentes no duplica un mes ya cubierto

Rama: `fix/rrhh-bono-recurrente-mes-cubierto` (central, desde `develop`).

## Problema

Bodega, diciembre de 2026: 10 funcionarios con dos bonos pendientes de diciembre del mismo tipo,
Gs. 4.204.000 de más. Todo salió de las correcciones de montos de noviembre del 01/12.

- 4 casos tienen dos reglas activas en paralelo. Ese día bodega corría 4.19.0, sin el #694, que hoy
  ya rechaza ese caso.
- 5 casos **no los cubre el #694**. El job de las 06:30 genera el bono de diciembre de la regla A.
  Después RRHH anula el bono de noviembre de A, y `anular()` apaga A (#647). Luego carga noviembre
  con «Recurrente», lo que crea la regla B: el #694 lo deja pasar porque A ya está apagada. Al día
  siguiente, `generarUno(B, diciembre)` no encuentra bono de B para diciembre y genera otro.

`generarUno` es idempotente solo por (regla, periodo). No mira si el funcionario ya tiene un bono de
ese tipo en ese mes por otra regla.

## Cambio (fase única)

- `BonoRepository`: `existsByFuncionarioIdAndTipoAndPeriodoAndAnuladoFalseAndBonoRecurrenteIdIsNotNull`.
- `BonoRecurrenteService.generarUno`: después del chequeo por regla, no se genera si el funcionario
  ya tiene ese mes un bono recurrente sin anular del mismo tipo, venga de la regla que venga.
- Solo se cuentan los bonos **recurrentes** (con `bono_recurrente_id`). Un bono suelto del mismo tipo
  puede ser un extra legítimo del mes y no debe frenar la plantilla.
- Sin migración, sin cambio de GraphQL y sin tocar el desktop.

## Tests

En `BonoRecurrenteServiceTest`:
- no genera si otra regla ya cubrió el mes con el mismo tipo (el caso de bodega);
- sí genera si el bono de la otra regla está anulado (el stub devuelve false: la consulta ya filtra);
- el chequeo se hace por funcionario, tipo y periodo de la plantilla (verify de argumentos);
- revertir el fix y ver que el test del caso de bodega falla.

## Datos nuevos

Ninguno: ni columna ni clave nueva.

## Rollback

Revertir el commit. No hay estado nuevo; el job vuelve a la idempotencia por regla.

## Auditoría del plan (paso 5)

- **Eje A (contrato).** Riesgo: un bono con `periodo` NULL no cuenta. La columna nace en V220.1 sin
  backfill. Aceptado: el job siempre setea `periodo`, y los 18 bonos de diciembre de bodega lo tienen.
  Otro riesgo: `anulado` NULL no matchea `AnuladoFalse`, pero `BonoService.save` lo fuerza a false.
  `generarUno` sigue teniendo un solo llamador (el scheduler); la liquidación y el desktop no cambian.
- **Eje B (estado).** Riesgo: hay carrera entre el job y una carga manual con otra regla en el mismo
  milisegundo, y el índice es por regla. Aceptado: cerrarla pide un índice único nuevo (migración),
  fuera de este fix.
- **Comportamiento esperado.** Si la regla vieja ya generó el mes con el monto viejo, la nueva no
  genera otro: ese mes se corrige editando el monto del bono pendiente (sin Recurrente). Desde el mes
  siguiente genera la nueva. Si se anula el bono de la vieja, la nueva lo genera al día siguiente.
- **Rollback del JAR** después de limpiar producción reabre el hueco en la corrida siguiente.

## Verificación (18/12)

- Tests: `BonoRecurrenteServiceTest` 11/11. Revirtiendo el fix fallan los 2 tests nuevos.
- Runtime local: central del worktree en el 8084, base local `bodega` y `rrhh.bono.recurrente.cron`
  cada minuto. El contexto arrancó, lo que valida la consulta derivada. Escenario de bodega:
  - Mauro (415) tiene la regla A apagada con bono de diciembre vivo y la regla B activa: B no generó.
  - Regla de control (507) sin bono del mes: generó.
  - Al anular el bono de diciembre de A, B generó el suyo en la corrida siguiente.
  - Las corridas sin cambios no generaron nada.
  - Datos de prueba borrados y regla 3 restaurada.
- Paso 8: Fijo 1 N/A (no toca resolvers), Fijo 2 N/A (sin migración; `rrhh` es central-only),
  Fijo 3 N/A (sin cambio de `.graphqls`). Condicionales A y B N/A (ni release ni replicación).

## Qué queda sin verificar

- Datos de producción: los limpia aparte `dev-frc/notas-bonos-duplicados-2026-12-18/limpieza.sql`,
  no este PR.
