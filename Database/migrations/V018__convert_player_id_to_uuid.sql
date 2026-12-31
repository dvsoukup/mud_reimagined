-- V018: Convert player_id / players.id from integer to UUID across global tables and all realm schemas.
-- Guarantees globally unique player identifiers across all realms without sequences or cross-realm collisions.

BEGIN;

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Build a deterministic temporary mapping for every existing player across all realm schemas
CREATE TEMP TABLE player_id_uuid_map (
    realm_id integer NOT NULL,
    schema_name text NOT NULL,
    old_id integer NOT NULL,
    new_uuid uuid NOT NULL DEFAULT gen_random_uuid(),
    PRIMARY KEY (realm_id, old_id)
) ON COMMIT DROP;

DO $$
DECLARE
    r record;
BEGIN
    FOR r IN
        SELECT id AS realm_id, schema_name
        FROM global.realms
        WHERE EXISTS (
            SELECT 1 FROM information_schema.tables
            WHERE table_schema = global.realms.schema_name AND table_name = 'players'
        )
        ORDER BY id
    LOOP
        -- Only map integer-typed players.id tables (idempotent guard)
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = r.schema_name
              AND table_name = 'players'
              AND column_name = 'id'
              AND data_type = 'integer'
        ) THEN
            EXECUTE format(
                'INSERT INTO player_id_uuid_map (realm_id, schema_name, old_id, new_uuid)
                 SELECT %s, %L, id, gen_random_uuid() FROM %I.players
                 ON CONFLICT (realm_id, old_id) DO NOTHING',
                r.realm_id, r.schema_name, r.schema_name
            );
        END IF;
    END LOOP;
END $$;

-- 2. Convert global.account_sessions.player_id and global.player_realms.player_id to uuid
ALTER TABLE global.account_sessions DROP CONSTRAINT IF EXISTS fk_account_sessions_owned_player;
DROP INDEX IF EXISTS global.ux_account_sessions_active_realm_player;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'global' AND table_name = 'account_sessions'
          AND column_name = 'player_id' AND data_type = 'integer'
    ) THEN
        ALTER TABLE global.account_sessions ADD COLUMN player_id_uuid uuid;
        UPDATE global.account_sessions s
        SET player_id_uuid = m.new_uuid
        FROM global.player_realms pr
        JOIN player_id_uuid_map m ON m.realm_id = pr.realm_id AND m.old_id = pr.player_id
        WHERE s.player_id = pr.player_id;

        ALTER TABLE global.account_sessions DROP COLUMN player_id;
        ALTER TABLE global.account_sessions RENAME COLUMN player_id_uuid TO player_id;
    END IF;

    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'global' AND table_name = 'player_realms'
          AND column_name = 'player_id' AND data_type = 'integer'
    ) THEN
        ALTER TABLE global.player_realms DROP CONSTRAINT IF EXISTS player_realms_pkey;
        ALTER TABLE global.player_realms DROP CONSTRAINT IF EXISTS ux_player_realms_player_account;
        ALTER TABLE global.player_realms ADD COLUMN player_id_uuid uuid;

        UPDATE global.player_realms pr
        SET player_id_uuid = m.new_uuid
        FROM player_id_uuid_map m
        WHERE m.realm_id = pr.realm_id AND m.old_id = pr.player_id;

        DELETE FROM global.player_realms WHERE player_id_uuid IS NULL;

        ALTER TABLE global.player_realms DROP COLUMN player_id;
        ALTER TABLE global.player_realms RENAME COLUMN player_id_uuid TO player_id;
        ALTER TABLE global.player_realms ALTER COLUMN player_id SET NOT NULL;
        ALTER TABLE global.player_realms ADD CONSTRAINT player_realms_pkey PRIMARY KEY (player_id);
        ALTER TABLE global.player_realms ADD CONSTRAINT ux_player_realms_player_account UNIQUE (player_id, account_id);
    END IF;
END $$;

ALTER TABLE global.account_sessions
    ADD CONSTRAINT fk_account_sessions_owned_player
    FOREIGN KEY (player_id, account_id)
    REFERENCES global.player_realms (player_id, account_id);

CREATE UNIQUE INDEX ux_account_sessions_active_realm_player
    ON global.account_sessions (player_id)
    WHERE disconnected_at IS NULL AND player_id IS NOT NULL;

-- 3. Convert every realm schema's players.id and all referencing child columns to uuid
DO $$
DECLARE
    r record;
    fk record;
    col_def record;
    s text;
    rid integer;
BEGIN
    FOR r IN
        SELECT id AS realm_id, schema_name
        FROM global.realms
        WHERE EXISTS (
            SELECT 1 FROM information_schema.tables
            WHERE table_schema = global.realms.schema_name AND table_name = 'players'
        )
        ORDER BY id
    LOOP
        s := r.schema_name;
        rid := r.realm_id;

        -- Skip if already converted to uuid
        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = s AND table_name = 'players' AND column_name = 'id' AND data_type = 'integer'
        ) THEN
            CONTINUE;
        END IF;

        -- Drop all FKs inside this realm schema that reference players or player_quests
        FOR fk IN
            SELECT c.conname, cl.relname AS tbl_name
            FROM pg_constraint c
            JOIN pg_class cl ON cl.oid = c.conrelid
            JOIN pg_namespace n ON n.oid = cl.relnamespace
            JOIN pg_class ref_cl ON ref_cl.oid = c.confrelid
            WHERE c.contype = 'f'
              AND n.nspname = s
              AND ref_cl.relname IN ('players', 'player_quests')
        LOOP
            EXECUTE format('ALTER TABLE %I.%I DROP CONSTRAINT IF EXISTS %I', s, fk.tbl_name, fk.conname);
        END LOOP;

        -- Drop triggers on players during column replacement
        EXECUTE format('DROP TRIGGER IF EXISTS trg_register_realm_player ON %I.players', s);
        EXECUTE format('DROP TRIGGER IF EXISTS trg_unregister_realm_player ON %I.players', s);
        EXECUTE format('DROP TRIGGER IF EXISTS trg_players_max_per_account ON %I.players', s);

        -- Convert players.id -> uuid DEFAULT gen_random_uuid()
        EXECUTE format('ALTER TABLE %I.players DROP CONSTRAINT IF EXISTS players_pkey', s);
        EXECUTE format('ALTER TABLE %I.players DROP CONSTRAINT IF EXISTS ux_players_id_account', s);
        EXECUTE format('ALTER TABLE %I.players ADD COLUMN id_uuid uuid', s);
        EXECUTE format(
            'UPDATE %I.players p SET id_uuid = COALESCE(m.new_uuid, gen_random_uuid())
             FROM player_id_uuid_map m
             WHERE m.realm_id = %s AND m.old_id = p.id',
            s, rid
        );
        EXECUTE format('UPDATE %I.players SET id_uuid = gen_random_uuid() WHERE id_uuid IS NULL', s);
        EXECUTE format('ALTER TABLE %I.players DROP COLUMN id', s);
        EXECUTE format('ALTER TABLE %I.players RENAME COLUMN id_uuid TO id', s);
        EXECUTE format('ALTER TABLE %I.players ALTER COLUMN id SET NOT NULL', s);
        EXECUTE format('ALTER TABLE %I.players ALTER COLUMN id SET DEFAULT gen_random_uuid()', s);
        EXECUTE format('ALTER TABLE %I.players ADD CONSTRAINT players_pkey PRIMARY KEY (id)', s);
        EXECUTE format('ALTER TABLE %I.players ADD CONSTRAINT ux_players_id_account UNIQUE (id, account_id)', s);

        -- Helper loop: convert all integer player-referencing columns in child tables of this realm
        FOR col_def IN
            SELECT * FROM (VALUES
                ('player_stats', 'player_id', true),
                ('player_characteristics', 'player_id', true),
                ('player_settings', 'player_id', true),
                ('player_spells', 'player_id', true),
                ('player_granted_abilities', 'player_id', true),
                ('player_currencies', 'player_id', true),
                ('player_bank_accounts', 'player_id', true),
                ('player_ignores', 'player_id', true),
                ('player_ignores', 'ignored_player_id', true),
                ('player_worn_items', 'player_id', true),
                ('player_quests', 'player_id', true),
                ('player_quest_objectives', 'player_id', true),
                ('corpses', 'player_id', true),
                ('deaths', 'player_id', true),
                ('gangs', 'leader_player_id', true),
                ('gang_members', 'player_id', true),
                ('gang_members', 'invited_by_player_id', false),
                ('gossips', 'player_id', true),
                ('items', 'created_by_player_id', false)
            ) AS t(tbl_name, col_name, is_not_null)
        LOOP
            IF EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = s
                  AND table_name = col_def.tbl_name
                  AND column_name = col_def.col_name
                  AND data_type = 'integer'
            ) THEN
                -- Drop any PK/unique/check constraints on this table referencing the old int column before dropping it
                FOR fk IN
                    SELECT c.conname
                    FROM pg_constraint c
                    JOIN pg_class cl ON cl.oid = c.conrelid
                    JOIN pg_namespace n ON n.oid = cl.relnamespace
                    WHERE n.nspname = s
                      AND cl.relname = col_def.tbl_name
                      AND c.contype IN ('p', 'u', 'c')
                      AND pg_get_constraintdef(c.oid) LIKE '%' || col_def.col_name || '%'
                LOOP
                    EXECUTE format('ALTER TABLE %I.%I DROP CONSTRAINT IF EXISTS %I', s, col_def.tbl_name, fk.conname);
                END LOOP;

                EXECUTE format('ALTER TABLE %I.%I ADD COLUMN %I uuid', s, col_def.tbl_name, col_def.col_name || '_uuid');
                EXECUTE format(
                    'UPDATE %I.%I t SET %I = m.new_uuid
                     FROM player_id_uuid_map m
                     WHERE m.realm_id = %s AND m.old_id = t.%I',
                    s, col_def.tbl_name, col_def.col_name || '_uuid', rid, col_def.col_name
                );

                IF col_def.is_not_null THEN
                    EXECUTE format('DELETE FROM %I.%I WHERE %I IS NULL', s, col_def.tbl_name, col_def.col_name || '_uuid');
                END IF;

                EXECUTE format('ALTER TABLE %I.%I DROP COLUMN %I', s, col_def.tbl_name, col_def.col_name);
                EXECUTE format('ALTER TABLE %I.%I RENAME COLUMN %I TO %I', s, col_def.tbl_name, col_def.col_name || '_uuid', col_def.col_name);

                IF col_def.is_not_null THEN
                    EXECUTE format('ALTER TABLE %I.%I ALTER COLUMN %I SET NOT NULL', s, col_def.tbl_name, col_def.col_name);
                END IF;
            END IF;
        END LOOP;

        -- Convert items.location_id to text so PLAYER_INVENTORY rows store player UUIDs alongside integer room/mob/shop/corpse IDs
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = s AND table_name = 'items' AND column_name = 'location_id' AND data_type = 'integer'
        ) THEN
            EXECUTE format('ALTER TABLE %I.items ALTER COLUMN location_id TYPE text USING location_id::text', s);
            EXECUTE format(
                'UPDATE %I.items i SET location_id = m.new_uuid::text
                 FROM player_id_uuid_map m
                 WHERE i.location_type = ''PLAYER_INVENTORY''::global.item_location_type
                   AND m.realm_id = %s
                   AND i.location_id = m.old_id::text',
                s, rid
            );
        END IF;

        -- Restore PKs, unique constraints, check constraints, and FKs on child tables
        EXECUTE format('ALTER TABLE %I.player_stats ADD PRIMARY KEY (player_id, stat_key)', s);
        EXECUTE format('ALTER TABLE %I.player_stats ADD CONSTRAINT fk_player_stats_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_characteristics ADD PRIMARY KEY (player_id, characteristic_key)', s);
        EXECUTE format('ALTER TABLE %I.player_characteristics ADD CONSTRAINT fk_player_chars_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_settings ADD PRIMARY KEY (player_id, setting_key)', s);
        EXECUTE format('ALTER TABLE %I.player_settings ADD CONSTRAINT fk_player_settings_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_spells ADD PRIMARY KEY (player_id, spell_id)', s);
        EXECUTE format('ALTER TABLE %I.player_spells ADD CONSTRAINT fk_player_spells_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_granted_abilities ADD CONSTRAINT fk_player_abilities_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_currencies ADD PRIMARY KEY (player_id, currency_type)', s);
        EXECUTE format('ALTER TABLE %I.player_currencies ADD CONSTRAINT fk_player_currencies_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_bank_accounts ADD CONSTRAINT ux_player_bank_accounts_player_bank_currency UNIQUE (player_id, bank_id, currency_type)', s);
        EXECUTE format('ALTER TABLE %I.player_bank_accounts ADD CONSTRAINT fk_player_banks_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_ignores ADD PRIMARY KEY (player_id, ignored_player_id)', s);
        EXECUTE format('ALTER TABLE %I.player_ignores ADD CHECK (player_id <> ignored_player_id)', s);
        EXECUTE format('ALTER TABLE %I.player_ignores ADD CONSTRAINT fk_player_ignores_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);
        EXECUTE format('ALTER TABLE %I.player_ignores ADD CONSTRAINT fk_player_ignores_ignored FOREIGN KEY (ignored_player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_worn_items ADD CONSTRAINT fk_player_worn_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_quests ADD PRIMARY KEY (player_id, quest_id)', s);
        EXECUTE format('ALTER TABLE %I.player_quests ADD CONSTRAINT fk_player_quests_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.player_quest_objectives ADD PRIMARY KEY (player_id, quest_id, objective_id)', s);
        EXECUTE format('ALTER TABLE %I.player_quest_objectives ADD CONSTRAINT fk_player_quest_obj_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);
        EXECUTE format('ALTER TABLE %I.player_quest_objectives ADD CONSTRAINT fk_player_quest_obj_quest FOREIGN KEY (player_id, quest_id) REFERENCES %I.player_quests(player_id, quest_id) ON DELETE CASCADE', s, s);

        EXECUTE format('ALTER TABLE %I.corpses ADD CONSTRAINT fk_corpses_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);
        EXECUTE format('ALTER TABLE %I.deaths ADD CONSTRAINT fk_deaths_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);
        EXECUTE format('ALTER TABLE %I.gangs ADD CONSTRAINT fk_gangs_leader FOREIGN KEY (leader_player_id) REFERENCES %I.players(id)', s, s);
        EXECUTE format('ALTER TABLE %I.gang_members ADD CONSTRAINT ux_gang_members_gang_player UNIQUE (gang_id, player_id)', s);
        EXECUTE format('ALTER TABLE %I.gang_members ADD CONSTRAINT fk_gang_members_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);
        EXECUTE format('ALTER TABLE %I.gang_members ADD CONSTRAINT fk_gang_members_invited_by FOREIGN KEY (invited_by_player_id) REFERENCES %I.players(id) ON DELETE SET NULL', s, s);
        EXECUTE format('ALTER TABLE %I.gossips ADD CONSTRAINT fk_gossips_player FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE', s, s);

        -- Re-attach global.player_realms sync triggers
        EXECUTE format('CREATE TRIGGER trg_register_realm_player AFTER INSERT ON %I.players FOR EACH ROW EXECUTE FUNCTION global.register_realm_player()', s);
        EXECUTE format('CREATE TRIGGER trg_unregister_realm_player AFTER DELETE ON %I.players FOR EACH ROW EXECUTE FUNCTION global.unregister_realm_player()', s);
    END LOOP;
END $$;

-- 4. Drop obsolete integer player ID sequence (UUIDs are now generated via gen_random_uuid())
DROP SEQUENCE IF EXISTS global.players_id_seq;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V018', 'Convert player_id and players.id to UUID across global tables and all realm schemas')
ON CONFLICT (version) DO NOTHING;

COMMIT;
