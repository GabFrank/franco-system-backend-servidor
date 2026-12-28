-- #794: por que RRHH rechazo el vale. Nulo = no se rechazo. El estado sigue siendo ANULADO.
ALTER TABLE rrhh.vale ADD COLUMN IF NOT EXISTS motivo_rechazo VARCHAR(200);
