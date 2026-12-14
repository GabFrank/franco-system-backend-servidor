-- Vuelta atrás de V300.4 (convenio F2a). Solo si nunca se confirmó ni aplicó una deuda: si ya hay, la vuelta
-- atrás es apagar convenio.red.enabled, no borrar (quedarían CxC y solicitudes de pago sin su documento).
-- Se puede correr dos veces: si las tablas ya no están, no hace nada más que limpiar flyway.
DO $$
BEGIN
    -- IF anidado: PL/pgSQL prepara la consulta entera, y sin la tabla fallaría aunque el AND corte antes.
    IF to_regclass('convenio.deuda_empresa') IS NOT NULL THEN
        IF EXISTS (SELECT 1 FROM convenio.deuda_empresa WHERE estado IN ('CONFIRMADO', 'APLICADO', 'DESCUADRE')) THEN
            RAISE EXCEPTION 'Hay deudas confirmadas, aplicadas o en descuadre: no se borra. Apagar convenio.red.enabled.';
        END IF;
    END IF;
END $$;
DROP TABLE IF EXISTS convenio.deuda_evento;
DROP TABLE IF EXISTS convenio.deuda_empresa;
DELETE FROM public.flyway_schema_history WHERE version = '300.4';
