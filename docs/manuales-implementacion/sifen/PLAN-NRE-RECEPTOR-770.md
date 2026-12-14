# Plan — receptor de la nota de remisión y regeneración al reenviar (#770)

Rama `fix/sifen-nota-remision-receptor` (central), desde `develop` en `3523810f9` (merge de #768).
Pieza única: **central**. N/A para filial, porque las remisiones electrónicas solo se emiten en el central
(`NotaRemisionGraphQL`, `SifenNotaRemisionBuilder` no existen en el filial). N/A para desktop, porque no cambia
el schema ni las respuestas: «Reenviar» sigue llamando `reenviarNotaRemision` y recibe un `DocumentoElectronico`.

## Problema

1. `SifenNotaRemisionBuilder.construirReceptor` decide el receptor con una regla propia: documento con guion →
   contribuyente **persona jurídica** con el DV tal cual vino; cualquier otro → **cédula**. Es la regla que en la
   nota de crédito provocó el 2441 del 12/12 (#768): un RUC sin guion sale como cédula, una persona física con RUC
   sale como jurídica, y el DV no se calcula ni se valida. La factura usa `SifenReceptorHelper`.
2. `reenviarNotaRemision` reenvía siempre el mismo XML. Ante un rechazo de contenido SIFEN la rechaza de nuevo:
   no hay forma de corregirla desde la pantalla.
3. El KuDE de la remisión imprime el snapshot (`receptor_ruc` sin DV) y no lo que se declaró a SIFEN.

## Diseño

### Receptor (en este orden)

1. **Remisión con factura que tiene DE** (`factura_legal_id` y su documento con XML), sin nominación aprobada y
   con receptor **no innominado**: el `gDatRec` del XML de la factura (`SifenReceptorDesdeXml.receptor`), igual
   que la nota de crédito. Gana sobre lo que el usuario haya editado en el diálogo: con CDC asociado SIFEN exige
   el mismo receptor (2441). Se generaliza `SifenService.receptorDeLaFactura` para recibir
   `facturaLegalId`/`sucursalId` en vez de la NC. Factura innominada → se usa el snapshot (paso 2).
2. **Si no**: `SifenReceptorHelper.determinarConfiguracionReceptor` sobre un `Cliente` **transitorio** armado con
   el snapshot de la nota (nombre y documento, que es lo que el usuario confirmó en el diálogo):
   - `tributa`: `true` si el documento trae guion (RUC con DV escrito: transferencia, donde el receptor es la
     propia empresa, o carga con RUC), como hoy. Sin guion: el `tributa` del cliente de la nota si tiene
     `cliente_id`; sin cliente, `false` (cédula, como hoy).
   - `pais` de la persona del cliente (para el extranjero, #666); sin cliente, Paraguay.
   - Así el DV se calcula (o se valida si vino con guion: un DV mal cargado se rechaza antes de consumir el CDC)
     y PF/PJ sale por el RUC, como en la factura. El error del DV se reenvuelve nombrando el documento del
     receptor de la nota.
   - La conversión `ConfiguracionReceptor → TgDatRec` queda en `SifenService` (método estático package-private
     al que delega `construirDatosReceptor(factura)`); el helper no se toca. Antes de moverla, test de
     caracterización del `TgDatRec` de la factura (contribuyente, no contribuyente, extranjero).
   - Sobre eso, la dirección/departamento/ciudad del snapshot, como hoy (la NRE los informa).
3. Innominado (sin nombre o sin documento): lo sigue rechazando `SifenNotasValidator.validarNRE`.

El builder recibe el `TgDatRec` ya resuelto (o null → arma desde el snapshot con el helper) y sigue sin tocar la base.

### Reenviar una remisión rechazada

Igual que la NC desde #768: en `reenviarNotaRemision` **y en `generarYEnviarNotaRemision`** cuando reusa un DE
existente, si `SifenService.esRegenerable(de)` (RECHAZADO y código
distinto de 1001/1002/0420/0421), `SifenService.regenerarDocumentoElectronicoNotaRemision` reclama la fila con
`documentoElectronicoService.reclamarRechazado` (UPDATE condicional, de dos clics solo uno regenera), limpia lote
y respuesta, y arma CDC, XML y QR nuevos sobre la misma fila con el mismo número. `crearDocumentoElectronicoNotaRemision`
y la regeneración comparten un `armarDocumentoNotaRemision(de, …)`.

### KuDE

`KudeNotaRemisionService`: nombre y documento del destinatario desde el `gDatRec` del XML del DE si lo hay
(`SifenReceptorDesdeXml`), como `KudeNotaCreditoService`; si no, el snapshot.

Todo el armado va dentro de la misma `@Transactional` que `reclamarRechazado`: si falla (p. ej. DV inválido), la
fila vuelve a RECHAZADO.

## Datos nuevos

Ninguno: sin columnas, sin migraciones, sin cambio de schema GraphQL.

## Fases

1. **Receptor + KuDE** — `SifenReceptorHelper` (conversión estática + receptor desde snapshot), `SifenService`
   (receptor de la remisión), `SifenNotaRemisionBuilder`, `KudeNotaRemisionService`.
   Tests: builder con RUC sin guion de cliente que tributa (contribuyente con DV calculado), persona física con RUC
   (iTiContRec=1), cédula sin cliente, transferencia con RUC propio, DV inválido rechazado, receptor de la factura
   tomado del XML, factura innominada → snapshot, guion con cliente `tributa=false` → contribuyente, transferencia
   con DV mal cargado → error claro; factura: test de caracterización del `gDatRec` (nuevo, no existía).
2. **Regenerar al reenviar** — `SifenService` y `NotaRemisionGraphQL`.
   Tests (como `NotaCreditoReenvioRegeneraTest`): 2441 regenera con CDC nuevo; 1001/1002/0420/0421 no; carrera de
   dos reenvíos (uno solo reclama); aprobada en lote devuelve APROBADO.

Cada fase: `./mvnw clean verify -B -DskipFlyway=true` leído del log, commit `fix(sifen): …`, push de la rama.

## Prueba de runtime (paso 9)

Central local (8081, perfil dev, SIFEN **TEST** si el certificado lo permite; si no, se para y se pregunta antes de
usar PROD) + desktop web:
- remisión desde factura con cliente RUC sin guion → XML con `iNatRec=1`, DV calculado y el receptor de la factura;
- remisión desde transferencia → receptor = empresa, PJ, DV;
- remisión manual con cédula → `iNatRec=2`, cédula;
- dejar una RECHAZADA 2441 por SQL y «Reenviar» → CDC nuevo; con 1001 → mismo CDC;
- KuDE con RUC y DV.
Datos de prueba restaurados al final.

## Sin verificar

- Cuántas remisiones de producción tienen receptor sin guion o están rechazadas (el clasificador no deja consultar
  producción desde esta sesión). Script de conteo, solo lectura, para correr con `!` si hace falta.
- La NC sigue usando la regla vieja **solo** como respaldo, cuando la factura no tiene XML legible. No se toca acá.

## Auditoría del plan (paso 5)

| Eje | Hallazgo | Qué se hizo |
|---|---|---|
| A media | El test «existente» de `construirDatosReceptor` no existe | Test de caracterización antes de mover la conversión; la conversión queda en `SifenService` |
| A baja | El filial tiene su propio `SifenReceptorHelper` | Sin cambio; se dice en el PR |
| A duda | `generarYEnviarNotaRemision` reusa un DE rechazado sin regenerar | Incluido: también regenera |
| A baja | GraphQL, réplica (`documento_electronico` MAIN_TO_ALL, UPDATE sobre la misma fila), desktop, KuDE ya impreso | Sin riesgo: mismo patrón que #768 |
| B alta | DV con guion inválido pasa a bloquear la emisión | Se mantiene (SIFEN la rechazaría igual y así no consume CDC), con mensaje que nombra el documento; test |
| B alta | `tributa` del cliente contradice el guion del snapshot | Guion → contribuyente siempre; `tributa` solo sin guion; test |
| B media | Factura innominada → la NRE se rechazaría | Receptor de la factura solo si no es innominado; precedencia documentada |
| B media | Armado fuera de la transacción del reclamo | Dentro de la misma `@Transactional`, como la NC |
| B media | 0160 tampoco se arregla regenerando | Se mantiene `esRegenerable` igual que la NC (un 0160 por código sí se corrige al regenerar con el jar nuevo) |

## Despliegue

Solo el central: reinicio por el workflow Deploy. Rollback: jar anterior, sin efectos en datos.
