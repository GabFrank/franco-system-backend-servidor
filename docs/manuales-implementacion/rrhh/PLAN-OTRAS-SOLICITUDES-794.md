# Plan: otras solicitudes del funcionario desde la app (#794, F3)

Estado: **aprobado por Franco el 20/12/2026**, auditado por dos revisores.

## Qué se quiere

Que el funcionario pida desde la app uniforme, constancia de trabajo, permiso, cambio de horario, reclamo de
marcación u «otro»; que RRHH lo responda desde el desktop; y que el funcionario lea la respuesta. No mueve plata.

## Lo que se verificó antes de planificar (develop, 20/12/2026)

- No hay tabla ni pantalla para esto. El menú ya tiene «Solicitudes de funcionarios», que es el pre-registro de altas:
  la bandeja nueva necesita otro nombre.
- La bandeja de recuperación de contraseñas (`list-solicitud-recuperacion`) ya resuelve lista paginada por estado con
  aprobar y rechazar: es el molde del desktop.
- El aviso al funcionario se copia de `ValeResultadoEvent` → `RrhhNotificationListener` (después del commit,
  `REQUIRES_NEW`).
- Los avisos **a RRHH** están suspendidos desde `V209.5` (#239). Reactivar `RRHH_SOLICITUD` no alcanza:
  `notificarAprobadores` los manda como `PERSONALIZADA`, el interruptor del envío manual. RRHH se entera mirando la bandeja.
- `VacacionPeriodo` no llega a la app: `misVacacionesMobile` trae el saldo por año, no los pedidos. Hoy el funcionario
  pide vacaciones y nunca ve si se aprobaron.
- `PenalizacionService.generarPenalizacionesAuto` busca justificativos por **jornada** (`findByJornada`), no por fecha.
  El diálogo de justificativos del desktop no manda la jornada en un alta y ningún cliente usa `justificarJornada`: un
  justificativo cargado a mano no evita la penalización por tardanza. En la asistencia sí vale, porque ahí se mira por fecha.

## Reglas

1. La persona sale de la sesión (`miId()`), nunca de un id que mande la app.
2. Tipos: `UNIFORME`, `CONSTANCIA_TRABAJO`, `PERMISO`, `CAMBIO_HORARIO`, `RECLAMO_MARCACION`, `OTRO`.
3. Detalle obligatorio, hasta 500 letras. Fechas: `PERMISO` exige desde y hasta (hasta no anterior a desde; se aceptan
   pasadas); `RECLAMO_MARCACION` exige el día, que no puede ser futuro; `CAMBIO_HORARIO` exige desde cuándo. En los
   demás tipos, una fecha que llegue se rechaza.
4. Estados: `PENDIENTE` → `APROBADA` o `RECHAZADA`. Una resuelta no se vuelve a resolver ni se edita.
5. Responde quien tenga RRHH GESTIONAR o RRHH APROBAR, como el rechazo de vales. Rechazar exige respuesta; al aprobar es
   opcional («pasá a retirarla el lunes»). Hasta 500 letras. Queda quién y cuándo.
6. Ver la bandeja: RRHH VER, GESTIONAR o APROBAR. Quien solo liquida, paga o configura no entra, ni RRHH SUCURSAL: un
   permiso puede traer un motivo médico.
7. Un pedido igual (mismo tipo, detalle sin espacios sobrantes y fechas, nulas incluidas) que sigue pendiente no se carga
   de nuevo: se devuelve el existente. Antes de buscar se toma `BloqueoTransaccionalService` por funcionario, para que dos
   pedidos simultáneos no pasen los dos.
8. No exige los datos completos: esa regla es de los vales.
9. Aprobar **no** toca horarios, marcaciones, justificativos ni liquidaciones. Al aprobar un permiso, un cambio de horario
   o un reclamo, el diálogo lo dice y nombra la pantalla donde se hace el cambio. No se crea el justificativo solo: el
   tipo decide si descuenta sueldo y lo elige RRHH.
10. Nadie responde su propio pedido, salvo ADMIN. Quién respondió sale de la sesión.
11. Un funcionario inactivo no puede pedir.
12. El aviso no dice tipo, resultado ni respuesta: «RRHH respondió tu pedido. Miralo en Mi trabajo.» Se ve con el teléfono
    bloqueado.

## Fases

### Fase 0 — Central: el justificativo evita la penalización
`generarPenalizacionesAuto` mira también los justificativos del funcionario en esa fecha (`findByFuncionarioIdAndFecha`, ya
existe). Va en su propia rama y PR porque cambia lo que se descuenta. No toca las penalizaciones ya generadas. Test: un
justificativo por fecha de un tipo que evita penalización la frena; uno que no la evita, no.

### Fase 1 — Central
- `V310.1__rrhh_solicitud_funcionario.sql`: tabla `rrhh.solicitud_funcionario` (`funcionario_id`, `tipo`, `detalle`,
  `fecha_desde`, `fecha_hasta`, `estado`, `respuesta`, `resuelto_por_id`, `resuelto_en`, `creado_en`) e índices por
  funcionario y por estado. Esquema `rrhh`: no se replica. Sin parámetros.
- Entidad, dos enums (Java y `.graphqls`), repositorio y `SolicitudFuncionarioService` (`crear`, `mias`, `page`,
  `responder` con lock de la fila como primera lectura).
- Enums `SolicitudFuncionarioTipo` y `SolicitudFuncionarioEstado`, con el mismo nombre en Java y en el esquema (así los
  compara `SchemaEnumsSincronizadosTest`), y `SolicitudFuncionarioPage`.
- `funcionarioDe` (por persona, no por `funcionario.usuario_id`) se comparte desde `RrhhMobileService`.
- GraphQL, en un archivo propio:
  - `misSolicitudesMobile(page, size)` y `crearSolicitudMobile(input)`: lo propio.
  - `solicitudesFuncionario(estado, tipo, page, size)`: bandeja, pendientes primero las más viejas.
  - `responderSolicitudFuncionario(id, aprobar, respuesta)`.
  - `misVacacionPeriodosMobile`: los pedidos de vacaciones propios.
- `SolicitudResultadoEvent` y aviso `RRHH_SOLICITUD_RESULTADO`, solo al dueño, con destino `/mi-trabajo` (regla 12).

### Fase 2 — Desktop
- RRHH → «Pedidos de funcionarios», con `app-generic-list` y `PaginacionLista`: filtros de estado (abre en Pendientes) y
  tipo; columnas fecha, funcionario, tipo, detalle, fechas, estado, respuesta y quién respondió.
- Aprobar y rechazar con `MotivoDialogComponent`, que suma opciones `opcional`, `maximo` y `sinMayusculas`; sin ellas se
  comporta como hoy. Botones solo con GESTIONAR o APROBAR.
- Menú e ingreso a la pantalla con los mismos roles de la regla 6 más ADMIN.
- Manual de RRHH del sistema.

### Fase 3 — PWA
- Quinta pestaña «Solicitudes» en Mi trabajo, con botón «Nueva solicitud»: tipo, detalle y las fechas que ese tipo pide.
- Cada tarjeta: tipo, fecha, estado, detalle y «**Respuesta:** …» a todo el ancho.
- Pestaña Vacaciones: debajo del saldo, los pedidos con su estado. Va en una consulta aparte: si falla, el saldo se ve igual.
- Aviso `RRHH_SOLICITUD_RESULTADO` en los textos de Notificaciones y en `TIPOS_SIN_COMENTARIOS`.
- Estados nuevos en `estado-registry.ts`; paginado de la pestaña (`TAMANO_PAGINA`, `cargarMas`). Casos 8.1 (cinco pestañas)
  y 8.14 del plan de testeo.

## Fuera de alcance
- Vales y vacaciones siguen en sus pestañas; no se mezclan en una sola lista.
- Constancia en PDF: RRHH la prepara como hoy.
- Responder desde el celular, adjuntar fotos, cancelar un pedido propio y contador de pendientes en el menú.
- Aviso a RRHH cuando entra un pedido: depende de #239.
- Rechazar vacaciones con motivo: hoy no existe y es otro flujo.

## Orden y vuelta atrás
Central primero por canal: con un central viejo fallan solo la pestaña Solicitudes y la bandeja del desktop. La tabla queda si se vuelve
atrás; la versión anterior la ignora.

## Pruebas de runtime
Por pantalla, con RICHARD en la app y MR en el desktop:
1. Pedir uno de cada tipo; sin detalle, con «hasta» anterior y con reclamo futuro no deja.
2. Doble toque, repetir el mismo pedido y dos peticiones en paralelo: uno solo.
3. Aprobar con y sin respuesta; rechazar sin respuesta no deja. El aviso llega solo a RICHARD y no dice el contenido.
4. Dos sesiones con la misma pendiente: la segunda respuesta se rechaza.
5. RICHARD, sin rol, no ve la bandeja ni puede responder; otro funcionario no ve los pedidos de RICHARD. Un
   usuario de RRHH sin ADMIN no responde el suyo; con solo RRHH PAGAR no ve la bandeja.
6. Pedido de vacaciones: se ve en la app y cambia al aprobarlo.
7. Cinco pestañas a 360 px de ancho.
