-- #764: las cuotas de compras a credito del convenio se muestran en una sola fila, en pantalla y en
-- los recibos (liquidacion mensual y finiquito). En la base se sigue guardando una fila por cuota.
--
-- 1. Texto de esa fila, por instancia. Despues del deploy se carga desde Configuracion RRHH:
--    «COMPRAS EN LA BODEGA» en bodega y «COMPRAS EN LA FARMACIA» en farmacia. La migracion es la
--    misma para las dos bases y no puede saber cual es cual.
INSERT INTO rrhh.configuracion_rrhh (clave, valor, tipo, descripcion, creado_en)
SELECT v.clave, v.valor, v.tipo, v.descripcion, now()
FROM (VALUES
    ('LIQUIDACION_DESCRIPCION_COMPRAS_CREDITO', 'COMPRAS A CREDITO', 'STRING',
     'Texto de la fila que agrupa las compras a credito (ej. COMPRAS EN LA BODEGA)')
) AS v(clave, valor, tipo, descripcion)
WHERE NOT EXISTS (
    SELECT 1 FROM rrhh.configuracion_rrhh c WHERE c.clave = v.clave
);

-- 2. El interruptor de V212.5 ahora tambien gobierna la pantalla.
UPDATE rrhh.configuracion_rrhh
SET descripcion = 'Agrupar las cuotas de compras a credito en una sola fila (pantalla y recibos)'
WHERE clave = 'LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO';

-- 3. Prenderlo, salvo que alguien ya lo haya cambiado a mano (tiene historial): esa decision se
--    respeta. El cambio queda en el historial con usuario NULL, para verlo en el panel y para
--    revertirlo de forma dirigida:
--      UPDATE rrhh.configuracion_rrhh SET valor = 'false'
--      WHERE clave = 'LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO' AND valor = 'true'
--        AND EXISTS (SELECT 1 FROM rrhh.configuracion_rrhh_historico h
--                    WHERE h.clave = 'LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO'
--                      AND h.usuario_id IS NULL AND h.valor_nuevo = 'true');
WITH prendida AS (
    UPDATE rrhh.configuracion_rrhh c
    SET valor = 'true'
    WHERE c.clave = 'LIQUIDACION_CONSOLIDAR_CUOTAS_CREDITO'
      AND c.valor = 'false'
      AND NOT EXISTS (
          SELECT 1 FROM rrhh.configuracion_rrhh_historico h WHERE h.clave = c.clave
      )
    RETURNING c.id, c.clave
)
INSERT INTO rrhh.configuracion_rrhh_historico (configuracion_rrhh_id, clave, valor_anterior, valor_nuevo, usuario_id, creado_en)
SELECT id, clave, 'false', 'true', NULL, now()
FROM prendida;
