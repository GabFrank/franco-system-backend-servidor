-- Red de convenios: la empresa del funcionario avisa el descuento a la que vendió recién cuando PAGA la liquidación
-- (antes lo avisaba al guardar el borrador y la vendedora devolvía el crédito sin que nadie hubiera cobrado).
-- avisado_en: cuándo se mandó DESCUENTO_APLICADO por este descuento. NULL = previsto (borrador o aprobada).
-- Solo agrega una columna NULL: el código anterior la ignora.
ALTER TABLE convenio.venta_red_descuento ADD COLUMN IF NOT EXISTS avisado_en timestamp NULL;

-- Los descuentos que ya existen se avisaron al crearse (regla anterior): quedan como avisados, para que anular su
-- liquidación siga mandando la reversión. En producción la red está vacía.
UPDATE convenio.venta_red_descuento SET avisado_en = creado_en
 WHERE rol = 'EMPLEADORA' AND avisado_en IS NULL;
