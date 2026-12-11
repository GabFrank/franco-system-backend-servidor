# Plan #764 — Compras a crédito del convenio en una sola fila

Rama `feature/rrhh-liquidacion-compras-credito-agrupadas` en **central** y **desktop**. Filial, mobile y PWA:
N/A (el schema `rrhh` es central-only y la PWA baja el recibo PDF que arma el central).

## Problema

Cada cuota de convenio (`CREDITO_CONVENIO_CUOTA`) es una fila de la liquidación (`CUOTA CREDITO - venta #602`, …).
Con muchas compras la lista es tan larga que los administrativos borran esas filas, cargan a mano
«COMPRAS EN LA BODEGA» con el total y después cobran cada venta desde la lista de clientes. Así no usan el cierre
automático de la liquidación (que salda cada cuota al pagar) y hacen el trabajo tres veces.

## Decisión de diseño

**Se agrupa al mostrar; en la base sigue habiendo una fila por cuota.** El `referenciaId` de cada ítem es lo que
usan el cobro parcial (`sumCobradoPorCuota`), `aplicarEfectosCruzados` → `reconciliarPorCuota` al pagar/anular y
`rearmarConvenio`. Guardar una sola fila rompería las tres.

Decisiones para los puntos abiertos de la issue (aprobadas por Franco el 11/12/2026):

| Punto | Decisión |
|---|---|
| Texto | Solo la descripción configurada (`COMPRAS EN LA BODEGA`), sin cantidad |
| Cuota parcial | La fila agrupada no lo indica; el detalle sí (`(parcial)` en la descripción de la cuota) |
| Detalle en el recibo | No: el recibo muestra solo la fila agrupada |
| #746 | Solo las cuotas de la empresa propia (`CREDITO_CONVENIO_CUOTA`); otros códigos no se tocan |
| Interruptor | Se conserva `LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO`, la migración lo prende y vale en **todas** las puertas |

## Datos nuevos

| Dato | Escribe | Lee |
|---|---|---|
| Clave `LIQUIDACION_DESCRIPCION_COMPRAS_CREDITO` (STRING, defecto `COMPRAS A CREDITO`) | migración `V301.1`; panel Configuración RRHH (`saveConfiguracionRrhh`), donde se pone `COMPRAS EN LA BODEGA` / `COMPRAS EN LA FARMACIA` en cada instancia | `ReciboLiquidacionService.itemsParaImpresion`, `ReporteRrhhService.finiquitoBase64`, desktop `liquidacion-detalle-dialog` y `liquidacion-final-dialog` |
| Clave existente `LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO` pasa a `true` | migración `V301.1`, solo si vale `false` **y** no tiene historial de cambios (nadie la tocó a mano); deja su fila en `configuracion_rrhh_historico` con `usuario_id` NULL | los mismos cuatro lectores (hoy solo el primero) |
| Query `liquidacionAgrupacionCredito: LiquidacionAgrupacionCredito { consolidar, descripcion }` | `LiquidacionSueldoGraphQL`, protegida con `alcance.requireVer()` (admite RRHH SUCURSAL) | los dos diálogos del desktop |

Puertas del interruptor, una por una: recibo mensual A4, ticket PDF y ESC/POS (las tres pasan por
`itemsParaImpresion`); recibo de finiquito (A4, ticket PDF y ESC/POS por `finiquitoBase64`); diálogo de
liquidación mensual; diálogo de liquidación final. El recibo **por ítem** (botón «Generar recibo» de una fila)
no se agrupa: se ofrece en las filas del detalle, no en la agrupada.

## Fase 1 — central

1. `V301.1__rrhh_config_descripcion_compras_credito.sql`:
   - inserta la clave nueva (`WHERE NOT EXISTS`);
   - prende el interruptor solo si vale `false` y no hay filas suyas en `configuracion_rrhh_historico`, e inserta
     la fila de historial `false → true` (usuario NULL) en la misma sentencia, para que se vea en el panel y el
     rollback sea dirigido;
   - actualiza la descripción del interruptor: ahora gobierna pantalla y recibos.
2. `ReciboAgrupador`:
   - `consolidarCuotasCredito(items, descripcion)`: agrupa **desde una cuota**, con la descripción recibida.
   - Lleva `moneda` (de la primera) y la suma de `montoMoneda`, para que `conMonedaOrigen` siga mostrando
     «(Gs X)» en una liquidación en otra moneda (hoy el agrupado la pierde).
   - Método equivalente para `LiquidacionFinalItem`. Los dos identifican la cuota por
     `referenciaTipo = 'CREDITO_CONVENIO_CUOTA'` (el finiquito no tiene `codigo`).
   - Solo junta cuotas de tipo DESCUENTO: una cuota cambiada a HABER a mano queda suelta.
3. `ReciboLiquidacionService.itemsParaImpresion` pasa la descripción configurada.
4. `ReporteRrhhService.finiquitoBase64` agrupa con el mismo interruptor y la misma descripción (las filas se
   arman antes de bifurcar en A4 / ticket / ESC/POS: un solo punto cubre los tres).
5. Query `liquidacionAgrupacionCredito` (`.graphqls` + resolver) con `alcance.requireVer()`. La query general de
   configuración exige un rol de `TODOS`, que excluye a RRHH SUCURSAL a propósito: con ella, los gerentes que
   liquidan nunca verían la pantalla agrupada.

Tests: `ReciboAgrupadorTest` actualizado (una cuota se agrupa, descripción configurada, moneda de origen
sumada, finiquito, cuotas intercaladas con otros ítems, código ajeno como `CPP_CUOTA` intacto). Los
`*JrxmlTest` existentes no cambian de entrada. Build: `./mvnw clean verify -B -DskipFlyway=true`.

## Fase 2 — desktop

1. Clase Apollo `LiquidacionAgrupacionCreditoGQL` y método en `LiquidacionService` (sirve a los dos diálogos).
2. Función pura `agruparCuotasCredito(items, descripcion)` en `modules/rrhh/liquidacion/` (sirve a los dos
   diálogos): cuotas = `referenciaTipo === 'CREDITO_CONVENIO_CUOTA'` y tipo DESCUENTO; devuelve la lista con una
   fila `agrupado: true` en el lugar de la primera cuota, `monto` y `montoMoneda` sumados, moneda y cotización de
   la primera (las cuotas nacen siempre en guaraníes), y las cuotas en `cuotas`. Descripción vacía → `COMPRAS A
   CREDITO`, igual que `getString`. Spec Karma de la función.
3. `liquidacion-detalle-dialog` y `liquidacion-final-dialog`:
   - guardan los ítems crudos aparte y derivan la vista en **un solo punto** que se llama al llegar los ítems, la
     cabecera o la configuración (hoy `pintarMoneda` / `ponerItems` remapean `items.data` en cualquier orden).
     Nunca esperan la configuración para pintar: sin ella (error, o central viejo sin la query) queda sin agrupar;
   - el estado expandido se guarda por diálogo, no por id de ítem (`rearmarConvenio` recrea las cuotas con ids
     nuevos);
   - la fila agrupada no tiene Editar/Eliminar/Recibo; un clic la expande y muestra las cuotas debajo, cada una
     con sus botones de siempre;
   - al eliminar una cuota de convenio, el aviso dice que esa venta no se cierra con esta liquidación;
   - al guardar un ítem manual cuya descripción coincide con la descripción leída (o empieza con `COMPRAS EN`),
     avisa que el convenio ya se descuenta solo y pide confirmar.
4. Panel Configuración RRHH: la clave nueva en el grupo «Liquidación y recibo», y texto de ayuda de las dos
   claves en `configuracion-rrhh-help.ts`.

Build: `npm run check` leído del log.

## Pruebas de runtime (central 8081 + desktop 4200, base local)

- Funcionario con 0, 1 y varias cuotas, y con una cuota parcial por tope: pantalla mensual y finiquito muestran
  una fila con la suma; el neto no cambia; los recibos A4, ticket PDF y ESC/POS (por la cola de captura) igual.
- Expandir, editar y eliminar una cuota desde el detalle; la fila agrupada se recalcula; aviso al eliminar.
- Ítem manual «COMPRAS EN LA BODEGA»: aparece el aviso.
- Pagar la liquidación: las ventas saldadas quedan FINALIZADO y no vuelven a la próxima liquidación; anular:
  vuelven a su estado previo (confirma que las filas por cuota siguen funcionando).
- Usuario con **solo RRHH SUCURSAL**: la pantalla agrupa igual que con RRHH LIQUIDAR.
- Interruptor en `false`: pantalla y recibos como hoy (desglosados).
- Migración contra una copia de la base local: clave con historial no se pisa; sin historial pasa a `true` con su fila.
- Liquidación en otra moneda: la fila agrupada muestra el «(Gs X)» con la suma.
- Datos de prueba por SQL si la base local no tiene funcionarios con convenio; se restauran al final.

## Sin verificar / riesgos

- Instancias con `LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO = true` puesto a mano ya agrupaban el recibo con «COMPRAS
  A CREDITO (N CUOTAS)»: pasan a la descripción nueva sin cantidad.
- Producción: antes de mergear, Franco corre una consulta de solo lectura (valor e historial del interruptor en
  bodega y farmacia); desde esta sesión el acceso a producción está bloqueado.
- **Reimpresión**: el interruptor rige al imprimir, no se guarda por liquidación. Reimprimir una liquidación ya
  pagada después del deploy da la fila agrupada en vez del desglose del papel firmado (mismo total y neto). Va en
  la nota de despliegue. **Decidido (Franco, 11/12/2026): se acepta, la reimpresión también sale agrupada.**
- Rollback: el JAR viejo arranca (`out-of-order`, `ignore-missing-migrations`); con el interruptor en `true`
  imprime «COMPRAS A CREDITO (N CUOTAS)» con 2+ cuotas. Para volver atrás del todo:
  `UPDATE rrhh.configuracion_rrhh SET valor='false' WHERE clave='LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO' AND EXISTS
  (SELECT 1 FROM rrhh.configuracion_rrhh_historico h WHERE h.clave=… AND h.usuario_id IS NULL AND h.valor_nuevo='true')`.
  La clave nueva puede quedar.
- Las ramas de #746 (`convenios-f*`) tocan `rearmarConvenio`; conviene saberlo al rebasear.
- Despliegue: central antes que desktop. Un desktop nuevo contra un central viejo no encuentra la clave nueva y usa
  `COMPRAS A CREDITO`; no rompe.
- Después del deploy hay que cargar la descripción en cada instancia (paso manual, va en la nota de despliegue).

## Auditoría del plan (paso 5)

| Hallazgo | Eje | Qué se hizo |
|---|---|---|
| RRHH SUCURSAL no lee `configuracion_rrhh` (`TODOS` lo excluye): su pantalla nunca agruparía | A y B (alto) | query propia con `alcance.requireVer()` + prueba con ese rol |
| El UPDATE no distingue un `false` de fábrica de uno elegido, y no deja historial | B | guarda por historial + fila de historial |
| Falta el procedimiento de rollback | B | agregado en riesgos |
| Reimprimir una liquidación pagada cambia las filas | B | Franco lo acepta (11/12); nota de despliegue |
| `pintarMoneda` / `ponerItems` remapean ítems y la config llega aparte | A y B | ítems crudos + derivación en un punto |
| El agrupador suma sin mirar el tipo | B | solo DESCUENTO |
| Campo de identificación y «vacío → defecto» en el desktop | A | `referenciaTipo`, mismo defecto que `getString` |
| Descripción vieja del interruptor y sin ayuda | A | se actualiza en V301.1 y en `configuracion-rrhh-help.ts` |
| V301.1 libre en todas las ramas remotas; filial/PWA N/A; sin enum ni variable nueva | A y B | sin cambios |
