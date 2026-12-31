-- V016: Enable concurrent multi-character sessions per account and globally unique player IDs across realms
-- - Creates a shared sequence `global.players_id_seq` and assigns it as the default for `<realm>.players.id`
--   across all realms so newly created characters in different realms never collide on `player_id = 1`
--   in `global.player_realms` (fixing FK violations like "Character 1 does not belong to account N").
-- - Drops `ux_account_sessions_active_realm_account` on `global.account_sessions` so a single account
--   can have multiple characters logged in simultaneously across one or more realms, while preserving
--   `ux_account_sessions_active_realm_player` to prevent double-logging the exact same character.

BEGIN;

-- 1. Create a global sequence for player IDs across all realm schemas
CREATE SEQUENCE IF NOT EXISTS global.players_id_seq;

DO $$
DECLARE
    r record;
    realm_max bigint;
    global_max bigint := 0;
BEGIN
    SELECT COALESCE(MAX(player_id), 0) INTO global_max FROM global.player_realms;

    FOR r IN
        SELECT schema_name
        FROM global.realms
        WHERE EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = global.realms.schema_name
              AND table_name = 'players'
        )
    LOOP
        EXECUTE format('SELECT COALESCE(MAX(id), 0) FROM %I.players', r.schema_name) INTO realm_max;
        IF realm_max > global_max THEN
            global_max := realm_max;
        END IF;
    END LOOP;

    IF global_max > 0 THEN
        PERFORM setval('global.players_id_seq', global_max, true);
    ELSE
        PERFORM setval('global.players_id_seq', 1, false);
    END IF;

    -- Switch every realm's players.id column from per-realm IDENTITY to the global sequence
    FOR r IN
        SELECT schema_name
        FROM global.realms
        WHERE EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = global.realms.schema_name
              AND table_name = 'players'
        )
    LOOP
        IF EXISTS (
            SELECT 1
            FROM information_schema.columns
            WHERE table_schema = r.schema_name
              AND table_name = 'players'
              AND column_name = 'id'
              AND is_identity = 'YES'
        ) THEN
            EXECUTE format('ALTER TABLE %I.players ALTER COLUMN id DROP IDENTITY IF EXISTS', r.schema_name);
        END IF;

        EXECUTE format(
            'ALTER TABLE %I.players ALTER COLUMN id SET DEFAULT nextval(''global.players_id_seq'')',
            r.schema_name
        );
    END LOOP;
END $$;

-- 2. Allow multiple concurrent active character sessions per account across realms
DROP INDEX IF EXISTS global.ux_account_sessions_active_realm_account;
DROP INDEX IF EXISTS state.ux_account_sessions_active_realm_account;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V016', 'Enable concurrent multi-character sessions per account and globally unique player IDs across realms')
ON CONFLICT (version) DO NOTHING;

COMMIT;
