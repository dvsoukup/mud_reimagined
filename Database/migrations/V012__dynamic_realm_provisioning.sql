-- V012: Make global.provision_realm_schema() fully self-contained for dynamically added realms
-- - Clones all 24 realm tables (with defaults, identity sequences, constraints, indexes) from
--   an existing active realm template.
-- - Wires all foreign keys (global.accounts, content.*, and intra-realm player child FKs).
-- - Attaches automatic `global.player_realms` registration & cleanup triggers on `<target_schema>.players`.

BEGIN;

CREATE OR REPLACE FUNCTION global.provision_realm_schema(target_schema text)
RETURNS void AS $$
DECLARE
    template_schema text;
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
    IF target_schema !~ '^[a-z][a-z0-9_]*$' THEN
        RAISE EXCEPTION 'Invalid realm schema name: %', target_schema;
    END IF;

    -- Pick the first existing active realm schema as the structural template
    SELECT r.schema_name INTO template_schema
    FROM global.realms r
    JOIN information_schema.schemata s ON s.schema_name = r.schema_name
    WHERE r.schema_name <> target_schema
    ORDER BY r.id
    LIMIT 1;

    IF template_schema IS NULL THEN
        RAISE EXCEPTION 'No existing template realm schema available to clone into %', target_schema;
    END IF;

    EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', target_schema);

    FOREACH tbl IN ARRAY realm_tables LOOP
        IF EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = template_schema AND table_name = tbl
        ) AND NOT EXISTS (
            SELECT 1
            FROM information_schema.tables
            WHERE table_schema = target_schema AND table_name = tbl
        ) THEN
            EXECUTE format(
                'CREATE TABLE %I.%I (LIKE %I.%I INCLUDING DEFAULTS INCLUDING IDENTITY INCLUDING CONSTRAINTS INCLUDING INDEXES)',
                target_schema, tbl, template_schema, tbl
            );
        END IF;
    END LOOP;

    -- Attach foreign keys if not already present
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_players_account' AND connamespace = to_regnamespace(target_schema)) THEN
        EXECUTE format('ALTER TABLE %I.players ADD CONSTRAINT fk_players_account FOREIGN KEY (account_id) REFERENCES global.accounts(id) ON DELETE CASCADE', target_schema);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_players_race' AND connamespace = to_regnamespace(target_schema)) THEN
        EXECUTE format('ALTER TABLE %I.players ADD CONSTRAINT fk_players_race FOREIGN KEY (race_id) REFERENCES content.character_races(id)', target_schema);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_players_class' AND connamespace = to_regnamespace(target_schema)) THEN
        EXECUTE format('ALTER TABLE %I.players ADD CONSTRAINT fk_players_class FOREIGN KEY (class_id) REFERENCES content.character_classes(id)', target_schema);
    END IF;

    FOREACH tbl IN ARRAY ARRAY[
        'player_stats', 'player_characteristics', 'player_settings', 'player_spells',
        'player_granted_abilities', 'player_currencies', 'player_bank_accounts',
        'player_ignores', 'player_worn_items', 'player_quests', 'player_quest_objectives'
    ] LOOP
        IF NOT EXISTS (
            SELECT 1 FROM pg_constraint
            WHERE conname = 'fk_' || tbl || '_player'
              AND connamespace = to_regnamespace(target_schema)
        ) THEN
            EXECUTE format(
                'ALTER TABLE %I.%I ADD CONSTRAINT %I FOREIGN KEY (player_id) REFERENCES %I.players(id) ON DELETE CASCADE',
                target_schema, tbl, 'fk_' || tbl || '_player', target_schema
            );
        END IF;
    END LOOP;

    -- Attach automatic global.player_realms registration & cleanup triggers
    EXECUTE format('DROP TRIGGER IF EXISTS trg_register_realm_player ON %I.players', target_schema);
    EXECUTE format(
        'CREATE TRIGGER trg_register_realm_player AFTER INSERT ON %I.players FOR EACH ROW EXECUTE FUNCTION global.register_realm_player()',
        target_schema
    );
    EXECUTE format('DROP TRIGGER IF EXISTS trg_unregister_realm_player ON %I.players', target_schema);
    EXECUTE format(
        'CREATE TRIGGER trg_unregister_realm_player AFTER DELETE ON %I.players FOR EACH ROW EXECUTE FUNCTION global.unregister_realm_player()',
        target_schema
    );
END;
$$ LANGUAGE plpgsql;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V012', 'Make global.provision_realm_schema() self-contained with FKs and player registry triggers')
ON CONFLICT (version) DO NOTHING;

COMMIT;
