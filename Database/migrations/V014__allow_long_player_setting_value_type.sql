-- V014: Allow 'long' in `<realm_schema>.player_settings.value_type` CHECK constraint
-- - Supports storing 64-bit integer settings such as `last_snapshot_epoch_ms` without violating
--   `player_settings_value_type_check`.
-- - Dynamically updates every active realm schema's `player_settings` table (and `state.player_settings`
--   if present) so both existing and future dynamically provisioned realm schemas allow `'long'`.

BEGIN;

DO $$
DECLARE
    target_schema text;
BEGIN
    FOR target_schema IN
        SELECT DISTINCT t.table_schema
        FROM information_schema.tables t
        WHERE t.table_name = 'player_settings'
          AND (
              t.table_schema = 'state'
              OR t.table_schema IN (SELECT r.schema_name FROM global.realms r)
          )
        ORDER BY t.table_schema
    LOOP
        EXECUTE format(
            'ALTER TABLE %I.player_settings DROP CONSTRAINT IF EXISTS player_settings_value_type_check',
            target_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_settings ADD CONSTRAINT player_settings_value_type_check CHECK (value_type IN (''boolean'', ''integer'', ''long'', ''string''))',
            target_schema
        );
    END LOOP;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V014', 'Allow long in player_settings.value_type check constraint across realm schemas')
ON CONFLICT (version) DO NOTHING;

COMMIT;
