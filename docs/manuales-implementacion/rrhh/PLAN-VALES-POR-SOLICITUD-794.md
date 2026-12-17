# Plan: vales solo por solicitud desde la app, con datos completos (#794)

Pedido de Gabriel (17/12/2026), definiciones de Franco en la issue. Tres entregas; cada una cierra y
se prueba sola, y la siguiente no empieza hasta que la anterior esté aprobada.

| Entrega | Qué deja funcionando | Repos |
|---|---|---|
| **E1** | Para pedir un vale hay que tener los datos completos, con la ubicación del domicilio | central → PWA → desktop |
| **E2** | Solo se pagan vales pedidos por la app (con parámetro, apagado al desplegar) | central → desktop → PWA |
| **E3** | Otras solicitudes (uniforme, constancia, permiso…) | plan propio al llegar |

Filial y `frc-mobile`: N/A. Ninguna tabla nueva se publica y `frc-mobile` no pide vales en `develop`.

## Lo que se verificó antes de planificar

- `solicitarValeMobile` ya existe y la PWA la usa. El vale nace **sin moneda** (`RrhhMobileService.solicitarVale`)
  y `ValeTesoreriaService.pagarValesMixto` rechaza los vales sin moneda.
- Nace también **sin usuario**, y `ValeService` firma con `vale.usuario` tanto el egreso de caja al confirmar como la
  reversa al anular: hoy quedan sin responsable.
- Un nacimiento vacío cargado desde el preregistro se guardó como 31/12/1969 (`new Date(null)`): figura cargado y es falso.
  Hay casos en producción.
- **RRHH hoy no recibe aviso** de un pedido: `V209.5` suspendió `RRHH_SOLICITUD` y `PERSONALIZADA`, y el envío
  usa `PERSONALIZADA`. Los pedidos se ven en RRHH → Vales filtrando por SOLICITADO.
- «Legajos por completar» evalúa 8 datos en `DashboardRrhhService.evaluarCompletitud`.
- El vale común nace en 1 cuota y se descuenta entero; la app dice «se descuenta en cuotas».
- `personas.persona` y `personas.funcionario` se replican a las filiales; el esquema `rrhh`, no.

## E1 — Datos completos y ubicación

### Reglas

Datos obligatorios: documento, nacimiento, sexo, dirección, teléfono y ubicación del domicilio.

| Dato | Lo carga el funcionario | Lo corrige después |
|---|---|---|
| Dirección, ubicación | sí | el funcionario, cuando quiera |
| Teléfono | solo si está vacío | RRHH |
| Sexo | sí | el funcionario |
| Documento | no: lo carga RRHH | RRHH |
| Nacimiento | solo si está vacío | RRHH |

Un nacimiento 31/12/1969 o 01/01/1970 cuenta como vacío.

Cargo, salario y fecha de ingreso no frenan el pedido.

Ubicación válida: coordenadas del GPS, o un enlace `https` de Google Maps. Del GPS, el central arma el enlace
y las coordenadas quedan ahí: no se guardan aparte porque nadie las leería.
El central **nunca abre** el enlace.

### E1.1 — Central: ubicación, regla y operaciones

Migración `V306.1__rrhh_funcionario_ubicacion.sql` (verificar el número contra `develop` antes de pushear):

```sql
CREATE TABLE IF NOT EXISTS rrhh.funcionario_ubicacion (
    id             BIGSERIAL PRIMARY KEY,
    funcionario_id BIGINT NOT NULL UNIQUE REFERENCES personas.funcionario(id),
    url            VARCHAR(2000) NOT NULL,
    usuario_id     BIGINT REFERENCES personas.usuario(id),
    actualizado_en TIMESTAMP NOT NULL DEFAULT now()
);
```

Aditiva y solo del central: sin espejo en filial. La versión anterior del central la ignora.

En la misma migración, para no perder el origen de los vales pedidos entre E1 y E2:

```sql
ALTER TABLE rrhh.vale ADD COLUMN IF NOT EXISTS monto_solicitado NUMERIC(18,2);
INSERT INTO rrhh.configuracion_rrhh (clave, valor, tipo, descripcion) VALUES
  ('VALE_EXIGIR_DATOS', 'false', 'BOOLEAN', 'Pedir vale por la app exige los datos del funcionario completos')
ON CONFLICT (clave) DO NOTHING;
```

- `domain/rrhh/FuncionarioUbicacion` + repository (`findByFuncionarioId`, ids con ubicación en una sola consulta).
- `service/rrhh/builder/DatosFuncionario` (puro, sin Spring):
  - `faltantesPropios(Persona, boolean tieneUbicacion)`: códigos `DOCUMENTO`, `NACIMIENTO`, `SEXO`, `DIRECCION`, `TELEFONO`, `UBICACION`;
  - `etiqueta(codigo)`: el texto que se muestra;
  - `urlDeMaps(String)`: valida `https`, sin usuario ni puerto, y host `maps.app.goo.gl`, `goo.gl/maps`,
    `maps.google.com[.py|.br]` o `[www.]google.com[.py|.br]/maps`. Se compara el host y la ruta ya
    parseados y normalizados, no el texto: `/maps/../url?q=` y `/mapsfoo` no pasan. Un enlace que no se puede leer da un mensaje claro;
  - `urlDeCoordenadas(lat, lng)`: rango válido y distinto de (0,0) (`DistanciaMarcacion.tienePosicion`).
- `DashboardRrhhService.evaluarCompletitud` usa `faltantesPropios` y le suma cargo, salario y fecha de ingreso:
  pasa de 8 a 9 datos. Los ids con ubicación se leen una vez, fuera del bucle.
- `RrhhMobileService` (la persona sale siempre de la sesión, por `miId()`):
  - `misDatos`: los seis datos y la lista `faltantes`;
  - `guardarMisDatos`: solo toca lo que viene; rechaza cambiar un dato que ya está cargado y corrige RRHH, pero **acepta el
    mismo valor** (nacimiento por día): si no, reintentar tras un corte quedaría trabado;
  - valida antes de asignar:
    nacimiento en el pasado, sexo `M`/`F`, teléfono con al menos 6 dígitos;
  - guarda persona con `PersonaService.save` (normaliza) y la ubicación con `ON CONFLICT (funcionario_id) DO UPDATE`, en la
    misma transacción.

GraphQL (`rrhh-mobile.graphqls`, solo agrega):

```graphql
type MisDatosMobile {
    documento: String
    nacimiento: String        # yyyy-MM-dd
    sexo: String
    direccion: String
    telefono: String
    ubicacionUrl: String
    faltantes: [String!]!
}
input MisDatosMobileInput {
    nacimiento: String
    sexo: String
    direccion: String
    telefono: String
    ubicacionUrl: String
    latitud: Float
    longitud: Float
}
extend type Query    { misDatosMobile: MisDatosMobile! }
extend type Mutation { guardarMisDatosMobile(input: MisDatosMobileInput!): MisDatosMobile! }
```

En `funcionario-rrhh.graphqls`, para el legajo: `funcionarioUbicacionUrl(funcionarioId: ID!): String`, con `seg.requireVer()`.

Tests: `DatosFuncionarioTest` (cada faltante; enlaces válidos e inválidos, entre ellos `http`, `google.com.otro.com`,
`https://google.com@otro.com`, `javascript:`, `/maps/../url` y texto sin enlace; coordenadas fuera de rango y (0,0)), `RrhhMobileDatosTest` (no pisa lo
que no viene, doble envío idéntico, nacimiento 1969 editable, usa la persona de la sesión), `DashboardRrhhIncompletosTest`.

### E1.2 — Central: el pedido de vale

`RrhhMobileService.solicitarVale`:

- con `VALE_EXIGIR_DATOS` activo, rechaza si hay faltantes: «Para pedir un vale completá: Teléfono, Ubicación del domicilio»;
- moneda: `monedaService.guarani()`; usuario: el de la sesión; `monto_solicitado`: lo pedido;
- `claveIdempotencia: String` opcional con `AltaIdempotenteService` (ya la usa `crearValeParaPago`): un pedido repetido por un
  corte de red no crea dos vales;
- motivo inexistente o inactivo → rechaza. Sin motivo se sigue aceptando: una PWA sin actualizar no lo manda.

`ValeService.confirmar`, `crearConfirmado` y `anular` reciben del resolver el usuario de la sesión y firman con él el egreso y
la reversa. No se usa `autorizadoPorId`, que lo manda el cliente y puede faltar. No cambia permisos; sí el responsable que
muestra el reporte de movimientos de caja.

Tests (fallan con el código viejo): `SolicitarValeMobileTest` — parámetro activo y sin ubicación rechaza y no guarda; apagado,
no; guarda en guaraníes; motivo inactivo rechaza; misma clave, un solo vale. Firma de caja al confirmar y al anular en
`ValeServiceConfirmarTest`; se adaptan `ValeCuotasTest` y `ContraAsientoRrhhTest`.

**Por qué un parámetro:** al desplegar, nadie tiene ubicación cargada. Sin él, el central nuevo frenaría todos los pedidos hasta
que cada teléfono reciba la PWA nueva, que se puede postergar 2 h. También es la salida rápida si algo falla.

### E1.3 — PWA: formulario y pedido

Rama `feature/rrhh-vale-datos-completos`, desde `develop`.

- `datos-dialog.component.ts` en `pages/mi-trabajo`: un solo formulario con dos usos: solo lo que falta (al pedir el vale) o
  todo lo editable (Mi cuenta → Mis datos → «Editar»).
- Ubicación: «Estoy en mi casa: usar mi ubicación» con `GeoService.posicionActual`, o pegar el enlace. Google Maps
  comparte texto con el enlace adentro: se toma solo el enlace. «Ver en el mapa» es un enlace normal en pestaña nueva.
- Al tocar «Solicitar vale»: consulta `misDatosMobile`; con faltantes abre el formulario y al guardar sigue con el pedido.
  Lo abre aunque `VALE_EXIGIR_DATOS` esté apagado: así la gente completa sus datos antes de que el central empiece a exigirlos.
  Si la consulta falla, lo dice y no abre ninguno de los dos. Reintentar el mismo pedido usa la misma clave.
- El pedido suma **motivo** (obligatorio, de `motivosValeActivos`; el modelo `MotivoVale` suma `nombre`) y corrige el texto: «Se descuenta entero de tu próxima
  liquidación, salvo que RRHH lo pase a cuotas».
- Mi cuenta muestra también dirección, sexo y ubicación. Se actualiza el comentario que dice que son de solo lectura.
- Tests vitest: abre el formulario solo con lo que falta; completo va directo; GPS denegado deja pegar el enlace; saca el
  enlace del texto compartido; consulta fallida no abre el pedido.
- Bloque 8 de `PLAN_TESTEO_MANUAL.md` y `docs/modulos/mis-rrhh-y-finanzas.md`.

### E1.4 — Desktop: ver la ubicación en el legajo

Rama `feature/rrhh-vale-datos-completos`, desde `develop`.

- Legajo → Información general: «Domicilio en el mapa» con botón **Ver en Google Maps**, o «Sin cargar». Solo lectura.
  Si la consulta falla (central viejo), el legajo abre igual, sin el dato.
- `manual-rrhh.component.ts`: los legajos por completar también miran la ubicación.
- Test Karma del bloque: con enlace, sin enlace y con error.

## E2 — Solo se pagan vales pedidos por la app

- Migración (número siguiente): `rrhh.vale.motivo_rechazo` nula y el parámetro `VALE_SOLO_POR_APP` = `false`.
- `monto_solicitado` (desde E1) lo escribe solo `solicitarVale` y por eso **marca que el vale vino de la app**. GraphQL expone
  `montoSolicitado` y `pedidoPorApp`.
- Con el parámetro activo se rechaza **crear** un vale en dinero por `saveVale` (también con un id que no existe),
  `crearValeConfirmado` y `crearValeParaPago`.
- **`saveVale` también edita, así que cerrar la creación no alcanza.** Con o sin parámetro: no cambia el estado y no edita un vale
  anulado o descontado. Con el parámetro activo, en un vale en dinero que no vino de la app no cambia el funcionario ni sube el monto.
- Con eso, confirmar y pagar no necesitan control propio: todo vale pagable vino de la app o es anterior a la regla, que se
  paga igual por definición. Un test por cada camino lo fija.
- Vale de la app: no cambia el funcionario y el monto no supera `monto_solicitado`.
- **Bajar el monto con una orden de pago viva:** al anular un pago, el vale conserva su `SolicitudPago` con el total anterior;
  pagar el monto nuevo la dejaría parcial y el vale sin descontar, con la plata ya entregada. Al cambiar el monto se cancela la
  orden sin pagos (`cancelarSolicitudSinPago`) y se emite otra. Test: pagar → anular pago → bajar monto → pagar → CONFIRMADO.
- `confirmar`, `anular`, pagar y editar toman el vale con `lockById`: rechazar y pagar a la vez no puede dejar un vale anulado
  con la plata afuera.
- Rechazar = anular con motivo: se reutiliza `ANULADO`, sin estado nuevo en el enum de los tres clientes.
- Aviso al funcionario al pagarse o rechazarse, después del commit: tipo nuevo `RRHH_VALE_RESULTADO`, dirigido solo a él. El de
  los aprobadores sigue suspendido (#239).
- Desktop: «Nuevo vale» de RRHH queda solo para especie y «Nuevo Vale» de Caja Mayor se oculta, con la explicación; columna
  «Pedido por app»; **pantalla nueva para aprobar un monto menor** (hoy la lista no edita); rechazar con motivo. PWA: motivo del
  rechazo y monto aprobado si es menor.
- Se activa por empresa, desde Configuración de RRHH.

Se detalla por archivo antes de empezarla.

## Datos nuevos: quién escribe y quién lee

| Dato | Escribe | Lee |
|---|---|---|
| `funcionario_ubicacion.url` | `guardarMisDatos` (PWA) | `faltantesPropios`, Mi cuenta (PWA), legajo (desktop) |
| `funcionario_ubicacion.usuario_id/actualizado_en` | `guardarMisDatos` | auditoría, por SQL |
| `VALE_EXIGIR_DATOS` | Configuración de RRHH | `solicitarVale` |
| `vale.monto_solicitado` | `solicitarVale`, desde E1 | **recién en E2**: tope de `saveVale`, `pedidoPorApp`, desktop, PWA |
| `vale.motivo_rechazo` (E2) | anular con motivo | PWA y lista del desktop |
| `VALE_SOLO_POR_APP` (E2) | Configuración de RRHH | los tres caminos de alta; desktop |

`persona.direccion` tiene otros escritores (consulta de RUC, filial): puede dejar de coincidir con el mapa. La usan facturas a
extranjeros y el recibo de sueldo; teléfono y sexo no viajan a SIFEN.

## Orden y vuelta atrás

1. PRs hacia `develop`: central, después PWA y desktop. Por canal: central desplegado primero.
2. Con la PWA nueva en los teléfonos, activar `VALE_EXIGIR_DATOS`.
3. El día del despliegue «Legajos por completar» marca a todos, porque nadie tiene ubicación. Avisar a RRHH.
4. Vuelta atrás: apagar el parámetro. Si hay que volver el central, el anterior ignora lo nuevo, pero la PWA nueva no puede pedir
   vales hasta volverla también; mientras tanto RRHH los carga en el desktop.

## Pruebas de runtime de E1

Central 8081, PWA 4300 y desktop contra base local. Por pantalla: datos completos; faltan dos; faltan todos; GPS aceptado,
denegado y poco preciso; enlace corto, largo, ajeno y texto compartido; pagar desde Caja Mayor el
vale pedido; confirmarlo desde RRHH y ver el responsable en la caja; legajo con y sin ubicación. GPS y pegado en un iPhone.

## Sin verificar

- Si algún vale de prueba pedido por la app existe en alpha: con E1 no cambia, sigue sin moneda.
- Formato exacto que comparte Google Maps en iPhone: se mira en el teléfono antes de cerrar E1.3.
- Legajo abierto en el desktop mientras el funcionario se actualiza: guardar reenvía la persona completa y puede pisar
  dirección o teléfono. Ya pasa hoy entre dos usuarios; no se resuelve acá.

## Decidido por Franco (17/12)

- Plan aprobado; se empieza por E1.
- Un teléfono ya cargado lo corrige RRHH; el sexo lo corrige el funcionario.

## Auditoría del plan (paso 5, dos revisores independientes)

| Hallazgo | Qué se hizo |
|---|---|
| Bajar el monto con orden de pago viva deja plata sin descontar | E2: cancelar y emitir otra, con test |
| Cerrar la creación no alcanza: `saveVale` edita y cambia estado | E2 corregida |
| Rechazar y pagar a la vez | E2: `lockById` |
| La reversa también la firma `vale.usuario` | E1.2: firma la sesión en las dos |
| Reintento de datos trabado; pedido de vale duplicado | E1.1 y E1.2: mismo valor aceptado; clave de idempotencia |
| El central nuevo frena a todos hasta actualizar la PWA | Parámetro `VALE_EXIGIR_DATOS` |
| Nacimiento falso de 1969 | Cuenta como vacío |
| El origen de los vales de E1 se perdía | `monto_solicitado` pasa a E1 |
| Enlace que sale de `/maps` al normalizarse | Se normaliza antes de validar |
| Sin pantalla para aprobar un monto menor | Agregada a E2 |
| RRHH SUCURSAL no ve la ubicación | Se deja así: la issue dice RRHH |

## Auditoría del diff de E1 (paso 8, dos revisores independientes)

| Hallazgo | Qué se hizo |
|---|---|
| El documento identifica a la persona en todo el sistema | Sale del formulario: lo carga solo RRHH |
| Enlaces de `maps.google.com` fuera de Maps, o la portada sin lugar | Se rechazan, con test |
| Nacimiento reciente por error, que después solo corrige RRHH | Edad mínima de 14 años |
| Faltaban tests de la clave, de la persona de la sesión y de `crearConfirmado` | Agregados |
