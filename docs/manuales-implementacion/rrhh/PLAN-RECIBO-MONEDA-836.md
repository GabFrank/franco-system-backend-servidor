# Recibo de vale, préstamo y aguinaldo en su moneda (#836)

**Problema.** `ReporteRrhhService` imprime el recibo de un vale o préstamo en otra moneda como guaraníes: USD 100,50 sale
«CIENTO UN GUARANIES (Gs. 100)». Lo mismo el aguinaldo, que se paga en la moneda del funcionario. El símbolo está fijo en las tres plantillas y en `ReciboTicketEscPos`.

## Fase única — central

- `reciboRrhh`: sobrecarga con `Moneda`. La usan vale, préstamo y aguinaldo (con `funcionario.moneda`, como
  `AguinaldoService.pagar`); los demás recibos siguen por la firma actual, que pasa `null`.
- `null` o guaraní: los mismos textos de hoy, salvo medio guaraní: el número redondeaba al par (…186) y las letras y el
  pago hacia arriba (…187). Ahora los tres suben.
- Otra moneda: monto con `ReciboLiquidacionService.numeroEnMoneda` (decimales de la moneda, «1.250,50»), símbolo de la
  moneda (o su denominación) y letras «CIEN DOLARES CON 50/100». El plural sale de la primera palabra de la denominación
  (REAL → REALES, PESO ARG → PESOS ARG); un adjetivo no concuerda (PESO CHILENO → PESOS CHILENO).
- `recibo-rrhh`, `recibo-ticket-58` y `recibo-ticket-80`: parámetro `simbolo`, con «Gs.» por defecto. Quien no lo manda
  (`ReciboLiquidacionService`) no cambia.
- `ReciboTicketEscPos.build`: sobrecarga con símbolo; la actual usa «Gs».

Sin migración, GraphQL ni configuración. Sin orden de despliegue. Vuelta atrás: revertir el commit.

| Dato | Escribe | Lee |
|---|---|---|
| parámetro `simbolo` | `ReporteRrhhService.reciboRrhh` | las tres plantillas |

- Tickets PDF de 58 y 80 mm: el TOTAL estira y la frase final reserva un renglón más. Con un importe largo se perdía el
  total o el final de la frase, sin error. Vale para todos los recibos que usan esas plantillas.

## Auditoría del plan (dos revisores)

| Hallazgo | Qué se hizo |
|---|---|
| El TOTAL de 58 mm sale sin número si no entra | Estira, con test |
| Número y letras se redondean distinto | Un solo redondeo |
| «UN MILLON DOLARES», singular y plural ya en S | Resuelto en `enLetras` / `plural` |
| Símbolo con acentos en la térmica | Pasa por `na()`; `€` y `₲` siguen sin soporte |
| El aguinaldo tiene el mismo error | Incluido |

## Pruebas

- `RecibosRrhhNumeroObservacionTest`: vale y préstamo en USD y BRL con centavos, guaraníes, sin moneda, en A4, 58, 80 y
  ESC/POS; importe de siete cifras en 58 mm sin recorte. El test tiene que fallar sin el cambio.
- Suite completa de los recibos de RRHH y build.
- Runtime: vale en USD en la base local, impreso desde la pantalla.

**Resultado (30/12/2026):** por pantalla, contra un central local de esta rama: vale USD 100,50 (A4), AR$ 1.234.567,89 (58 mm)
y Gs. 150.000 (58 mm), préstamo R$ 600,25 (80 mm) y aguinaldo US$ 300,10 (A4). Sin impresión en papel.
Batería de RRHH, reportes e impresión: 587 pruebas sin fallas; tras los ajustes de la revisión del diff, RRHH y recibos: 467 sin fallas.

## Fuera

- Liquidación y finiquito: nacen en guaraníes (`monedaService.guarani()`), no se tocan. Antes se aceptaba otra moneda; no
  se revisó si producción tiene alguna vieja.
- Los reportes de vales pendientes y préstamos activos suman montos de distintas monedas.
- Los guaraníes siguen con el separador de miles del locale de la JVM.
