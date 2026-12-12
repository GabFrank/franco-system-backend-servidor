# Red de convenios (#746) — pasar una deuda al flujo manual

Cuándo: la red se apaga (`convenio.red.enabled=false`) y hay deudas entre empresas vivas que se van a seguir
gestionando a mano, como antes de la red.

1. Las dos administraciones revisan `convenioMovimientosDeuda(deudaUuid)`: no puede quedar ningún movimiento
   INFORMADO, ANULACION_PENDIENTE ni DIFERENCIA. Si hay, se resuelven antes con la red encendida (conciliar,
   rechazar o anular).
2. Se apaga la red en las dos instancias.
3. Cada administración, en su sistema y con el rol CONVENIO ADMIN, corre
   `convenioDesvincularDeuda(uuid, motivo)` con el mismo motivo acordado.
   - En la deudora, la solicitud de pago pasa a COMPRA y se paga por las pantallas comunes.
   - En la acreedora, la cuenta del cliente-empresa queda como está y se cobra como cualquier cliente.
4. Se deja constancia del saldo acordado entre las dos (`convenioSaldoEmpresa`) antes de seguir a mano.

Una deuda pasada a manual no vuelve a la red: si se reactiva la red, se propone una deuda nueva por el saldo.
