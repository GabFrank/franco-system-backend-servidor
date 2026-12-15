# Plan: numeración de los pagarés del ticket de venta a crédito (#774)

Rama `fix/venta-credito-numeracion-pagares` en central y filial, desde `origin/develop` (15/12/2026).

## Qué pasa

El ticket de la venta a crédito (Personas → cliente → Ver movimientos → ⋮ → Imprimir) numera los
pagarés «01/2», «11/2» en vez de «1/2», «2/2»: `"PAGARE A LA ORDEN " + x + 1 + "/"` concatena el `1`
como texto.

## Dónde

| Repo | Archivo | Línea (develop) | Quién lo llama |
|---|---|---|---|
| central | `graphql/financiero/VentaCreditoGraphQL.printTicket58mm(…, OutputStream)` | 484 | `imprimirVentaCredito` (por servidor) y `ticketEscpos(VENTA_CREDITO)` («Imprimir desde esta PC»). Desktop: `VentaCreditoService.onImprimirVentaCredito`, cliente Apollo `servidor` |
| filial | `graphql/financiero/VentaCreditoGraphQL.printTicket58mm` | 313 | `imprimirVentaCredito` del filial. Ni el desktop ni la PWA lo llaman hoy (el desktop usa el cliente `servidor`); se arregla igual para que no quede la misma línea rota |

`PagareTicket` del filial (el pagaré que sale al vender) ya hace `(x + 1)`: no se toca.

## Fases

1. **central** — `(x + 1)`. Test: caso nuevo en `VentaCreditoImprimirTest` con 2 cuotas que lee el
   texto del ticket por `ticketVentaCredito` y exige «PAGARE A LA ORDEN 1/2» y «PAGARE A LA ORDEN 2/2».
   Con el código viejo sale «… 01/2» y «… 11/2»: el test falla (se comprueba revirtiendo).
2. **filial** — `(x + 1)`. El método escribe directo a la impresora (sin `OutputStream`), así que el
   texto de la línea se saca a un método estático `tituloPagare(int indice, int total)` del mismo
   resolver, con su test. Se comprueba revirtiendo.

Sin migraciones, sin cambios de esquema GraphQL, sin datos nuevos.

## Pruebas de runtime

- central: desktop `ng serve -c web` contra el central de la rama (8081), venta a crédito con 2 o
  más cuotas de la sucursal 24, Imprimir por servidor → `frc-ticket` (papel, lo mira Franco) y la
  misma impresión por una cola de captura `zz_` para leer el texto (avisando antes).
- filial: no tiene pantalla que lo llame; query `imprimirVentaCredito` directo al filial de la rama
  (8082) con la misma venta, a `frc-ticket` y a la cola de captura.

Precauciones: central con perfil `dev` (si no, los schedulers de replicación tocan filiales reales);
filial con `-Dspring-boot.run.arguments=--sifen.scheduler.enabled=false` (dev apunta a SIFEN PROD);
la cola `zz_` se crea a mano con `lpadmin … -m raw` hacia un `nc` local, nunca desde la app, y se
borra al terminar. Imprimir no escribe en la base (solo lecturas en `imprimirVentaCredito`).

## Auditoría del plan (paso 5)

- Eje A: no hay otras copias (`PagareTicket` ya está bien) ni consumidores del texto viejo. Riesgo: en el
  filial el test cubre `tituloPagare` pero no que `printTicket58mm` lo llame → **cobertura parcial
  declarada**; la llamada la cubre la prueba de runtime por la cola de captura. Portar el escritor del
  filial a `OutputStream` (como hizo el central en #776) queda fuera de este fix.
- Eje B: sin datos, sin orden de despliegue, rollback = volver el JAR. Se agregaron las precauciones de
  arriba (cola de captura a mano, scheduler SIFEN apagado, central con `dev`).

## Qué queda sin verificar

- La impresión en otras térmicas que no sean la PRT80 de esta máquina: el cambio es solo el texto.
- Test automático de la llamada en el filial (ver eje A).
