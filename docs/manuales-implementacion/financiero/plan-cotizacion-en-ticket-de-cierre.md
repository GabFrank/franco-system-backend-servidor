# Cotización del día en el ticket de cierre de caja

**Pedido (Franco, 24/12/2026):** que el ticket de cierre muestre la cotización del día.
**Piezas:** filial y central, una rama y un PR por repo (`feature/financiero-cotizacion-ticket-cierre`).
Desktop y PWA: sin cambios, el ticket se arma entero en el backend.

## Qué se imprime

Un bloque nuevo después de DIFERENCIA y antes del QR, con el mismo ancho (32 columnas) que los demás:

```
--------------------------------
       COTIZACION DEL DIA
Reales R$:                 1.150
Dolares D$:                6.250
--------------------------------
```

- Guaraníes por cada real y por cada dólar (`cambio.valor_en_gs`), el mismo valor que muestra el PDV.
- Con decimales solo si la cotización los tiene. Sin cotización cargada, o con valor <= 0, sale `-`.
- Peso argentino no: el ticket no maneja esa moneda en ningún otro bloque.

## Qué cotización es «la del día»

La última cargada **hasta la hora de cierre** de la caja; con la caja abierta, la última cargada
(`findLastByCambioId`, sin comparar relojes: `creado_en` lo pone el central). Así una
reimpresión de una caja vieja muestra la de ese día y no la de hoy.

## Dónde

`ImpresionService.printBalance`, en los dos repos. Es el único punto por el que pasan todos los caminos:

| Camino | Pieza |
|---|---|
| Cierre de caja (`ConteoGraphQL.saveConteo` → `PdvCajaService.imprimirBalance`) | filial |
| Reimprimir desde el PDV o desde el central por proxy (`PdvCajaGraphQL.imprimirBalance`) | filial |
| «Imprimir desde esta PC» (`TicketEscposGraphQL`, tipo BALANCE) | filial y central |
| «Imprimir Cierre» (`PdvCajaService.imprimirBalance`) | central |

- Consulta: `CambioRepository.findUltimoHasta(monedaId, instante)`. Ya existe en el central; en el filial se
  agrega igual. Es el criterio de `findLastByCambioId` (lo que usa el PDV) mirando hacia atrás.
- Se consulta **antes de abrir la salida** y con `catch (Exception)` → `-` y aviso en el log: `printBalance` solo
  atrapa `IOException`, y un error a mitad del armado dejaba el papel cortado, sin QR ni firma.
- Monedas por id, 2 = REAL y 3 = DOLAR, como los demás tickets (`VentaGraphQL`, `VentaCreditoGraphQL`).
- No se toca `PdvCajaBalanceDto` ni `generarBalance`: lo usan el saldo de caja, los eventos y las listas.

## Persistencia, GraphQL y datos nuevos

Sin migración, sin cambio de esquema GraphQL, sin variable ni carpeta nueva. No nace ningún dato: `cambio` lo
escribe el central y lo replica a las filiales; el ticket solo lo lee.

## Fases

1. **Filial:** consulta + bloque + tests. Es el ticket que sale en la caja.
2. **Central:** bloque + tests.

Tests por repo: el bloque sale con los dos valores; se consulta con la hora de cierre, y con la hora actual si la
caja está abierta; sin cotización, o si la consulta
falla, sale `-` y el ticket sale entero (QR y firma incluidos). Los tests que ya usan `printBalance` con `@InjectMocks`
suman el `@Mock CambioRepository`. Batería: `./mvnw clean verify -B` (filial) y
`./mvnw clean verify -B -DskipFlyway=true` (central).

Runtime: cierre real en local (central 8081, filial 8082 con SIFEN apagado), reimpresión de una caja vieja, «Imprimir
Cierre» del central y papel en `frc-ticket`.

## Orden y rollback

Independientes entre sí: cualquiera puede ir primero. Con uno solo desplegado, el ticket de la otra pieza sale como
hoy. Mergear el filial a `develop` lo lleva a las filiales alpha en ≤15 min. Rollback: volver al JAR anterior.

## Sin verificar

- Una cotización que todavía no replicó a la filial: el ticket muestra la última que la filial tiene, igual que el PDV.
- Si la caja se reabre y se vuelve a cerrar, el ticket nuevo muestra la cotización del nuevo cierre.

## Auditoría del plan (24/12/2026)

Dos auditores, ejes A y B, los dos «aceptar con reservas». Incorporado: consulta protegida y previa a la salida, mocks
en los tests existentes, `-` con valor <= 0, última cargada para la caja abierta. Verificado: ningún cliente arma ni
interpreta el ticket; `cambio` replica central → filial; `fechaCierre` se asigna antes de imprimir; las
actualizaciones de mercado no cambian `valor_en_gs`.
