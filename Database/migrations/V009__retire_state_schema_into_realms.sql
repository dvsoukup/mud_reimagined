-- V009: Retire `state` schema into per-realm isolated schemas (`realm_silvermere`, `realm_khazarad`, `realm_rhuduar`)
-- - Provisions all player tables (players + 11 child tables) into every realm schema.
-- - Migrates existing `state.players` and child rows into `realm_silvermere` (preserving IDs & sequences).
-- - Detaches `global.player_realms` and `global.account_sessions` from `state.players` and adds
--   a global 20-character-per-account cap trigger on `global.player_realms`.
-- - Updates `global.provision_realm_schema(target_schema)` to clone from `realm_silvermere`.
-- - Drops the obsolete `state` schema completely (`DROP SCHEMA state CASCADE`).

BEGIN;

-- ============================================================================
-- 1. Provision player tables into all existing realm schemas
-- ============================================================================
DO $$
DECLARE
    realm_schema text;
    tbl text;
    player_tables text[] := ARRAY[
        'players',
        'player_stats',
        'player_characteristics',
        'player_settings',
        'player_spells',
        'player_granted_abilities',
        'player_currencies',
        'player_bank_accounts',
        'player_ignores',
        'player_worn_items',
        'player_quests',
        'player_quest_objectives'
    ];
BEGIN
    FOREACH realm_schema IN ARRAY ARRAY['realm_silvermere', 'realm_khazarad', 'realm_rhuduar'] LOOP
        EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', realm_schema);

        FOREACH tbl IN ARRAY player_tables LOOP
            IF EXISTS (
                SELECT 1
                FROM information_schema.tables
                WHERE table_schema = 'state' AND table_name = tbl
            ) AND NOT EXISTS (
                SELECT 1
                FROM information_schema.tables
                WHERE table_schema = realm_schema AND table_name = tbl
            ) THEN
                EXECUTE format(
                    'CREATE TABLE %I.%I (LIKE state.%I INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING INDEXES)',
                    realm_schema, tbl, tbl
                );
            END IF;
        END LOOP;

        -- Add proper foreign keys within each realm schema
        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_account FOREIGN KEY (account_id) REFERENCES global.accounts(id) ON DELETE CASCADE',
            realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_race FOREIGN KEY (race_id) REFERENCES content.character_races(id)',
            realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_class FOREIGN KEY (class_id) REFERENCES content.character_classes(id)',
            realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_stats ADD CONSTRAINT fk_player_stats_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_characteristics ADD CONSTRAINT fk_player_chars_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_settings ADD CONSTRAINT fk_player_settings_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_spells ADD CONSTRAINT fk_player_spells_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_granted_abilities ADD CONSTRAINT fk_player_abilities_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_currencies ADD CONSTRAINT fk_player_currencies_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_bank_accounts ADD CONSTRAINT fk_player_banks_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_ignores ADD CONSTRAINT fk_player_ignores_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_worn_items ADD CONSTRAINT fk_player_worn_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_quests ADD CONSTRAINT fk_player_quests_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
        EXECUTE format(
            'ALTER TABLE %I.player_quest_objectives ADD CONSTRAINT fk_player_quest_obj_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
            realm_schema, realm_schema
        );
    END LOOP;
END $$;

-- ============================================================================
-- 2. Copy existing players & child rows from `state` into `realm_silvermere`
-- ============================================================================
DO $$
DECLARE
    tbl text;
    copy_tables text[] := ARRAY[
        'players',
        'player_stats',
        'player_characteristics',
        'player_settings',
        'player_spells',
        'player_granted_abilities',
        'player_currencies',
        'player_bank_accounts',
        'player_ignores',
        'player_worn_items',
        'player_quests',
        'player_quest_objectives'
    ];
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.schemata WHERE schema_name = 'state') THEN
        FOREACH tbl IN ARRAY copy_tables LOOP
            IF EXISTS (
                SELECT 1
                FROM information_schema.tables
                WHERE table_schema = 'state' AND table_name = tbl
            ) THEN
                EXECUTE format(
                    'INSERT INTO realm_silvermere.%I SELECT * FROM state.%I ON CONFLICT DO NOTHING',
                    tbl, tbl
                );
            END IF;
        END LOOP;
    END IF;
END $$;

-- Sync identity sequences on realm_silvermere.players
SELECT setval(
    pg_get_serial_sequence('realm_silvermere.players', 'id'),
    COALESCE((SELECT max(id) FROM realm_silvermere.players), 0) + 1,
    false
);

-- ============================================================================
-- 3. Detach global tables from state.players & enforce global 20-char cap
-- ============================================================================
ALTER TABLE global.player_realms
    DROP CONSTRAINT IF EXISTS player_realms_player_id_fkey;

ALTER TABLE global.account_sessions
    DROP CONSTRAINT IF EXISTS fk_account_sessions_player,
    DROP CONSTRAINT IF EXISTS account_sessions_player_id_account_id_fkey;

CREATE OR REPLACE FUNCTION global.enforce_max_characters_per_account()
RETURNS trigger AS $$
DECLARE
    char_count integer;
BEGIN
    SELECT count(*) INTO char_count
    FROM global.player_realms
    WHERE account_id = NEW.account_id
      AND (TG_OP = 'INSERT' OR player_id <> NEW.player_id);

    IF char_count >= 20 THEN
        RAISE EXCEPTION 'Account % already has the maximum of 20 characters', NEW.account_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_player_realms_max_per_account ON global.player_realms;
CREATE TRIGGER trg_player_realms_max_per_account
    BEFORE INSERT OR UPDATE OF account_id ON global.player_realms
    FOR EACH ROW
    EXECUTE FUNCTION global.enforce_max_characters_per_account();

-- ============================================================================
-- 4. Update provision_realm_schema() so new realms clone from realm_silvermere
-- ============================================================================
CREATE OR REPLACE FUNCTION global.provision_realm_schema(target_schema text)
RETURNS void AS $$
DECLARE
    tbl text;
    realm_tables text[] := ARRAY[
        'players',
        'player_stats',
        'player_characteristics',
        'player_settings',
        'player_spells',
        'player_granted_abilities',
        'player_currencies',
        'player_bank_accounts',
        'player_ignores',
        'player_worn_items',
        'player_quests',
        'player_quest_objectives',
        'rooms',
        'room_currencies',
        'mobs',
        'mob_currencies',
        'items',
        'shops',
        'corpses',
        'corpse_currencies',
        'deaths',
        'gangs',
        'gang_members',
        'gossips'
    ];
BEGIN
    EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', target_schema);

    FOREACH tbl IN ARRAY realm_tables LOOP
        IF EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = 'realm_silvermere' AND table_name = tbl
        ) THEN
            EXECUTE format(
                'CREATE TABLE IF NOT EXISTS %I.%I (LIKE realm_silvermere.%I INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING INDEXES)',
                target_schema, tbl, tbl
            );
        END IF;
    END LOOP;
END;
$$ LANGUAGE plpgsql;

-- ============================================================================
-- 5. Drop the obsolete `state` schema completely
-- ============================================================================
DROP SCHEMA IF EXISTS state CASCADE;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V009', 'Migrate player tables to per-realm schemas and drop obsolete state schema')
ON CONFLICT (version) DO NOTHING;

COMMIT;
