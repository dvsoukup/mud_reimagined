-- V013: Convert `<realm_schema>.items.location_type` from raw integer to dedicated enum `global.item_location_type`
-- - Defines `global.item_location_type` with explicit values:
--     ROOM_FLOOR, PLAYER_INVENTORY, ROOM_HIDDEN, MOB_INVENTORY, CORPSE, SHOP_STOCK, CONTAINER
-- - Dynamically converts every active realm schema's `items.location_type` column in place.

BEGIN;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_type t
        JOIN pg_namespace n ON n.oid = t.typnamespace
        WHERE n.nspname = 'global' AND t.typname = 'item_location_type'
    ) THEN
        CREATE TYPE global.item_location_type AS ENUM (
            'ROOM_FLOOR',
            'PLAYER_INVENTORY',
            'ROOM_HIDDEN',
            'MOB_INVENTORY',
            'CORPSE',
            'SHOP_STOCK',
            'CONTAINER'
        );
    END IF;
END $$;

-- Convert every existing realm schema's `items.location_type` column from integer to `global.item_location_type`
DO $$
DECLARE
    realm_schema text;
BEGIN
    FOR realm_schema IN
        SELECT r.schema_name
        FROM global.realms r
        JOIN information_schema.tables t
          ON t.table_schema = r.schema_name AND t.table_name = 'items'
        ORDER BY r.id
    LOOP
        IF EXISTS (
            SELECT 1
            FROM information_schema.columns
            WHERE table_schema = realm_schema
              AND table_name = 'items'
              AND column_name = 'location_type'
              AND udt_name <> 'item_location_type'
        ) THEN
            EXECUTE format(
                $sql$
                ALTER TABLE %I.items
                    ALTER COLUMN location_type DROP DEFAULT,
                    ALTER COLUMN location_type TYPE global.item_location_type USING (
                        CASE location_type::text
                            WHEN '1' THEN 'ROOM_FLOOR'::global.item_location_type
                            WHEN '2' THEN 'PLAYER_INVENTORY'::global.item_location_type
                            WHEN '3' THEN 'ROOM_HIDDEN'::global.item_location_type
                            WHEN '4' THEN 'MOB_INVENTORY'::global.item_location_type
                            WHEN '5' THEN 'CORPSE'::global.item_location_type
                            WHEN '6' THEN 'SHOP_STOCK'::global.item_location_type
                            WHEN '7' THEN 'CONTAINER'::global.item_location_type
                            ELSE 'ROOM_FLOOR'::global.item_location_type
                        END
                    ),
                    ALTER COLUMN location_type SET DEFAULT 'ROOM_FLOOR'::global.item_location_type
                $sql$,
                realm_schema
            );
        END IF;
    END LOOP;
END $$;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V013', 'Add dedicated global.item_location_type enum and convert realm items.location_type')
ON CONFLICT (version) DO NOTHING;

COMMIT;
