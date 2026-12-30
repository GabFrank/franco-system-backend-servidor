-- #830: orden de los LIMITE_ASIGNADO recibidos. Un reintento viejo no pisa un límite más nuevo.
-- NULL: todavía no se recibió ninguno con versión. Solo agrega una columna al esquema `convenio`.
ALTER TABLE convenio.vinculo ADD COLUMN IF NOT EXISTS limite_version bigint NULL;
