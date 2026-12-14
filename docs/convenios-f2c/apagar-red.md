# Red de convenios: apagar con compensaciones (#746 F2c)

## Antes de apagar (lo normal)
1. En las dos empresas: `convenioCompensacionesPendientes` (GraphQL) o
   `select uuid, estado, rol_propio from convenio.compensacion where estado in ('PROPUESTO','RETIRO_PENDIENTE','CONFIRMADO','DESCUADRE','ANULACION_PENDIENTE');`
2. Resolver cada una con la red encendida: confirmar o rechazar (árbitra), retirar (proponente), aplicar (CONFIRMADO con error) o anular.
3. Recién con la lista vacía en las dos, poner `convenio.red.enabled=false`.

## Si se apagó igual (emergencia)
- Las deudas de esas compensaciones quedan congeladas (no se pagan ni se pasan a manual): así nadie paga dos veces.
- No hay liberación local: una base no sabe qué hizo la otra con la red apagada.
- Permitido con la red apagada: `convenioAplicarCompensacion` en una CONFIRMADO con error (completa lo ya acordado).
- Al arrancar con la red apagada, el log deja `CONVENIO_COMP_PENDIENTES_RED_APAGADA` con la lista.
- Para destrabar: encender la red (aunque sea un rato), dejar que se entreguen los mensajes guardados en la bandeja y resolver por el flujo normal.

## Reversión manual (solo para el rollback de base, coordinada en las dos empresas, mismo uuid)
Por cada ítem aplicado y no revertido de la compensación, en la misma transacción:
- Acreedora: movimiento de cuenta del cliente AJUSTE_POSITIVO por `monto_gs_asentado` (con la cotización del PAGO original).
- Deudora: `monto_pagado -= monto_pagado_aplicado` en la solicitud de pago y su estado recalculado (PARCIAL si queda algo pagado; si no, el previo).
- `update convenio.compensacion_item set revertido_en = now() where id = ...;`
- `update convenio.compensacion set estado = 'ANULADO', revertido_en = now() where id = ...;` y un evento «reversión manual por rollback».
Después: revertir el PR y correr `rollback-V300.6.sql`.
