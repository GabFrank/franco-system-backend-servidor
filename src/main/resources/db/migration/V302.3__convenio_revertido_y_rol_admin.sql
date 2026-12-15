-- #765 (red de convenios), arreglos encontrados al probar en alpha.

-- 1) Un DESCUENTO_REVERTIDO puede llegar antes que su DESCUENTO_APLICADO (la bandeja no garantizaba el orden).
--    Antes se perdía y el descuento quedaba vigente para siempre en la vendedora (saldo del funcionario de más).
--    Ahora queda esta marca y el APLICADO que llegue después entra ya revertido.
CREATE TABLE IF NOT EXISTS convenio.venta_red_descuento_revertido (
    uuid           uuid        NOT NULL,
    empresa_par_id bigint      NOT NULL REFERENCES convenio.empresa_par (id),
    recibido_en    timestamp   NOT NULL DEFAULT now(),
    PRIMARY KEY (uuid, empresa_par_id)
);

-- 2) El rol que exigen el central y el desktop para administrar la red no lo creaba ninguna migración.
INSERT INTO personas.role (nombre, creado_en)
SELECT 'CONVENIO ADMIN', now()
WHERE NOT EXISTS (
    SELECT 1 FROM personas.role pr WHERE upper(trim(pr.nombre)) = 'CONVENIO ADMIN'
);
