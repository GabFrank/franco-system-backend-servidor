-- Editar cheques y liberar el número al anular (issue #786).
--
-- 1) cheque.numero_liberado: un cheque anulado cuya hoja se puede volver a usar deja libre su número. Lo sigue
--    mostrando, pero ya no lo ocupa: la próxima emisión lo vuelve a tomar. Default false: todo cheque que ya
--    existe (anulados incluidos) sigue ocupando su número, como hasta ahora.
-- 2) El índice único pasa a contar solo los números ocupados. Mismo nombre, para que ChequeUnicoVerificador
--    lo siga encontrando. Hoy no hay ningún número liberado: con el filtro el índice cubre exactamente lo mismo.
-- 3) cheque_edicion: qué cambió cada edición, quién y cuándo. Central-only, como financiero.cheque.

ALTER TABLE financiero.cheque ADD COLUMN IF NOT EXISTS numero_liberado boolean DEFAULT false;

-- Esta parte NO PUEDE FALLAR (ver V241.1): si hay números repetidos el índice no se crea, queda un WARNING y el
-- central avisa al arrancar. Se borra el viejo solo si el nuevo se pudo crear, todo dentro del bloque.
DO $$
BEGIN
    CREATE UNIQUE INDEX IF NOT EXISTS uq_cheque_chequera_numero_ocupado
        ON financiero.cheque (chequera_id, numero) WHERE numero_liberado IS NOT TRUE;
    DROP INDEX IF EXISTS financiero.uq_cheque_chequera_numero;
    ALTER INDEX financiero.uq_cheque_chequera_numero_ocupado RENAME TO uq_cheque_chequera_numero;
EXCEPTION
    WHEN unique_violation THEN
        RAISE WARNING 'uq_cheque_chequera_numero NO se recreo: hay cheques con el mismo numero en una chequera.';
END
$$;

CREATE TABLE IF NOT EXISTS financiero.cheque_edicion (
    id             bigserial PRIMARY KEY,
    cheque_id      bigint      NOT NULL REFERENCES financiero.cheque (id),
    campo          varchar(30) NOT NULL,
    valor_anterior text,
    valor_nuevo    text,
    usuario_id     bigint REFERENCES personas.usuario (id) ON DELETE SET NULL,
    creado_en      timestamp   NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS ix_cheque_edicion_cheque ON financiero.cheque_edicion (cheque_id);
