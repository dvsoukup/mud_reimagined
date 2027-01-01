-- V020: Convert global.accounts.id and all referencing account_id columns from integer to UUID,
--       and rebuild global.accounts, global.player_realms, global.account_sessions, and every
--       <realm>.players table so ID columns (id, account_id, player_id) appear first in column order.

BEGIN;

CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- 1. Build a deterministic temporary mapping for every existing account
CREATE TEMP TABLE account_id_uuid_map (
    old_id integer PRIMARY KEY,
    new_uuid uuid NOT NULL DEFAULT gen_random_uuid()
) ON COMMIT DROP;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'global'
          AND table_name = 'accounts'
          AND column_name = 'id'
          AND data_type = 'integer'
    ) THEN
        INSERT INTO account_id_uuid_map (old_id, new_uuid)
        SELECT id, gen_random_uuid()
        FROM global.accounts
        ORDER BY id
        ON CONFLICT (old_id) DO NOTHING;
    END IF;
END $$;

-- 2. Rebuild global.accounts, global.player_realms, global.account_sessions, and every <realm>.players
--    with UUID account IDs and clean leading ID column order.
DO $$
DECLARE
    r record;
    fk record;
    s text;
    accounts_is_int boolean;
    max_session_id integer;
BEGIN
    SELECT EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'global'
          AND table_name = 'accounts'
          AND column_name = 'id'
          AND data_type = 'integer'
    ) INTO accounts_is_int;

    IF NOT accounts_is_int THEN
        RAISE NOTICE 'global.accounts.id is already non-integer; skipping V020 conversion.';
        RETURN;
    END IF;

    -- 2a. Drop all FKs across the entire database that reference global.accounts or global.player_realms
    FOR fk IN
        SELECT
            n.nspname AS tbl_schema,
            cl.relname AS tbl_name,
            c.conname
        FROM pg_constraint c
        JOIN pg_class cl ON cl.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = cl.relnamespace
        JOIN pg_class ref_cl ON ref_cl.oid = c.confrelid
        JOIN pg_namespace ref_n ON ref_n.oid = ref_cl.relnamespace
        WHERE c.contype = 'f'
          AND ref_n.nspname = 'global'
          AND ref_cl.relname IN ('accounts', 'player_realms')
    LOOP
        EXECUTE format('ALTER TABLE %I.%I DROP CONSTRAINT IF EXISTS %I', fk.tbl_schema, fk.tbl_name, fk.conname);
    END LOOP;

    -- 2b. Rebuild global.accounts with `id uuid` as the first column
    CREATE TABLE global.accounts_new (
        id uuid NOT NULL DEFAULT gen_random_uuid(),
        email text NOT NULL,
        password_hash text NOT NULL DEFAULT '',
        status text NOT NULL DEFAULT 'active',
        is_sysop boolean NOT NULL DEFAULT false,
        last_known_ip text,
        created_at timestamptz NOT NULL DEFAULT now(),
        updated_at timestamptz NOT NULL DEFAULT now(),
        last_login_at timestamptz,
        phone_number text,
        phone_verified boolean NOT NULL DEFAULT false,
        phone_2fa_enabled boolean NOT NULL DEFAULT false,
        CONSTRAINT accounts_pkey_new PRIMARY KEY (id),
        CONSTRAINT accounts_status_check_new CHECK (status = ANY (ARRAY['active'::text, 'suspended'::text, 'banned'::text]))
    );

    INSERT INTO global.accounts_new (
        id, email, password_hash, status, is_sysop, last_known_ip,
        created_at, updated_at, last_login_at,
        phone_number, phone_verified, phone_2fa_enabled
    )
    SELECT
        m.new_uuid,
        a.email,
        a.password_hash,
        a.status,
        a.is_sysop,
        a.last_known_ip,
        a.created_at,
        a.updated_at,
        a.last_login_at,
        a.phone_number,
        a.phone_verified,
        a.phone_2fa_enabled
    FROM global.accounts a
    JOIN account_id_uuid_map m ON m.old_id = a.id
    ORDER BY a.id;

    DROP TABLE global.accounts;
    ALTER TABLE global.accounts_new RENAME TO accounts;
    ALTER TABLE global.accounts RENAME CONSTRAINT accounts_pkey_new TO accounts_pkey;
    ALTER TABLE global.accounts RENAME CONSTRAINT accounts_status_check_new TO accounts_status_check;

    CREATE UNIQUE INDEX ux_accounts_email_lower ON global.accounts (lower(email));
    CREATE INDEX ix_accounts_phone_number ON global.accounts (phone_number) WHERE phone_number IS NOT NULL;

    -- 2c. Rebuild global.player_realms with (player_id uuid, account_id uuid, realm_id, assigned_at)
    CREATE TABLE global.player_realms_new (
        player_id uuid NOT NULL,
        account_id uuid NOT NULL,
        realm_id integer NOT NULL,
        assigned_at timestamptz NOT NULL DEFAULT now(),
        CONSTRAINT player_realms_pkey_new PRIMARY KEY (player_id),
        CONSTRAINT ux_player_realms_player_account_new UNIQUE (player_id, account_id)
    );

    INSERT INTO global.player_realms_new (player_id, account_id, realm_id, assigned_at)
    SELECT
        pr.player_id,
        m.new_uuid,
        pr.realm_id,
        pr.assigned_at
    FROM global.player_realms pr
    JOIN account_id_uuid_map m ON m.old_id = pr.account_id;

    DROP TABLE global.player_realms;
    ALTER TABLE global.player_realms_new RENAME TO player_realms;
    ALTER TABLE global.player_realms RENAME CONSTRAINT player_realms_pkey_new TO player_realms_pkey;
    ALTER TABLE global.player_realms RENAME CONSTRAINT ux_player_realms_player_account_new TO ux_player_realms_player_account;

    CREATE INDEX ix_player_realms_account_id ON global.player_realms (account_id);
    CREATE INDEX ix_player_realms_realm_id ON global.player_realms (realm_id);

    ALTER TABLE global.player_realms
        ADD CONSTRAINT player_realms_account_id_fkey
        FOREIGN KEY (account_id) REFERENCES global.accounts(id) ON DELETE CASCADE;
    ALTER TABLE global.player_realms
        ADD CONSTRAINT player_realms_realm_id_fkey
        FOREIGN KEY (realm_id) REFERENCES global.realms(id);

    CREATE TRIGGER trg_player_realms_immutable
        BEFORE UPDATE OF realm_id ON global.player_realms
        FOR EACH ROW EXECUTE FUNCTION global.prevent_player_realm_change();
    CREATE TRIGGER trg_player_realms_max_per_account
        BEFORE INSERT OR UPDATE OF account_id ON global.player_realms
        FOR EACH ROW EXECUTE FUNCTION global.enforce_max_characters_per_account();

    -- 2d. Rebuild global.account_sessions with (id, account_id uuid, player_id uuid, ...)
    CREATE TABLE global.account_sessions_new (
        id integer GENERATED BY DEFAULT AS IDENTITY,
        account_id uuid NOT NULL,
        player_id uuid,
        session_token text NOT NULL,
        ip_address text,
        connected_at timestamptz NOT NULL DEFAULT now(),
        last_activity_at timestamptz NOT NULL DEFAULT now(),
        disconnected_at timestamptz,
        CONSTRAINT account_sessions_pkey_new PRIMARY KEY (id),
        CONSTRAINT account_sessions_session_token_key_new UNIQUE (session_token)
    );

    INSERT INTO global.account_sessions_new (
        id, account_id, player_id, session_token, ip_address,
        connected_at, last_activity_at, disconnected_at
    )
    SELECT
        s.id,
        m.new_uuid,
        s.player_id,
        s.session_token,
        s.ip_address,
        s.connected_at,
        s.last_activity_at,
        s.disconnected_at
    FROM global.account_sessions s
    JOIN account_id_uuid_map m ON m.old_id = s.account_id
    ORDER BY s.id;

    DROP TABLE global.account_sessions;
    ALTER TABLE global.account_sessions_new RENAME TO account_sessions;
    ALTER TABLE global.account_sessions RENAME CONSTRAINT account_sessions_pkey_new TO account_sessions_pkey;
    ALTER TABLE global.account_sessions RENAME CONSTRAINT account_sessions_session_token_key_new TO account_sessions_session_token_key;

    SELECT COALESCE(MAX(id), 0) INTO max_session_id FROM global.account_sessions;
    PERFORM setval(
        pg_get_serial_sequence('global.account_sessions', 'id'),
        max_session_id + 1,
        false
    );

    CREATE INDEX ix_account_sessions_account_id ON global.account_sessions (account_id);
    CREATE UNIQUE INDEX ux_account_sessions_active_realm_player
        ON global.account_sessions (player_id)
        WHERE disconnected_at IS NULL AND player_id IS NOT NULL;

    ALTER TABLE global.account_sessions
        ADD CONSTRAINT account_sessions_account_id_fkey
        FOREIGN KEY (account_id) REFERENCES global.accounts(id) ON DELETE CASCADE;
    ALTER TABLE global.account_sessions
        ADD CONSTRAINT fk_account_sessions_owned_player
        FOREIGN KEY (player_id, account_id) REFERENCES global.player_realms(player_id, account_id);

    -- 2e. Rebuild every <realm_schema>.players with `id uuid` FIRST and `account_id uuid` SECOND
    CREATE TEMP TABLE saved_player_fks (
        tbl_schema text NOT NULL,
        tbl_name text NOT NULL,
        conname text NOT NULL,
        condef text NOT NULL
    ) ON COMMIT DROP;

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
        TRUNCATE saved_player_fks;

        -- Capture and drop all incoming FKs referencing <realm>.players
        INSERT INTO saved_player_fks (tbl_schema, tbl_name, conname, condef)
        SELECT
            n.nspname,
            cl.relname,
            c.conname,
            pg_get_constraintdef(c.oid)
        FROM pg_constraint c
        JOIN pg_class cl ON cl.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = cl.relnamespace
        JOIN pg_class ref_cl ON ref_cl.oid = c.confrelid
        JOIN pg_namespace ref_n ON ref_n.oid = ref_cl.relnamespace
        WHERE c.contype = 'f'
          AND ref_n.nspname = s
          AND ref_cl.relname = 'players';

        FOR fk IN SELECT tbl_schema, tbl_name, conname FROM saved_player_fks LOOP
            EXECUTE format('ALTER TABLE %I.%I DROP CONSTRAINT IF EXISTS %I', fk.tbl_schema, fk.tbl_name, fk.conname);
        END LOOP;

        -- Create rebuilt players table with id (uuid) first, account_id (uuid) second
        EXECUTE format(
            $sql$
            CREATE TABLE %I.players_new (
                id uuid NOT NULL DEFAULT gen_random_uuid(),
                account_id uuid NOT NULL,
                first_name text,
                last_name text,
                minutes_in_game integer NOT NULL,
                alignment real NOT NULL,
                race_id integer NOT NULL,
                class_id integer NOT NULL,
                level integer NOT NULL,
                experience bigint NOT NULL,
                current_hp integer NOT NULL,
                hp_roll_sum integer NOT NULL,
                current_mana integer NOT NULL,
                max_mana integer NOT NULL,
                map_id integer NOT NULL,
                room_id integer NOT NULL,
                lives integer NOT NULL,
                character_points integer NOT NULL,
                rerolled boolean NOT NULL,
                sys_powers boolean NOT NULL,
                from_reroll boolean NOT NULL,
                min_evil_points integer NOT NULL,
                kills integer NOT NULL,
                pvp_deaths integer NOT NULL,
                pvp_score integer NOT NULL,
                created_at timestamptz NOT NULL DEFAULT now(),
                updated_at timestamptz NOT NULL DEFAULT now(),
                CONSTRAINT players_pkey_new PRIMARY KEY (id),
                CONSTRAINT ux_players_id_account_new UNIQUE (id, account_id)
            )
            $sql$,
            s
        );

        EXECUTE format(
            $sql$
            INSERT INTO %I.players_new (
                id, account_id, first_name, last_name, minutes_in_game, alignment,
                race_id, class_id, level, experience, current_hp, hp_roll_sum,
                current_mana, max_mana, map_id, room_id, lives, character_points,
                rerolled, sys_powers, from_reroll, min_evil_points, kills,
                pvp_deaths, pvp_score, created_at, updated_at
            )
            SELECT
                p.id, m.new_uuid, p.first_name, p.last_name, p.minutes_in_game, p.alignment,
                p.race_id, p.class_id, p.level, p.experience, p.current_hp, p.hp_roll_sum,
                p.current_mana, p.max_mana, p.map_id, p.room_id, p.lives, p.character_points,
                p.rerolled, p.sys_powers, p.from_reroll, p.min_evil_points, p.kills,
                p.pvp_deaths, p.pvp_score, p.created_at, p.updated_at
            FROM %I.players p
            JOIN account_id_uuid_map m ON m.old_id = p.account_id
            $sql$,
            s, s
        );

        EXECUTE format('DROP TABLE %I.players', s);
        EXECUTE format('ALTER TABLE %I.players_new RENAME TO players', s);
        EXECUTE format('ALTER TABLE %I.players RENAME CONSTRAINT players_pkey_new TO players_pkey', s);
        EXECUTE format('ALTER TABLE %I.players RENAME CONSTRAINT ux_players_id_account_new TO ux_players_id_account', s);

        EXECUTE format('CREATE INDEX players_account_id_idx ON %I.players (account_id)', s);

        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_account FOREIGN KEY (account_id) REFERENCES global.accounts(id) ON DELETE CASCADE',
            s
        );
        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_race FOREIGN KEY (race_id) REFERENCES content.character_races(id)',
            s
        );
        EXECUTE format(
            'ALTER TABLE %I.players ADD CONSTRAINT fk_players_class FOREIGN KEY (class_id) REFERENCES content.character_classes(id)',
            s
        );

        -- Re-attach global.player_realms sync triggers
        EXECUTE format(
            'CREATE TRIGGER trg_register_realm_player AFTER INSERT ON %I.players FOR EACH ROW EXECUTE FUNCTION global.register_realm_player()',
            s
        );
        EXECUTE format(
            'CREATE TRIGGER trg_unregister_realm_player AFTER DELETE ON %I.players FOR EACH ROW EXECUTE FUNCTION global.unregister_realm_player()',
            s
        );

        -- Restore all saved incoming FKs referencing <realm>.players
        FOR fk IN SELECT tbl_schema, tbl_name, conname, condef FROM saved_player_fks LOOP
            EXECUTE format(
                'ALTER TABLE %I.%I ADD CONSTRAINT %I %s',
                fk.tbl_schema, fk.tbl_name, fk.conname, fk.condef
            );
        END LOOP;
    END LOOP;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V020', 'Convert account_id and global.accounts.id to UUID and rebuild tables with leading ID columns')
ON CONFLICT (version) DO NOTHING;

COMMIT;
