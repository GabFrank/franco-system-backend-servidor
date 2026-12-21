# Notificaciones push por cargo (con rol opcional)

Fecha: 2026-12-21 · Repos: central (`franco-system-backend-servidor`) y desktop (`frc-sistemas-integrados-angular`) · Relacionada: #239

## Para qué

Hoy los avisos automáticos eligen destinatarios por **rol**, y un rol es un permiso, no un puesto: así un retiro le llegaba a 37 personas y en agosto se suspendieron los 20 tipos de aviso (#239). Se quiere que RRHH, desde la lista de Cargos, diga **qué avisos recibe cada cargo**, opcionalmente exigiendo además un rol. Cuando RRHH crea un cargo nuevo ya le puede asignar los avisos.

## Regla

Una línea de configuración = (cargo, tipo de notificación, rol opcional).

- Recibe el aviso el usuario cuyo funcionario **activo** tiene ese cargo en el legajo (`personas.funcionario.cargo_id`, unido por `persona_id` con `personas.usuario`) **y**, si la línea tiene rol, además tiene ese rol (`usuario_role`).
- Sin rol en la línea: todos los que tengan el cargo.
- Si un tipo tiene **al menos una línea**, sus destinatarios salen **solo** de la configuración por cargo (los roles viejos dejan de contar para ese tipo) y el tipo **se envía aunque esté suspendido** en `notificacion_tipo_estado`. Si no tiene ninguna línea, todo sigue como hoy.
- Las preferencias del usuario (apagar un tipo) se siguen respetando: ya las aplica `resolveUsuariosBandeja`.

## Qué no se toca (anti-objetivos)

- **Notificaciones personales**: `GASTO`, `VENTA_CREDITO_CLIENTE`, `LOGIN`, `NUEVO_DISPOSITIVO`, `RRHH_VALE_RESULTADO`, `PERSONALIZADA`/`MANUAL`/`SISTEMA`/`GENERAL`. No figuran en el catálogo y el central rechaza configurarlas. Sus envíos no pasan por los resolvedores que se tocan.
- No cambia el diálogo de Editar cargo ni el envío manual.
- Sin filtro por sucursal en esta versión.
- Sin PR ni push hasta que Diego lo pida.

## Enfoques considerados

1. **Elegido — en los resolvedores de destinatarios.** `NotificationRoleService.getUserIdsByRoles` (11 llamadas) y `NotificacionPreferenciaService.obtenerUsuariosPorTipoNotificacion` (4 llamadas) pasan a consultar primero la configuración por cargo del tipo. Cada aviso sigue por su camino; los personales no pasan por ahí. El interruptor de `enqueue` deja pasar un tipo suspendido si tiene configuración por cargo.
2. Descartado — reemplazar destinatarios en `enqueue`: varios avisos cortan antes si el rol no devuelve a nadie, y ahí ya no se distingue un aviso de uno personal.
3. Descartado — tocar cada aviso por separado: ~15 lugares, fácil olvidar uno.

Desktop: acción «Notificaciones» en el menú ⋮ de la lista de Cargos (no dentro de Editar cargo, que es chico y es otra cosa).

## Central

- Migración `V309.3__notificacion_cargo.sql`: tabla `configuraciones.notificacion_cargo` (id, cargo_id FK `empresarial.cargo` ON DELETE CASCADE, tipo_notificacion varchar(100), role_id FK `personas.role` nullable, creado_en, usuario_id). Unicidad (cargo, tipo, rol) con índice que trate el rol nulo como un valor (`COALESCE(role_id, 0)`). Índice por tipo. Solo vive en el central (el envío es del central): no se registra en replicación.
- Catálogo fijo en Java de tipos asignables con nombre legible (RETIRO, VENTA_TRANSFERENCIA, FACTURA_ALTO_VALOR, DIFERENCIA_MALETIN, COTIZACION_ACTUALIZADA, VENTA_STOCK_CRITICO, AJUSTE_STOCK, AJUSTE_COSTO, PRODUCTO_CREADO, PRECIO_ACTUALIZADO, TRANSFERENCIA_INICIADA, CAMBIO_SUCURSAL_PRE_TRANSFERENCIA, INVENTARIO_INICIADO, RRHH_ALERTA, RRHH_SOLICITUD).
- Servicio `NotificacionCargoService`: `tieneConfiguracion(tipo)`, `usuariosPorTipo(tipo)` (una consulta), alta/baja con validaciones (tipo del catálogo, cargo existente, sin duplicado).
- Resolvedores: `getUserIdsByRoles` recibe el tipo (nueva sobrecarga `getUserIdsParaTipo(tipo, rolesPorDefecto)`; se cambian las 11 llamadas). `obtenerUsuariosPorTipoNotificacion` consulta primero la configuración por cargo.
- `COTIZACION_ACTUALIZADA` hoy sale a todas las sesiones (`CambioGraphQL`): con configuración, sale a los del cargo; sin ella, igual que hoy (suspendida).
- `enqueue` y `enviarAlertaTipo`/suspensión: activo = `estaActivo(tipo) || tieneConfiguracion(tipo)`.
- GraphQL: `tiposNotificacionAsignables`, `notificacionesPorCargo(cargoId)`, `agregarNotificacionCargo(cargoId, tipo, roleId)`, `quitarNotificacionCargo(id)`. Lectura y escritura con `RRHH GESTIONAR`.
- Tests: resolvedor (cargo sin rol, cargo+rol, funcionario inactivo, tipo sin configuración = comportamiento viejo), suspensión, validaciones de alta.

## Desktop

- Menú ⋮ de la lista de Cargos: «Notificaciones» abre un diálogo con la tabla (tipo legible, rol o «Cualquier rol», Quitar).
- «Agregar»: buscador genérico (`SearchListDialog`, multiple) con los tipos asignables, luego elegir rol opcional (buscador de roles con opción «Sin rol»). Se crea una línea por tipo elegido.
- Va después del central (las queries nuevas no existen en servidores viejos).

## Dato a tener en cuenta

En bodega3 (copia de prod) solo 2 de 156 funcionarios activos tienen cargo. Hasta que RRHH complete los legajos, un aviso configurado por cargo le llega a muy poca gente. No se resuelve con código.

## Decisiones tomadas por mí (corregibles)

- Funcionario inactivo no recibe.
- Borrar un cargo borra su configuración (CASCADE), aunque `deleteCargo` ya impide borrar cargos con funcionarios.
- Las 20 filas de suspensión no se modifican: la configuración por cargo las "salta", así quitar todas las líneas de un tipo lo vuelve a dejar suspendido.
