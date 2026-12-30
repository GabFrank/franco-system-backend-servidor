# Plan: segundo finiquito de un funcionario reincorporado

Estado: aprobado por Franco (2026-12-30); la antigüedad arranca de cero al reingresar. Piezas: central + desktop. Sin migraciones; un campo nuevo y aditivo en el preview.

## Problema

Un funcionario renuncia, cobra su finiquito, se reincorpora y vuelve a renunciar. Al pedir «Liquidación final»
se abre el finiquito viejo, ya PAGADO, y la pantalla no ofrece generar otro.

Caso real (bodega): funcionario 502. Finiquito #42 PAGADO (egreso 14/11, pago 23/11), reingreso 14/12.
No hay un segundo finiquito: nunca se pudo generar desde la pantalla.

## Causa

- Desktop: `legajo-funcionario.component.ts` (`onLiquidacionFinal`) y `list-liquidacion.component.ts`
  (`abrirFiniquito`) toman como vigente cualquier finiquito que no esté ANULADO, sin mirar si es de un período
  laboral anterior. El tab (`liquidacion-final-dialog`) hace lo mismo y en PAGADA no tiene «Regenerar».
- Central: `generarBorrador` sí crearía uno nuevo (solo reusa un BORRADOR), pero calcula mal para un reincorporado:
  1. `calcularAguinaldoProporcional` suma lo percibido en todo el año y no descuenta el aguinaldo que ya pagó el
     finiquito anterior: se pagaría dos veces.
  2. `diasTrabajadosMes = egreso.getDayOfMonth()`: ingreso 14/12 y egreso 24/12 da 24 días en vez de 11. Le pasa
     también a cualquiera que ingresa y egresa en el mismo mes.
  3. `calcularDiasVacacionesNoGozadas` vuelve a sumar los períodos de vacaciones que pagó el finiquito anterior.
  4. Al pagar, `fechaEgreso` solo se escribe si es null, y la reincorporación no la limpia: queda la vieja.
  5. `previewDefaults` y `generarBorrador` sin fecha usan esa `fechaEgreso` vieja.
  6. `revertirEgreso` se bloquea por el finiquito PAGADO del período anterior y pide anularlo.
  7. Las penalizaciones se buscan desde el día 1 del mes: si reingresa en el mismo mes, se descuentan de nuevo.
  8. `VacacionService.devengar` busca por (funcionario, año de servicio): con el ingreso nuevo vuelve al año 1 y
     devuelve la fila vieja, ya pagada, en vez de generar la del período nuevo.
- Reincorporar no limpia `fechaEgreso`. Además de lo anterior, `BonoRecurrenteService` deja de generar el bono
  recurrente de esa persona sin avisar, y el dashboard no la cuenta en legajos incompletos.

## Regla

**Corte** = la mayor `fechaEgreso` de los otros finiquitos APROBADA o PAGADA del funcionario. Null si no hay; en ese caso
nada cambia, salvo los días del mes para quien ingresa y egresa en el mismo mes.

Con corte, la fecha de ingreso usada tiene que ser posterior a él. Si no, el central rechaza al generar: «Ya tiene un
finiquito hasta el dd/mm/aaaa: actualizá la fecha de ingreso en el legajo». Así el período empieza siempre en
`fechaIngreso`, y antigüedad, indemnización y preaviso salen bien sin tocarlos. Los tres reincorporados que hay en bodega ya
tienen la fecha de ingreso actualizada.

## Fases

### Fase 1 (central): cálculo del período vigente

- `LiquidacionFinalService`:
  - control de la regla en `generarBorrador` y en `previewDefaults`;
  - aguinaldo proporcional: meses (año y mes) posteriores al corte; el mes del corte cuenta solo si
    reingresó ese mismo mes. El fallback por sueldo ya cuenta desde el ingreso. El aguinaldo anual ya pagado se resta solo si
    se pagó después del corte;
  - vacaciones: con corte, solo filas cuyo año de servicio empieza en el ingreso o después (`fechaCorte` menos un año;
    `fechaCorte` es el FIN del año de servicio); `fechaCorte` null no entra;
  - días del mes y penalizaciones desde el ingreso si es el mismo mes;
  - al pagar (`pagar` y `sincronizarDesdeSolicitudPago`): si el finiquito es de un período anterior al ingreso actual, no
    inactiva al funcionario ni toca su egreso. Si es del vigente, escribe `fechaEgreso` aunque haya una vieja.
- `BaseRemunerativaService.percibidoAnual`: recibe el rango de meses. Único llamador: el finiquito.
- `VacacionService.devengar`: ignora las filas de un período anterior.
- `FuncionarioService.save`: un funcionario activo queda sin `fechaEgreso` ni `motivoEgreso`. Los ya reincorporados se
  corrigen solos en el próximo guardado del legajo.
- `FuncionarioRrhhService.revertirEgreso`: no bloquea por un finiquito con egreso anterior a `fechaIngreso`.
- `LiquidacionFinalPreview.fechaFiniquitoAnterior: String` (clase + `.graphqls`).

Tests que tienen que fallar con el código viejo: aguinaldo sin repetir; reingreso en el mismo mes (días, penalizaciones,
aguinaldo); reingreso en otro año; vacaciones con una fila creada por `devengar`; `devengar` tras reingresar; rechazo por
fecha de ingreso vieja y por egreso anterior posterior al reingreso; finiquito anterior APROBADA que se paga después del
reingreso; `fechaEgreso` escrita en los dos caminos de pago; `save` limpia el egreso; revertir el segundo egreso.
Tests de regresión: ANULADA no corta; sin finiquito previo todo igual; aguinaldo anual pagado en diciembre.

### Fase 2 (desktop): ver el anterior y generar el nuevo

- Tab del finiquito, con uno PAGADO: botón «Nuevo finiquito» (con `puedeLiquidar`), que abre el diálogo vacío. La
  pantalla no decide si corresponde: lo decide el central con su mensaje.
- Diálogo: muestra `fechaFiniquitoAnterior` («Ya cobró un finiquito hasta el …; este cuenta desde el …»).
- Con más de un finiquito no anulado, un selector para ver los anteriores y reimprimir su recibo. Recargar conserva el elegido.
- Los dos accesos (legajo y lista) siguen abriendo el tab: el arreglo queda en un solo lugar.

## Orden y compatibilidad

Central primero en cada canal. Desktop nuevo con central viejo: la query del preview falla y «Generar» queda deshabilitado,
así que no se puede pagar de más. Central nuevo con desktop viejo: sigue como hoy, sin el botón.
Rollback del central: vuelve el cálculo viejo, sin datos que deshacer. PWA y mobile no consultan finiquitos.

## Datos nuevos

| Dato | Escribe | Lee |
|---|---|---|
| `LiquidacionFinalPreview.fechaFiniquitoAnterior` (no se persiste) | `LiquidacionFinalService.previewDefaults` | `liquidacion-final-generar-dialog` |

## Pruebas de runtime

Base local, por pantalla: finiquito pagado, reincorporar (activo + fecha de ingreso nueva), generar el segundo desde el
legajo y desde la lista, aprobar y pagar por caja mayor y por tesorería, reimprimir el primero. Rechazo sin actualizar la
fecha de ingreso. Más el caso normal, sin finiquito previo, y uno en BORRADOR con «Regenerar».

## Auditoría del plan (2026-12-30)

Dos auditores (contrato, estado). Los dos pidieron revisar la primera versión. Aplicado: filtro de vacaciones, `devengar`,
finiquito que vuelve a APROBADA, penalizaciones, comparación por año y mes, fecha de ingreso sin actualizar, limpieza de
`fechaEgreso`, protección contra central viejo, lista de tests.

## Ajustes tras la prueba y la auditoría del diff (2026-12-30)

- Egreso anterior al ingreso: se rechaza en el preview y al generar, haya o no finiquito previo.
- Un finiquito APROBADA no vuelve a borrador si el funcionario ya tiene otro BORRADOR: «Regenerar» pisaría el del otro período.
- Vacaciones del período: se comparan contra el corte y no contra el ingreso, así corregir la fecha de reingreso no pierde días.
- Recibo del finiquito anterior: la entrada sale de la antigüedad guardada, no del ingreso nuevo del legajo.
- Desktop: ítems releídos al generar, selector también con el anulado a la vista, «Regenerar» ya no corre el egreso un día,
  y las fechas tipeadas dd/mm/aaaa se leen bien en el legajo y en el diálogo.

## Fuera de alcance

- Salario promedio: sigue promediando los últimos 6 meses liquidados aunque crucen períodos. Es editable en el diálogo.
- Rehacer un finiquito anulado cuando ya hay otro posterior: el central lo rechaza; hay que anular el posterior primero.
- Mensual del mes de egreso ya pagada + «Salario del mes» del finiquito: se duplica, igual que hoy; se saca en el diálogo.
- `revertirEgreso` puede tomar la foto de crédito de un egreso anterior si la última baja fue por pago del finiquito.
- La asistencia de quien egresó con el botón «Egresar» y se reincorporó (lee `funcionario_egreso_historico`).
- Aguinaldo anual de un reincorporado sin fecha de ingreso nueva: cuenta el año entero.
- Corregir datos de producción.
- Recibo del finiquito anterior: «Salario» y «Jornal diario» salen del sueldo actual del legajo.
