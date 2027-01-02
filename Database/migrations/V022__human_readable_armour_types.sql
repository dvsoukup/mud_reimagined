-- ============================================================================
-- V022: Human-Readable Armour Types Lookup, Columns & Trim Class/Race Names
-- ============================================================================
-- 1. Creates `content.armour_types` mapping MajorMUD armour weight codes (0..9)
--    to human-readable display names and descriptions.
-- 2. Adds `armour_type text` to `content.character_classes` (with FK on `armour`)
--    and `content.items` so armour tiers are immediately readable in PostgreSQL.
-- 3. Trims fixed-width trailing whitespace from `content.character_classes.name`
--    and `content.character_races.name`.

BEGIN;

CREATE TABLE IF NOT EXISTS content.armour_types (
    id integer PRIMARY KEY,
    code text NOT NULL UNIQUE,
    display_name text NOT NULL,
    description text NOT NULL
);

INSERT INTO content.armour_types (id, code, display_name, description)
VALUES
    (0, 'none',            'None',            'Unarmored / accessories (rings, amulets, belts — wearable by any class)'),
    (1, 'cloth',           'Cloth',           'Cloth and silk garments (robes, cotton gloves, sandals)'),
    (2, 'padded',          'Padded',          'Padded and ninja garb (suede gloves, tabi, ninja robes)'),
    (3, 'soft_leather',    'Soft Leather',    'Soft leather armor (leather tunics, caps, gloves)'),
    (4, 'light_leather',   'Light Leather',   'Light leather headwear and garments'),
    (5, 'rigid_leather',   'Rigid Leather',   'Rigid and hardened leather armor'),
    (6, 'studded_leather', 'Studded Leather', 'Studded leather and brigandine armor'),
    (7, 'chainmail',       'Chainmail',       'Chainmail hauberks, coifs, leggings, and gauntlets'),
    (8, 'scalemail',       'Scalemail',       'Scalemail armor, pot-helms, and medium shields'),
    (9, 'platemail',       'Platemail',       'Half-plate, light plate, full plate, and greathelms')
ON CONFLICT (id) DO UPDATE SET
    code = EXCLUDED.code,
    display_name = EXCLUDED.display_name,
    description = EXCLUDED.description;

-- Trim fixed-width DAT trailing whitespace from class and race names
UPDATE content.character_classes
SET name = TRIM(name)
WHERE name IS NOT NULL AND name <> TRIM(name);

UPDATE content.character_races
SET name = TRIM(name)
WHERE name IS NOT NULL AND name <> TRIM(name);

-- Add human-readable armour_type column to content.character_classes
ALTER TABLE content.character_classes
    ADD COLUMN IF NOT EXISTS armour_type text;

UPDATE content.character_classes c
SET armour_type = COALESCE(at.display_name, 'Armour #' || c.armour::text)
FROM content.armour_types at
WHERE at.id = c.armour;

UPDATE content.character_classes
SET armour_type = 'Armour #' || armour::text
WHERE armour_type IS NULL;

ALTER TABLE content.character_classes
    ALTER COLUMN armour_type SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fk_character_classes_armour_type'
    ) THEN
        ALTER TABLE content.character_classes
            ADD CONSTRAINT fk_character_classes_armour_type
            FOREIGN KEY (armour) REFERENCES content.armour_types(id);
    END IF;
END $$;

-- Add human-readable armour_type column to content.items (for armor items with armour code 1..9)
ALTER TABLE content.items
    ADD COLUMN IF NOT EXISTS armour_type text;

UPDATE content.items i
SET armour_type = CASE
    WHEN i.type = 0 AND i.armour > 0 THEN COALESCE((SELECT at.display_name FROM content.armour_types at WHERE at.id = i.armour), 'Armor')
    ELSE NULL
END;

COMMIT;
