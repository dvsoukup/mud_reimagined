-- V008: Move accounts and account_sessions from state schema into global schema (F-049.1 / D-005)
-- - Moves state.accounts -> global.accounts (preserving sequences, indexes, and foreign keys)
-- - Moves state.account_sessions -> global.account_sessions (preserving composite FK & unique active index)

BEGIN;

CREATE SCHEMA IF NOT EXISTS global;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'state' AND table_name = 'accounts'
    ) AND NOT EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'global' AND table_name = 'accounts'
    ) THEN
        ALTER TABLE state.accounts SET SCHEMA global;
    END IF;

    IF EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'state' AND table_name = 'account_sessions'
    ) AND NOT EXISTS (
        SELECT 1
        FROM information_schema.tables
        WHERE table_schema = 'global' AND table_name = 'account_sessions'
    ) THEN
        ALTER TABLE state.account_sessions SET SCHEMA global;
    END IF;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V008', 'Move accounts and account_sessions tables from state schema to global schema')
ON CONFLICT (version) DO NOTHING;

COMMIT;
