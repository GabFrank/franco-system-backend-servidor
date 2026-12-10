-- Issue #718: un envio tomado por el despacho (EN_PROCESO) quedaba asi para
-- siempre si el central se reiniciaba o tiraba una excepcion en plena tanda.
-- tomado_en guarda cuando se tomo, para que un job lo devuelva a PENDIENTE
-- pasado un tiempo.
ALTER TABLE configuraciones.notificacion_envio_log
    ADD COLUMN IF NOT EXISTS tomado_en TIMESTAMP;

-- Los que ya estan colgados no se reenvian: son avisos viejos (un gasto o una
-- compra de hace semanas) y mandarlos ahora confunde mas de lo que informa.
UPDATE configuraciones.notificacion_envio_log
   SET estado_envio = 'CANCELADA',
       mensaje_error = 'Quedo en EN_PROCESO antes de la recuperacion automatica (#718); no se reenvia'
 WHERE estado_envio = 'EN_PROCESO';

-- El job de recuperacion busca por estado; el indice de estado_envio ya
-- existe, tomado_en solo filtra dentro de los EN_PROCESO, que son pocos.
