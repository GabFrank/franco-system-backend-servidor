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

Ajustadas el 18/12 tras hablar Franco con Gabriel. Datos obligatorios para pedir un vale, **sin excepción**: documento,
teléfono, nacimiento, sexo, dirección, ciudad, ubicación del domicilio, foto de perfil y contacto de emergencia (nombre
y teléfono). El correo se puede cargar y es opcional. Se cargan **una sola vez**, sobre todo desde Mi cuenta; después
cada pedido va directo.

| Dato | Lo carga el funcionario | Lo corrige después |
|---|---|---|
| Dirección, ciudad, sexo | sí | el funcionario, cuando quiera |
| Ubicación | sí: **GPS** estando en la casa, o **marcándola en un mapa** | el funcionario, cuando quiera (mudanza) |
| Contacto de emergencia (nombre y teléfono) | sí | el funcionario, cuando quiera |
| Foto de perfil | sí, **con la cámara** en el momento | solo RRHH (legajo → «Cambiar foto») |
| Teléfono, nacimiento, correo | solo si están vacíos | RRHH |
| Documento | no: lo carga RRHH | RRHH |

Un nacimiento 31/12/1969 o 01/01/1970 cuenta como vacío.

Cargo, salario y fecha de ingreso no frenan el pedido.

Ubicación válida: **coordenadas**, del GPS o de un punto marcado en un mapa dentro de la app; el central arma el enlace.
Se guarda el **origen** (`GPS` o `MAPA`) y RRHH lo ve en el legajo. Desde el 18/12 no se pega un enlace de Google Maps.
El mapa es para quien completa sus datos fuera de su casa (por ejemplo, en la oficina el día de vales).

Foto de perfil: la del legajo (`rrhh.funcionario_documento`, tipo `FOTO_PERFIL`). El registro facial de marcación no
cuenta: es otro dato y lo tiene la mitad de bodega y casi nadie en farmacia.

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
  - `faltantes(Persona, boolean tieneUbicacion)`: códigos `DOCUMENTO`, `NACIMIENTO`, `SEXO`, `DIRECCION`, `TELEFONO`, `UBICACION`;
  - `etiqueta(codigo)`: el texto que se muestra;
  - `urlDeMaps(String)`: valida `https`, sin usuario ni puerto, y host `maps.app.goo.gl`, `goo.gl/maps`,
    `maps.google.com[.py|.br]` o `[www.]google.com[.py|.br]/maps`. Se compara el host y la ruta ya
    parseados y normalizados, no el texto: `/maps/../url?q=` y `/mapsfoo` no pasan. Un enlace que no se puede leer da un mensaje claro;
  - `urlDeCoordenadas(lat, lng)`: rango válido y distinto de (0,0) (`DistanciaMarcacion.tienePosicion`).
- `DashboardRrhhService.evaluarCompletitud` usa `faltantes` y le suma cargo, salario y fecha de ingreso:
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

### E1.5 — Ajustes del 18/12 (datos de Gabriel)

Sobre lo ya hecho en E1.1–E1.4 (las tres ramas). **Sin migración nueva**: la foto va en `rrhh.funcionario_documento` y el
contacto de emergencia en `personas.funcionario` (`V169.0`), las dos ya existen.

Central:
- `DatosFuncionario`: suma `CIUDAD`, `FOTO_PERFIL`, `EMERGENCIA_NOMBRE` y `EMERGENCIA_TELEFONO`; `faltantes` recibe además
  el funcionario y si tiene foto. `urlDeMaps` deja de usarse para guardar (se borra si no queda otro uso).
- `MisDatosMobile` suma `ciudad { id descripcion }` (Ciudad no tiene `nombre`), `email`, `contactoEmergenciaNombre`,
  `contactoEmergenciaTelefono` y `tieneFoto`. El input suma `ciudadId`, `email`, los dos de emergencia, `fotoBase64` y
  `precision`, y **pierde `ubicacionUrl`**: ninguna PWA publicada lo usa (la mutation no está en `develop`). Se borran con
  él `urlDeMaps`, la rama que lo guarda en `MisDatosService` y sus casos de test.
- `miFotoPerfilMobile: String` (data URI), query aparte: la foto propia, para mostrarla en Mi cuenta. No va dentro de
  `misDatosMobile`, que corre en Inicio y antes de cada vale. Las lecturas de documentos que existen exigen rol de RRHH.
- La descripción de `faltantes` en `rrhh-mobile.graphqls` suma los códigos nuevos.
- Foto: se guarda solo si no hay una `FOTO_PERFIL` sin anular («la corrige RRHH»). JPEG en base64 con tope de tamaño
  (≈1,5 MB) y validación de que sea imagen; mismo directorio y nombre que `saveFuncionarioDocumento`.
- Ciudad: debe existir (`general.ciudad`). Correo: formato válido, solo si está vacío (como el teléfono: es un dato de la
  cuenta, lo corrige RRHH). Se escribe `persona.email`, y solo si `persona.email` y `usuario.email` están vacíos; Mi cuenta
  muestra el que usa la cuenta. Teléfono de emergencia: entre 6 dígitos y 50 caracteres; nombre: no vacío, hasta 150
  (los topes de la base, `V169.0`, para no dar un error genérico).
- Orden: se valida todo antes de asignar nada (como hoy). El archivo de la foto se escribe al final, justo antes de insertar
  la fila, y se borra si el insert o el commit fallan. Errores de disco o de base64: mensaje fijo, el detalle al log.
- Foto, validación en este orden: largo del texto antes de decodificar; bytes de JPEG; ancho y alto leídos sin decodificar
  la imagen, con tope de 2000 px. Tipo y extensión (`image/jpeg`, `.jpg`) los fija el servidor, no el nombre que mande el
  cliente. Dos envíos simultáneos no dejan dos fotos: bloqueo por funcionario (`pg_advisory_xact_lock`) antes de mirar si
  ya hay una. Si RRHH anula la foto, el funcionario puede volver a sacarla. **Si ya hay foto, la que llega se ignora sin
  error** y se guarda el resto: un reenvío tras un corte de red no tiene que trabar el guardado. Se guarda con
  `mime_type='image/jpeg'`, `tamano_bytes`, nombre terminado en `.jpg` (el desktop arma la imagen con `mime_type`) y
  `observacion='CARGADA DESDE LA APP'`.
- Contacto de emergencia: `UPDATE` solo de esas dos columnas, para no reenviar el funcionario entero ni pisar lo que RRHH
  esté editando.
- Ubicación: el input suma `origenUbicacion` (`GPS`/`MAPA`) y `precision` (metros). Con `GPS` el central exige la precisión
  y rechaza más de 80 m, como la marcación; con `MAPA` no lleva precisión. Columna `origen` junto a la precisión. Se guarda en
  `rrhh.funcionario_ubicacion.precision_m` (columna nula en `V306.1`, que todavía no está en `develop`; en las bases locales
  donde ya corrió, `flyway repair`). El legajo muestra «tomada el …». No prueba que la persona esté en su casa: queda quién
  y cuándo la tomó. Al mudarse se pisa la anterior y la vieja va al log.
- Persona y funcionario se replican a las filiales (como cuando RRHH los edita en el desktop): no cambia nada del filial.
- `DashboardRrhhService`: «Legajos por completar» suma ciudad, foto y contacto de emergencia (pasa de 9 a 13 datos). Los
  ids con foto se leen de una vez, fuera del bucle, como la ubicación (`tipo='FOTO_PERFIL'` y no anulada).
- Tests: cada faltante nuevo, foto repetida rechazada (también dos a la vez), foto no imagen, grande o de dimensiones
  enormes rechazada, doble envío con foto guarda el resto, enlace pegado rechazado, precisión mayor a 80 m, ciudad inexistente, correo inválido o ya cargado.

PWA:
- **Mi cuenta → Mis datos**: el formulario muestra todos los datos (los que corrige RRHH, de solo lectura) y se guarda desde
  ahí. Ciudad: una lista para tocar, cargada una vez con `ciudadesSearch("")` (son 5 o 6 por instancia). Un campo de
  texto dejaba que el autocompletado de Chrome escribiera un nombre que no era de la lista y trababa **Guardar**.
- Un código de faltante que la PWA no conoce no frena el guardado (central más nuevo que la app).
- **Aviso al entrar**: si faltan datos, una tarjeta en Inicio «Completá tus datos para poder pedir vales» que lleva a Mi
  cuenta. No bloquea el resto de la app, y si la consulta falla (central viejo, o un usuario que no es funcionario) la
  tarjeta no aparece, sin aviso, e Inicio sigue igual.
- Ubicación: «Estoy en mi casa: usar mi ubicación» (GPS) o «Marcar en el mapa»: un mapa a pantalla completa (Leaflet y
  OpenStreetMap, como el desktop; cargado aparte, solo al abrirlo) que arranca en la sucursal del funcionario
  (`sucursal.localizacion`), con un buscador de OpenStreetMap (Nominatim, solo Paraguay, desde 3 letras y con espera
  entre búsquedas, como pide su política de uso) y un pin que se arrastra o se pone tocando. Se saca el campo para pegar
  el enlace. Se ve «Ver en el mapa» de lo ya cargado. Con la casa ya guardada dice «Ubicación guardada» y los botones
  aparecen con «Cambiar mi ubicación». Tomada bien, se avisa con un snack. El reloj del GPS no corre mientras el teléfono
  pide el permiso (antes se agotaba con el cartel abierto; vale también para la marcación).
- Foto: `<input type="file" accept="image/*" capture="user">` (cámara frontal, `core/dispositivo/imagen.ts`, reducida a
  ~800 px en JPEG). Una vez guardada, se muestra (`miFotoPerfilMobile`) y no se puede cambiar desde la app. ⚠️ `capture` en un navegador de PC abre
  el selector de archivos: es aceptable, el uso real es el teléfono.
- Pedir vale sin datos completos abre el mismo formulario con lo que falta, como hoy.
- vitest (también Inicio con la consulta fallida) y bloque 8 del plan manual actualizados.

Desktop:
- `manual-rrhh.component.ts`: la lista de datos obligatorios, y que sin foto de perfil el legajo muestra la del registro
  facial aunque «Legajos por completar» diga que falta.
- El legajo ya muestra foto, ciudad, correo y contacto de emergencia: sin cambios.

Activación: `VALE_EXIGIR_DATOS` sigue apagado al desplegar. Hoy casi nadie tiene foto ni contacto de
emergencia: se prende cuando la mayoría haya completado, mirando «Legajos por completar».

## E2 — Solo se pagan vales pedidos por la app

> **Cambio del 19/12 (Franco):** el desktop sigue creando vales y no se hace `VALE_SOLO_POR_APP` ni el bloqueo. De E2 se
> implementa solo **rechazar con motivo y avisar**; el origen visible y el monto menor quedan para después. El resto de esta
> sección, en lo que dependa del parámetro, no tiene efecto.

Implementado (`V307.1`, `rrhh.vale.motivo_rechazo`):

- `rechazarVale(id, motivo)`, rol RRHH GESTIONAR o APROBAR: solo un vale SOLICITADO; motivo obligatorio, hasta 200 letras. Anula
  con el camino de siempre (cancela su orden sin pagos) y guarda el motivo. ANULADO con motivo = rechazado.
- `confirmar`, `anular`, `rechazar` y `pagarValesMixto` toman el vale con `lockById`, y el lote en orden de id.
- Aviso `RRHH_VALE_RESULTADO` después del commit, solo al usuario de la persona del vale: al confirmar por caja, al concluir el
  pago de tesorería y al rechazar. Anular no avisa, ni un vale en especie.
- Retrocompatible: columna nula; desktop y PWA piden `motivoRechazo`, así que el central va primero en cada canal.

### E2.2 — Origen visible y monto menor

Sin migración: `rrhh.vale.monto_solicitado` existe desde E1, lo escribe solo `solicitarVale` y por eso marca que el vale vino de
la app. Los pedidos por la app antes de E1 no lo tienen y se ven como los del desktop.

**Reglas**

- Solo un vale SOLICITADO y pedido por la app. El monto nuevo es mayor a 0, no supera `monto_solicitado` y respeta los decimales
  de la moneda. Se puede volver a subir hasta lo pedido, para corregir un error de tipeo.
- `monto_solicitado` no cambia nunca: es lo que pidió el funcionario.
- Rol: RRHH APROBAR (decide cuánta plata sale).
- No se cambia si el vale ya figura en una liquidación o finiquito no anulado: ese documento guardó el monto anterior. Primero
  se anula o se vuelve a generar.
- Bajar el monto no avisa; avisa el pago, y dice los dos montos. Antes de eso se ve en la app.

**Fase 1 — Central**

- `type Vale` suma `montoSolicitado: Float` (nulo = no vino de la app). Mutation `cambiarMontoVale(id: ID!, monto: Float!): Vale`.
- `ValeService.cambiarMonto`: `lockById`, valida, cancela la orden sin pagos y guarda con `save`. Si la orden no está
  SOLICITADO ni CANCELADO, o tiene pagos vivos, no deja. El lock es la primera lectura del vale: el resolver no lo carga antes. `cancelarSolicitudSinPago` recibe el texto de la nota (hoy dice «se anulo el vale»). La orden nueva la emite
  `ValeTesoreriaService.asegurarSolicitud` al pagar, que ya lo hace si la encuentra CANCELADA.
- `confirmarVale` suma `monto: Float` opcional: el que tenía a la vista quien confirma. Si ya no coincide (tolerancia
  0,005), no confirma. Si no llega, como hoy, salvo que el monto se haya bajado: ahí pide actualizar, porque un desktop viejo
  muestra el monto anterior. En tesorería ya pasa: el pago tiene que cubrir el saldo exacto.
- `saveVale` de un vale pedido por la app: conserva funcionario, monto, moneda y estado; para el monto está
  `cambiarMontoVale`. La edición lee con lock, en un método transaccional del servicio.
- `solicitarVale` rechaza decimales que la moneda no tiene, con la misma validación.
- Aviso de pago: «Se pagó tu vale de X. Habías pedido Y.» si X es menor. El de rechazo
  nombra lo que pidió, no lo bajado. `ValeResultadoEvent` suma `montoSolicitado`.
- Tests: baja; sube hasta lo pedido; más de lo pedido; cero; con decimales en guaraníes; vale del desktop; vale ya pagado;
  orden viva cancelada; orden con pagos; vale en una liquidación o en un finiquito; vale en cuotas; pagar → anular pago → bajar → pagar → CONFIRMADO; confirmar con otro monto a la
  vista, con el mismo y sin él; `saveVale` campo por campo; texto del aviso; rol.

**Fase 2 — Desktop**

- Lista de Vales: chip **APP** junto al funcionario, y bajo el monto «Pidió 500.000» si se aprobó menos.
- Acción **Cambiar monto**, solo para un vale SOLICITADO pedido por la app y con rol APROBAR. Diálogo con lo pedido y el campo
  del monto. `confirmarVale` manda el monto a la vista. Manual de RRHH. Specs de permisos, tope y envío.
- «Imprimir recibo» recién con el vale pagado: antes se podía firmar un recibo con un monto que después baja.

**Fase 3 — PWA**

- Tarjeta del vale: «Pediste ₲ 500.000» si se aprobó menos. Test de render y plan de testeo manual.

**Orden:** central, después desktop y PWA (los dos piden `montoSolicitado`). Vuelta atrás: el central anterior ignora lo nuevo y
no hay nada que deshacer en la base; los clientes nuevos contra él no cargan la lista ni operan vales,
así que vuelven primero la PWA y el desktop.

| Dato | Escribe | Lee |
|---|---|---|
| `montoSolicitado` (GraphQL) | `solicitarVale`, desde E1 | lista del desktop, tarjeta de la PWA, aviso, tope de `cambiarMonto` |
| `cambiarMontoVale` | diálogo del desktop | — |
| `confirmarVale.monto` | diálogo «Confirmar vale» | `ValeService.confirmar` |

**Fuera:** filtro por origen en la lista; bajar el monto desde Caja Mayor o desde el celular; mostrar lo pedido en el legajo, en
Pagar Vale y en Aprobaciones de la PWA, que siguen mostrando el monto vigente. Tampoco cambia que se pueda anular el pago de un
vale que ya está en una liquidación.

**Pruebas de runtime:** por pantalla, bajar y pagar desde RRHH y desde Tesorería; pagar → anular pago → bajar → pagar; dos
sesiones a la vez, una bajando y otra pagando o confirmando; vale en un borrador; ver la tarjeta y el aviso en la app.

**Auditoría (paso 5, dos revisores independientes)**

| Hallazgo | Qué se hizo |
|---|---|
| La liquidación ya generada descontaría el monto anterior | `cambiarMonto` no deja, con test |
| Un desktop viejo confirma con el monto anterior a la vista | Si el monto se bajó, `confirmarVale` exige el monto |
| `saveVale` podía deshacer la baja | Conserva los cuatro campos y lee con lock |
| La cancelación de la orden no avisa si no pudo | `cambiarMonto` valida antes el estado de la orden |
| Guaraníes con decimales dejan la orden parcial | Misma validación al pedir |
| El rechazo después de bajar nombra otro monto | El aviso usa lo pedido |
| Recibo firmable antes de pagar | Se habilita con el vale pagado |

Lo planeado antes del cambio:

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
| `funcionario_ubicacion.url` | `guardarMisDatos` (PWA) | `faltantes`, Mi cuenta (PWA), legajo (desktop) |
| `funcionario_ubicacion.usuario_id/actualizado_en/precision_m` | `guardarMisDatos` | legajo («tomada el …»), auditoría |
| `persona.ciudad_id`, `persona.email` (E1.5) | `guardarMisDatos` (PWA), además de los de siempre | `faltantes`, Mi cuenta, legajo; el correo también la cuenta |
| `funcionario.contacto_emergencia_*` (E1.5) | `guardarMisDatos` (PWA), legajo (desktop) | `faltantes`, Mi cuenta, legajo |
| `funcionario_documento` `FOTO_PERFIL` (E1.5) | `guardarMisDatos` (PWA, solo si no hay), legajo (desktop) | `faltantes`, `miFotoPerfilMobile`, legajo |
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
- Legajo abierto en el desktop mientras el funcionario se actualiza: guardar reenvía la persona completa y puede pisar
  dirección o teléfono. Ya pasa hoy entre dos usuarios; no se resuelve acá. Desde E1.5 vale también para ciudad, correo y
  contacto de emergencia (los guardados del desktop y del filial solo escriben lo que viene con valor: no borran).
- Si `deploy.sh` toca el directorio de documentos del funcionario al desplegar.
- Si «Cambiar foto» del desktop anula la foto anterior o solo agrega otra.

## Decidido por Franco (17/12 y 18/12)

- Plan aprobado; se empieza por E1.
- Un teléfono ya cargado lo corrige RRHH; el sexo lo corrige el funcionario.
- 18/12: lista de datos de Gabriel (arriba). La ubicación también se puede marcar en un mapa (buscador de OpenStreetMap,
  sin satélite). Sexo sigue obligatorio; ciudad obligatoria; correo opcional; la foto la
  cambia solo RRHH; la ubicación solo por GPS y el funcionario la vuelve a tomar si se muda.
- 18/12, tras probar en el teléfono: la ciudad se elige de una lista; la foto en Mi cuenta arranca oculta; el mapa
  arranca en la ubicación aproximada del teléfono; al cambiar la ubicación no se guarda historial (la anterior va al
  log).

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

## Auditoría del ajuste E1.5 (paso 5, 18/12, dos revisores independientes)

Ninguno bloquea. Incorporado arriba: ciudad con `descripcion`; query aparte para que la app lea su foto; reenvío con foto no
traba el guardado; correo como dato de la cuenta (solo si está vacío); validación de la foto por tamaño, tipo y
dimensiones antes de decodificar, bloqueo por funcionario y archivo escrito al final; `UPDATE` solo del contacto de
emergencia, con los topes de la base; precisión del GPS guardada y con tope; tarjeta de Inicio que se oculta si la consulta
falla; `ubicacionUrl` fuera del input (ninguna PWA publicada lo usa); códigos de faltante desconocidos no frenan a la PWA.

## Auditoría del diff de E1 (paso 8, dos revisores independientes)

| Hallazgo | Qué se hizo |
|---|---|
| El documento identifica a la persona en todo el sistema | Sale del formulario: lo carga solo RRHH |
| Enlaces de `maps.google.com` fuera de Maps, o la portada sin lugar | Se rechazan, con test |
| Nacimiento reciente por error, que después solo corrige RRHH | Edad mínima de 14 años |
| Faltaban tests de la clave, de la persona de la sesión y de `crearConfirmado` | Agregados |
