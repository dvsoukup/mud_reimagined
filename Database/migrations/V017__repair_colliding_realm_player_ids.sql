-- V017: Repair any pre-V016 cross-realm player ID collisions (e.g., id = 1 in realm_khazarad
-- colliding with id = 1 in realm_silvermere) by reassigning colliding rows to fresh globally unique IDs
-- from `global.players_id_seq`, migrating their child rows, and registering them in `global.player_realms`.

BEGIN;

-- Make unregister_realm_player scope-safe to its own realm so deleting a colliding row never removes another realm's entry
CREATE OR REPLACE FUNCTION global.unregister_realm_player()
RETURNS trigger AS $$
DECLARE
    target_realm_id integer;
BEGIN
    SELECT id INTO target_realm_id
    FROM global.realms
    WHERE schema_name = TG_TABLE_SCHEMA;

    IF target_realm_id IS NOT NULL THEN
        DELETE FROM global.player_realms
        WHERE player_id = OLD.id AND realm_id = target_realm_id;
    END IF;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

DO $$
DECLARE
    r record;
    p record;
    new_player_id integer;
    non_id_cols text;
    child_tbl text;
    child_tables text[] := ARRAY[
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
    FOR r IN
        SELECT id AS realm_id, schema_name
        FROM global.realms
        WHERE EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = global.realms.schema_name
              AND table_name = 'players'
        )
        ORDER BY id
    LOOP
        SELECT string_agg(quote_ident(column_name), ', ' ORDER BY ordinal_position)
        INTO non_id_cols
        FROM information_schema.columns
        WHERE table_schema = r.schema_name
          AND table_name = 'players'
          AND column_name <> 'id';

        -- Find any player in this realm whose id is NOT registered to THIS realm in global.player_realms
        FOR p IN EXECUTE format(
            'SELECT pl.id, pl.account_id
             FROM %I.players pl
             LEFT JOIN global.player_realms pr
               ON pr.player_id = pl.id AND pr.realm_id = %s
             WHERE pr.player_id IS NULL',
            r.schema_name, r.realm_id
        )
        LOOP
            -- If global.player_realms does NOT have this id at all, simply register it
            IF NOT EXISTS (SELECT 1 FROM global.player_realms WHERE player_id = p.id) THEN
                INSERT INTO global.player_realms (player_id, account_id, realm_id)
                VALUES (p.id, p.account_id, r.realm_id)
                ON CONFLICT (player_id) DO NOTHING;
            ELSE
                -- Collision! Reassign this realm's player row to a fresh globally unique ID.
                new_player_id := nextval('global.players_id_seq');

                EXECUTE format(
                    'INSERT INTO %I.players (id, %s) SELECT %s, %s FROM %I.players WHERE id = %s',
                    r.schema_name, non_id_cols, new_player_id, non_id_cols, r.schema_name, p.id
                );

                -- Repoint all child rows in this realm schema to the new ID
                FOREACH child_tbl IN ARRAY child_tables LOOP
                    IF EXISTS (
                        SELECT 1
                        FROM information_schema.tables
                        WHERE table_schema = r.schema_name AND table_name = child_tbl
                    ) THEN
                        EXECUTE format(
                            'UPDATE %I.%I SET player_id = %s WHERE player_id = %s',
                            r.schema_name, child_tbl, new_player_id, p.id
                        );
                    END IF;
                END LOOP;

                -- Remove the old colliding row (unregister_realm_player only touches this realm_id)
                EXECUTE format('DELETE FROM %I.players WHERE id = %s', r.schema_name, p.id);

                -- Ensure global.player_realms has the new registration
                INSERT INTO global.player_realms (player_id, account_id, realm_id)
                VALUES (new_player_id, p.account_id, r.realm_id)
                ON CONFLICT (player_id) DO NOTHING;
            END IF;
        END LOOP;
    END LOOP;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V017', 'Repair pre-V016 cross-realm player ID collisions using global.players_id_seq')
ON CONFLICT (version) DO NOTHING;

COMMIT;
