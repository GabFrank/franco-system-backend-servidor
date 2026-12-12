# Contrato de mensajes LOTE_* — cierre mensual por lote (red de convenios #746, F4)

Para cualquier sistema de la red (FRC Comercial: Bodega, Farmacia; FRC Gourmet: Don Franco). Viajan por la bandeja
de salida (entrega «al menos una vez», `POST` al receptor de la empresa par con su clave técnica; el receptor registra
el uuid del envío y responde `DUPLICADO` a un reenvío). Montos en guaraníes enteros (escala 0), como texto. Fechas y
horas en hora local de Asunción, ISO-8601 sin zona (`2026-12-01T00:00`).

## Roles
- **ACREEDORA**: la empresa que vendió a crédito a funcionarios de la otra. Arma y propone el lote, aplica.
- **EMPLEADORA**: la empresa de los funcionarios. Revisa (RRHH), confirma u observa, descuenta en su liquidación y le
  debe el total a la acreedora (deuda CONVENIO de F2a, confirmada sola si coincide con el lote confirmado).

## Período y corte
- `corte` exclusivo: 00:00 del día siguiente al `dia_corte` del par (sin día: último del mes; 31 en un mes corto → último).
- `inicio` = `inicio_red` del par (acordado por las dos administraciones). Entran ventas con `inicio ≤ fecha < corte`,
  anteriores a la baja del funcionario (día de la baja incluido) y no incluidas en otro lote vigente.
- EGRESO: un funcionario dado de baja; `corte` = 00:00 del día siguiente a la baja; `idRemotoFuncionario` obligatorio.

## Mensajes
| Tipo | Lo manda | Campos |
|---|---|---|
| LOTE_PROPUESTO | acreedora | uuid, version, rucAcreedora, rucEmpleadora, tipo (MENSUAL/EGRESO), periodo (YYYY-MM), idRemotoFuncionario, inicio, corte, monedaIso (PYG), total, hash, items[] |
| LOTE_OBSERVADO | empleadora | uuid, version, items[{itemUuid, motivo}] |
| LOTE_CONFIRMADO | empleadora | uuid, version, hash |
| LOTE_APLICADO | acreedora | uuid, version, hash, deudaUuid (null si total ≤ 0) |
| LOTE_ANULACION_PEDIDA | acreedora | uuid, version, motivo |
| LOTE_ANULACION_RECHAZADA | empleadora | uuid, motivo |
| LOTE_ANULADO | cualquiera | uuid, motivo |

Ítem: itemUuid, tipo (CONSUMO / AJUSTE / ARRASTRE), idRemoto (id del funcionario en la empleadora), documento,
nombre, ventaCreditoId, sucursalId, cuotaId, cuotaSucursalId, fechaVenta, monto (negativo en AJUSTE y ARRASTRE),
ajusteDe (itemUuid ajustado, o uuid del lote cuyo saldo se arrastra). Nada más: sin sueldo, cargo ni contacto.

## Hash (v1)
SHA-256 hex de, unido con `\n`:
1. `v1|uuid|version|rucAcreedora|rucEmpleadora|tipo|periodo|inicio|corte|monedaIso|total`
2. una línea por ítem, ordenados por itemUuid:
   `itemUuid|tipo|idRemoto|documento|nombre(trim+NFC)|ventaCreditoId|sucursalId|cuotaId|cuotaSucursalId|fechaVenta|monto|ajusteDe`

Nulos como vacío; montos `toPlainString` en escala 0; fechas `LocalDateTime.toString()` (`2026-11-30T23:59:59.999`).
La empleadora recalcula y rechaza (error permanente) si no coincide con el hash ni el total con la suma de ítems.

## Estados y reglas
- PROPUESTO → (OBSERVADO → PROPUESTO v+1)* → CONFIRMADO → APLICADO → [ANULACION_PEDIDA → ANULADO | APLICADO].
- Cada re-propuesta sube `version` y cambia el hash; la empleadora reemplaza su copia si la versión es mayor.
  Un LOTE_CONFIRMADO de una versión vieja se ignora y la acreedora reenvía la vigente.
- Al aplicar, la acreedora revalida cada CONSUMO (venta abierta, cuota sin cobro en caja, remanente ≥ monto); si algo
  cambió, saca esos ítems y re-propone (v+1).
- Total ≤ 0: se aplica sin deuda; el saldo negativo viaja como ARRASTRE en el lote siguiente del par.
- Deuda: uuid = UUID v3 (nameUUIDFromBytes) de `convenio-lote-deuda:<loteUuid>:<version>`, tipo CONVENIO, por el
  total, propuesta por la acreedora con DEUDA_PROPUESTA (F2a). La empleadora la confirma sola si tiene ese lote
  CONFIRMADO/APLICADO con ese total.
- Anulación de un APLICADO: solo si la deuda no tiene pagos, movimientos ni compensaciones (en las dos) y ningún ítem
  está en una liquidación no anulada de la empleadora (aunque sea borrador). Si no, LOTE_ANULACION_RECHAZADA; la
  corrección va por AJUSTE en el lote siguiente. Aceptada: cada lado anula su copia de la deuda y libera las cuotas.
- Idempotencia: por uuid de envío (recibido) y por (uuid de lote, version).

## Para Gourmet
Implementar el mismo contrato y pasar las pruebas de contrato (ciclo completo, observación v2, confirmación vieja,
anulación aceptada y rechazada, total ≤ 0) contra una instancia de FRC Comercial antes de prender el par con Don Franco.
