-- V011: Enforce cross-realm player registration, 20-character cap, and session ownership FK
-- - Ensures every `realm_*.players` insert automatically registers `(player_id, account_id, realm_id)`
--   in `global.player_realms` (triggering the global 20-character-per-account cap).
-- - Adds `UNIQUE (player_id, account_id)` on `global.player_realms` and composite FK
--   `fk_account_sessions_owned_player` on `global.account_sessions(player_id, account_id)` so
--   an account can never enter a realm with a character owned by another account.

BEGIN;

-- Backfill any realm_silvermere.players rows missing from global.player_realms
INSERT INTO global.player_realms (player_id, account_id, realm_id)
SELECT p.id, p.account_id, 1
FROM realm_silvermere.players p
ON CONFLICT (player_id) DO NOTHING;

-- Composite unique key so global.account_sessions can enforce character ownership via FK
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'ux_player_realms_player_account'
    ) THEN
        ALTER TABLE global.player_realms
            ADD CONSTRAINT ux_player_realms_player_account UNIQUE (player_id, account_id);
    END IF;
END $$;

-- Restore composite ownership FK on global.account_sessions
ALTER TABLE global.account_sessions
    DROP CONSTRAINT IF EXISTS fk_account_sessions_owned_player;

ALTER TABLE global.account_sessions
    ADD CONSTRAINT fk_account_sessions_owned_player
    FOREIGN KEY (player_id, account_id)
    REFERENCES global.player_realms (player_id, account_id);

-- Trigger function: automatically register any new realm player into global.player_realms
CREATE OR REPLACE FUNCTION global.register_realm_player()
RETURNS trigger AS $$
DECLARE
    target_realm_id integer;
BEGIN
    SELECT id INTO target_realm_id
    FROM global.realms
    WHERE schema_name = TG_TABLE_SCHEMA;

    IF target_realm_id IS NULL THEN
        RAISE EXCEPTION 'No global.realms entry found for schema %', TG_TABLE_SCHEMA;
    END IF;

    INSERT INTO global.player_realms (player_id, account_id, realm_id)
    VALUES (NEW.id, NEW.account_id, target_realm_id)
    ON CONFLICT (player_id) DO NOTHING;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- Trigger function: clean up global.player_realms when a realm player is deleted
CREATE OR REPLACE FUNCTION global.unregister_realm_player()
RETURNS trigger AS $$
BEGIN
    DELETE FROM global.player_realms WHERE player_id = OLD.id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

-- Attach registration & cleanup triggers to all existing realm schemas
DO $$
DECLARE
    realm_schema text;
BEGIN
    FOREACH realm_schema IN ARRAY ARRAY['realm_silvermere', 'realm_khazarad', 'realm_rhuduar'] LOOP
        EXECUTE format('DROP TRIGGER IF EXISTS trg_register_realm_player ON %I.players', realm_schema);
        EXECUTE format(
            'CREATE TRIGGER trg_register_realm_player AFTER INSERT ON %I.players FOR EACH ROW EXECUTE FUNCTION global.register_realm_player()',
            realm_schema
        );
        EXECUTE format('DROP TRIGGER IF EXISTS trg_unregister_realm_player ON %I.players', realm_schema);
        EXECUTE format(
            'CREATE TRIGGER trg_unregister_realm_player AFTER DELETE ON %I.players FOR EACH ROW EXECUTE FUNCTION global.unregister_realm_player()',
            realm_schema
        );
    END LOOP;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V011', 'Add automatic global.player_realms registration triggers and session ownership FK')
ON CONFLICT (version) DO NOTHING;

COMMIT;
