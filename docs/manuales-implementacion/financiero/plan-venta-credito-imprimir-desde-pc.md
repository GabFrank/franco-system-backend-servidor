# Plan — Venta a crédito: «Imprimir desde esta PC»

> 2026-12-14. Ramas `fix/venta-credito-imprimir-desde-pc` en central y desktop (desde `develop`).
> El mismo plan está en los dos repos.

## Problema

En la lista de ventas a crédito (Personas → cliente → convenios), **Imprimir** llama a la mutation
`imprimirVentaCredito(id, sucId, printerName)` del **central**. El central busca `printerName`
(la impresora `ticket` de la PC) **en su propio host**. Si el central está en otra máquina (VM,
alpha de mauro) no la encuentra: `printTicket58mm` devuelve `null` y el usuario ve
`Exception while fetching data (/imprimirVentaCredito) : Error al imprimir`.

Reportado 14/12 desde la PC 192.168.0.116 (stable). Cierre de caja y ventas de la caja sí imprimen
desde esa PC porque pasan por `ImpresionPosService.imprimirTicketCentral` (ESC/POS en base64,
impreso por Electron), que hoy cubre `FACTURA`, `BALANCE`, `VENTA` y `COMBO`, pero no la venta a crédito.

## Alcance

Solo cuando la PC está en **«Imprimir desde esta PC»** (`ImpresionPosService.imprimeEstaPc()`:
Electron + `modoImpresion FRONTEND` + impresora local). En modo «por servidor» no cambia nada.

## Fases

### Fase 1 — central

1. `VentaCreditoGraphQL.printTicket58mm`: separar en
   - `printTicket58mm(..., String printerName, ...)`: busca la cola como hoy y delega; devuelve
     `null` si no la encuentra (igual que hoy);
   - `printTicket58mm(..., OutputStream destino)`: el mismo ticket escrito en `destino`. **El
     contenido del ticket no cambia.** Mismo patrón que `VentaGraphQL.printTicket58mm(..., destino)`.
2. `VentaCreditoGraphQL.ticketVentaCredito(id, sucId, OutputStream)`: lo que hoy hace
   `imprimirVentaCredito` antes de imprimir (`seg.requireSuperusuario()`, buscar la venta a crédito,
   «Venta credito no encontrada», cuotas, delivery) y escribe en el destino.
3. `TicketEscposTipo.VENTA_CREDITO` en el enum Java **y** en `ticket-escpos.graphqls` (mismo
   commit); `TicketEscposGraphQL` lo resuelve con `ventaCreditoGraphQL.ticketVentaCredito(id, sucId, out)`.
   El control de acceso es el mismo que el de `imprimirVentaCredito` (solo ADMIN): no se abre a más gente.
4. `docs/impresion-desde-cliente.md`: fila nueva en la tabla.

Tests (`TicketEscposGraphQLTest`):
- `VENTA_CREDITO` delega en `ticketVentaCredito` y devuelve el base64 de lo escrito;
- sin ADMIN se rechaza sin escribir (test en `VentaCreditoGraphQL`: `requireSuperusuario` lanza →
  no se busca la venta ni se escribe);
- venta a crédito inexistente → `GraphQLException`.

Sin migración: `TicketEscposTipo` es solo enum de GraphQL, no columna.

### Fase 2 — desktop

1. `TicketEscposCentralTipo` suma `"VENTA_CREDITO"`.
2. `VentaCreditoService.onImprimirVentaCredito`: si `impresionPos.imprimeEstaPc()` →
   `impresionPos.imprimirTicketCentral("VENTA_CREDITO", id, sucId, "La venta a crédito")`; si no,
   la mutation de siempre.
3. Comentario de `ImpresionPosService` y `docs/impresion-pos-desde-cliente.md`: sumar la venta a crédito.

Único llamador: `list-venta-credito.component.ts` `onImprimir` (solo se suscribe a `error`;
`imprimirTicketCentral` nunca emite error y avisa por snackbar si falla).

## Datos nuevos

| Dato | Escribe | Lee |
|---|---|---|
| `TicketEscposTipo.VENTA_CREDITO` | desktop `VentaCreditoService.onImprimirVentaCredito` (variable `tipo`) | central `TicketEscposGraphQL.ticketEscpos` |

## Compatibilidad y orden

- **Central primero.** Un desktop nuevo contra un central sin `VENTA_CREDITO` falla la validación
  GraphQL: `imprimirTicketCentral` lo captura y avisa «no se pudo imprimir en esta PC». No rompe nada
  que hoy funcione (hoy esa PC ya falla), pero conviene desplegar el central antes.
- Desktop viejo contra central nuevo: no cambia nada (la mutation sigue igual).
- No toca replicación ni el filial.

## Pruebas por pantalla (paso 9)

Central local (8081) + desktop en Electron con «Imprimir desde esta PC» y la impresora de captura
(avisar a Franco qué cola). Lista de ventas a crédito de un cliente → Imprimir:
- modo PC: sale el pagaré en la impresora local, sin llamar a `imprimirVentaCredito`;
- modo servidor: sigue llamando a la mutation de siempre;
- usuario sin ADMIN en modo PC: aviso «No autorizado», sin papel;
- central sin la fase 1 (o tipo rechazado): snackbar de fallo, la pantalla no se cuelga.

## Sin verificar

- La configuración real de la 192.168.0.116 (que esté en modo PC). Si estuviera en modo servidor,
  este cambio no la arregla: la salida sería ponerla en modo PC.
- Que el `logo.png` exista en el host del central de esa PC: el ticket lo lee del servidor en los
  dos modos.

## Auditoría del plan (paso 5, 14/12)

Dos auditores sin verse: eje A (contrato) y eje B (reversibilidad). Ninguno encontró algo bloqueante.

| Hallazgo | Eje | Qué se hace |
|---|---|---|
| El refactor no es «delegar» sin más: el cuerpo está dentro de `if (selectedPrintService != null)` y el `escpos.close()` / `ok` va adentro. El escritor con `destino` no debe cerrar el stream de quien llama ni tragarse la `IOException`. | A y B | El escritor escribe y propaga. La variante con cola conserva lo de hoy: `null` sin cola, `printerOutputStream.close()` en ella, `true`/`false` según el cierre (como `VentaGraphQL:255-257`). |
| `imprimirVentaCredito` tiene que seguir tratando `null` y `false` como «Error al imprimir». | B | Sin cambio en esa lógica. Test del wrapper: sin cola → «Error al imprimir». |
| El `switch` de `TicketEscposGraphQL` no tiene `default`: sin el `case` devolvería `null` callado. | A | `case VENTA_CREDITO` + test que lo cubre. Enum Java + `.graphqls` en el mismo commit; correr `SchemaEnumsSincronizadosTest`. |
| `ticketVentaCredito` llamado desde otro bean pasa por `SecurityGraphQLAspect` (el bean implementa Query/Mutation resolver). | A | Público y llamado por el proxy, no por `this`. El chequeo de ADMIN va adentro. |
| Si falta `logo.png` o hay NPE (cajero, cliente), ahora el aviso trae el mensaje de la excepción en vez de «Error al imprimir». No llega un base64 a medias: la excepción sube antes del `encode`. | B | Se acepta. Ya fallaba igual por servidor. |
| El filial tiene su propio `imprimirVentaCredito` y su propio `TicketEscposTipo`. No se cruzan: el desktop llama al central (`servidor=true`). | A | Aclarado acá. El filial no se toca. |
| Posible doble aviso (red + snackbar) si el central no tiene el tipo. | A | Se mira en la prueba «tipo rechazado». |
