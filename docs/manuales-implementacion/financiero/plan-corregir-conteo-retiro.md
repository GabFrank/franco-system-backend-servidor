# Plan: corregir el conteo de un retiro ya ingresado en caja mayor

Rama `feature/financiero-corregir-conteo-retiro` en central y desktop, desde `origin/develop` (10/12/2026).

## Qué se pide

En el dashboard de una caja mayor, el menú ⋮ de cada movimiento tiene que ofrecer **editar** un retiro ya
ingresado. Decisiones de Franco (10/12):

- Se edita **el conteo**: lo contado por moneda, el motivo de la diferencia y la observación.
- La corrección es **una mutation atómica** en el central, no dos llamadas desde el desktop.

Lo que **no** se edita: lo declarado y el cajero (el retiro nace en el filial y sube por replicación; el
central no lo modifica) ni la caja destino (vuelve a la misma).

## Cómo está hoy

- Ingresar un retiro = `RetiroVerificacionService.verificar`: guarda `retiro_verificacion` + detalle por
  moneda, postea un `INGRESO` por moneda con `origenTipo=RETIRO_CAJA`, marca el retiro
  `VERIFICADO_CONCLUIDO_*` + `caja_virtual_id` y abre un caso si hay diferencia.
- «Anular» en el ⋮ de esa fila = `anularVerificacionRetiro` → `RetiroVerificacionService.anular`: revierte los
  movimientos (contra-movimiento, ledger inmutable), marca la verificación anulada, deja el retiro flotante y
  cierra el caso abierto.
- Hoy corregir un conteo es Anular + volver a buscar el retiro en «Ingresar retiro» + contarlo de nuevo desde
  cero. Si algo falla entre las dos operaciones, el retiro queda flotante.

## Diseño

**Central** — `RetiroVerificacionService.corregir(verificacionId, conteos, rapida, observacion, usuario)`,
`@Transactional`. **No es `anular()` + `verificar()` encadenados** (ver auditoría, B1 y B2): se reparten en
piezas privadas que reusan los dos, en este orden:

1. Lee la verificación; ACL de escritura sobre la caja asignada al retiro (`findSituacion(...).getCajaVirtualId()`;
   sin caja → rechaza). Lock del retiro y relectura de `anulada` después del lock (igual que `anular`).
2. Rechaza si el caso de la verificación está **RESUELTO con veredicto** (la corrección contradiría una
   diferencia ya imputada; A3/B3). Un caso ABIERTO o EN_INVESTIGACION se cierra como en «Anular».
3. Validaciones de `verificar` que no dependen de la verificación vigente: cancelado, y `cajaSinRetiro.ingresoActivo`
   (advisory lock de la caja del PDV) **antes de tocar cualquier saldo**, el mismo orden que `verificar` (B1).
4. Toma la lista de movimientos activos `RETIRO_CAJA` del retiro (los de la previa), marca la previa anulada y
   `flush()` (índice único `ux_retiro_verificacion_vigente`; redundante con el auto-flush de JPQL, se deja
   explícito porque es lo que lo sostiene).
5. Arma la verificación nueva con el mismo código que `verificar` (contado válido, decimales, moneda no declarada
   activa, motivo por signo), **acredita lo nuevo primero y después revierte los movimientos viejos**: el saldo
   pasa por `saldo + nuevo` y termina en `saldo + nuevo − viejo`, nunca por `saldo − viejo` (B2). El revertir
   sigue aplicando CN4 sobre cada movimiento viejo y el chequeo de vueltos.
6. Cierra el caso viejo (`cerrarPorAnulacion`, motivo «CORRECCION DE CONTEO»), estado del retiro y caso nuevo si
   hay diferencia, igual que `verificar`.

Cualquier excepción revierte todo (sin `REQUIRES_NEW`; los eventos de tesorería son `AFTER_COMMIT`): la
verificación anterior queda vigente y la caja intacta.

Mutation `corregirVerificacionRetiro(verificacionId: ID!, conteos: [ConteoRetiroMonedaInput!]!, rapida: Boolean,
observacion: String): RetiroVerificacion` en `retiro-verificacion.graphqls`. Resolver: `seg.requireGestionar()`
en la primera línea (igual que anular: el rol acotado TESORERIA CAJA no deshace verificaciones).

**Desktop**

- `caja-virtual-dashboard`: ítem **«Corregir conteo»** en el ⋮, solo en filas `RETIRO_CAJA` con
  `origenId`/`origenSucursalId`. Flag precalculado `_corregible = _anulable && esRetiro && puedeGestionar`
  (nada de funciones en el HTML). Al hacer clic: `onGetVerificacion(origenId, origenSucursalId)`; sin
  verificación (retiro ingresado por el camino viejo) → aviso, no abre nada. Con verificación → abre
  `VerificarRetiroDialogComponent` en modo corrección; al cerrar con resultado, `recargar()`.
- `VerificarRetiroDialogComponent`: `data.correccion?: RetiroVerificacion`. En corrección: título «Corregir
  conteo del retiro #N», botón «Guardar corrección», un solo `onCorregir`. Ante un error se relee
  `verificacionDeRetiro`: si la vigente ya no es la previa, la corrección entró aunque la respuesta se perdió →
  aviso «ya se corrigió» y cierra con resultado; si sigue siendo la previa, queda abierto para reintentar; si no
  se puede leer, aviso «no se pudo confirmar» y cierra (A1/B4).
- Dashboard: la fila corregida entra en `anulacionesPendientes` (clave `RETIRO:id:suc`) hasta que una lectura
  posterior la confirme, como «Anular»: con la tabla vieja no se puede corregir otra vez la verificación
  equivocada (A2). Al cerrar el diálogo se recarga siempre.
- `VerificarRetiroBloqueComponent`: `@Input() previa: RetiroVerificacion`. Con `previa`, las filas salen de
  `previa.detalles` (declarado, contado como monto, motivo; declarado 0 = no declarada; se omiten las de
  declarado 0 y contado 0, que podrían ser de una moneda inactivada después, B5) y la observación de la previa.
  **No lee ni escribe borrador local**: la guarda va dentro de `guardarBorrador()`, no en sus 5 llamadores.
  `esRapida()` no cambia: la verificación nueva no se contó por billetes salvo que se use la grilla (B7).
- `RetiroVerificacionService.onCorregir` + `CorregirVerificacionRetiroGQL` + mutation en `graphql-query.ts`.

## Datos nuevos

Ninguno: sin tablas, columnas, enums ni claves. Se reusan `retiro_verificacion`, `retiro_caso` y
`movimiento_caja_virtual` con su escritor (`verificar`/`anular`) y sus lectores actuales (dashboard, bandeja de
casos, `verificacionDeRetiro`).

## Fases

| Fase | Repo | Contenido | Tests |
|---|---|---|---|
| 1 | central | `corregir` + mutation + resolver | `RetiroVerificacionCorregirTest` (Mockito): acredita lo nuevo en la caja del retiro **antes** de revertir lo viejo; advisory lock antes del primer saldo; flush entre anular la previa y guardar la nueva; caso RESUELTO con veredicto rechaza sin tocar nada; previa ya anulada tras el lock rechaza; sin caja rechaza. Los tests de `verificar`/`anular` existentes siguen verdes (el refactor no les cambia el comportamiento). `./mvnw clean verify -B -DskipFlyway=true` |
| 2 | desktop | menú, diálogo y bloque en modo corrección, servicio Apollo | spec del bloque: precarga desde la previa y no toca el borrador. `npm run check` |

Orden de PRs: **central primero** (el desktop llama a una mutation nueva; un desktop nuevo contra un central
viejo recibe «campo desconocido» solo al usar el botón).

## Auditoría del plan (paso 5, 10/12)

| # | Hallazgo | Qué se hizo |
|---|---|---|
| A1/B4 | Corte de red después del commit: el diálogo mostraría error y el usuario creería que falló | Relectura de la vigente al fallar (Diseño, desktop) |
| A2 | Sin bloqueo de la fila, un segundo clic con la tabla vieja corrige la verificación nueva | `anulacionesPendientes` |
| A3/B3 | Un caso RESUELTO con veredicto queda imputado sobre una verificación anulada | Se rechaza la corrección (decisión por defecto, a confirmar) |
| B1 | Orden de locks invertido (saldo antes que advisory de la caja PDV) → deadlock con un ingreso concurrente | Advisory lock antes de cualquier saldo |
| B2 | Revertir todo primero falla por saldo insuficiente si la caja ya gastó lo ingresado | Acreditar lo nuevo antes de revertir lo viejo (verificado en `TesoreriaService.aplicarSaldo`) |
| B5 | Moneda no declarada inactivada después: corrección imposible | Se omiten las filas declarado 0 y contado 0 |
| A4/B6 | Cada corrección crea una verificación con fecha nueva; CN4 se mide contra los movimientos que se revierten | Se acepta: cada corrección exige estar dentro del límite respecto de lo que revierte |
| B7 | Fórmula de `rapida` propuesta era falsa | Se deja la de siempre |
| B8 | Corregir a cero deja el retiro sin fila en la caja | Igual que verificar en cero hoy; queda en la bandeja de casos si hubo diferencia |
| A5 | `flush()` redundante | Se deja explícito |
| A (réplica) | Dos UPDATE del retiro en un commit: la filial ve solo el final; lock del retiro algo más largo | Sin cambio; medir en la prueba |

## Fuera de alcance

- Un retiro contado en cero (`movimiento_caja_virtual_id = -1`) no tiene fila en la caja: no hay botón. Se
  corrige con la bandeja de casos o anulando.
- Cambiar la caja destino.

## Auditoría del diff (paso 8, 10/12)

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| Fijo 1 (autorización) | Sin hallazgos altos ni medios. El resolver exige GESTIONAR y la caja sale del retiro, no del cliente | Nada |
| Fijo 2 (esquema) | El test no fijaba el orden anular previa → `flush` → insertar nueva, que es lo que respeta el índice único de la vigente | Se agregó al `InOrder` del test, junto con el estado, la caja y el movimiento del retiro |
| Fijo 3 (contrato) | La corrección marcaba siempre `rapida=true`: los billetes no se guardan y el conteo previo por billetes se perdía | `esRapida()` conserva `rapida=false` de la previa, con su spec |
| Fijo 3 (contrato) | Desktop nuevo contra un central sin la mutation muestra el error de GraphQL tal cual | Sin cambio: el central se despliega primero |

## Prueba por pantalla (paso 9, 10/12)

Central de la rama en el 8081 (perfil `dev`) y desktop servido como web, con MR, en la caja RRHH (1) y el retiro
#1002 de la sucursal 24:

- Con diferencia → sin diferencia: verificación nueva vigente, caso #23 cerrado «POR ANULACION DE LA VERIFICACION:
  CORRECCION DE CONTEO», el retiro pasa a SIN_PROBLEMA y los saldos de las dos monedas quedan bien.
- Sin diferencia → faltante: abre un caso nuevo y el saldo baja la diferencia.
- Caso resuelto con veredicto: se rechaza con el número del caso y no se toca nada.
- Caja que ya gastó la plata (B2): con 5.000 Gs en la caja, la corrección de 790.000 a 800.000 pasa (acredita
  primero y revierte después).
- Atomicidad: con saldo 0, corregir a 100 Gs falla al revertir («Saldo insuficiente») y no queda ni la verificación
  nueva ni movimientos.
- Límite de antigüedad (7 días, verificación del 01/11): se rechaza.
- Rol acotado (TESORERIA CAJA sin GESTIONAR): el ítem no aparece, y el central rechaza la mutation por curl con
  «se requiere el rol TESORERIA GESTIONAR».
- Volver a guardar sin cambiar ningún monto (lo probó Franco) anulaba y re-acreditaba igual: dos movimientos sin
  corregir nada. Ahora el desktop avisa «Los montos coinciden con el conteo anterior» y no manda nada, y el central
  lo rechaza también (una moneda en 0 cuenta como no contada; cambiar solo el motivo o la observación tampoco pasa).
- Al cancelar el diálogo la fila quedaba sin acciones hasta otra lectura (las filas se arman con el bloqueo puesto y
  se liberaba después): el dashboard recalcula las acciones al liberar.
