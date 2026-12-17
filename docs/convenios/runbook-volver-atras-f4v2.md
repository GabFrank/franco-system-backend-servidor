# Runbook — volver atrás la F4 v2 (red venta por venta, V300.8)

Se usa si después del despliegue hay que sacar la red venta por venta. Es **bilateral**: se hace en las dos empresas del par.

## 1. Apagar (sin tocar la base)
1. En las dos empresas: `convenio.red.enabled=false` y `rrhh.liquidacion.auto-aprobar.enabled=false`; reiniciar el central.
   Con la red apagada no se emiten ni se reciben mensajes; lo encolado queda en `convenio.bandeja_salida` y sale al prender.
2. Si el problema es solo de un par: `convenio.empresa_par.activo = false` en las dos.
Muchas veces alcanza con esto. Lo que sigue es solo para quitar las tablas.

## 2. Dejar la base sin nada vigente (en las dos)
- Liquidaciones mensuales o finales con renglones «COMPRAS EN …» o «REINTEGRO COMPRAS EN …» que no estén anuladas: rearmarlas sin la red o anularlas.
- Descuento manual (Farmacia) ya hecho: revertirlo.
- Cierres de período CONFIRMADO (con deuda entre empresas): anular la deuda de común acuerdo (F2a) antes.
- Control: `select count(*) from convenio.venta_red_descuento where vigente;` y `select count(*) from convenio.cierre_periodo where estado = 'CONFIRMADO';` → 0.

## 3. Correr `docs/convenios/rollback-V300.8.sql` en cada base
- Aborta con un mensaje claro si queda algo del punto 2.
- No borra datos: renombra las tablas con `_rb_<fecha>` (con índices y secuencias) y les quita las FK.
- Se puede correr dos veces. Después se puede volver a aplicar V300.8 (probado el 10/12 en una copia de la base IT).
- Después, desplegar la versión anterior del central (sin F4 v2) y marcar V300.8 como no aplicada en `flyway_schema_history` si se va a volver a desplegar.

## 4. Recuperar
Las ventas de la red quedan en `convenio.venta_red_rb_<fecha>`: sirven para armar a mano el descuento del período o la deuda entre empresas.
