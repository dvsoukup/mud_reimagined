-- ============================================================================
-- V021: Human-Readable Weapon Types Lookup & Columns
-- ============================================================================
-- Makes numeric MajorMUD weapon codes human-readable directly in PostgreSQL on
-- both `content.character_classes` (class weapon proficiency: e.g. "All Weapons",
-- "Blunt Weapons", "One-Handed Weapons", "Staff & Dagger") and `content.items`
-- (weapon category: "1H Blunt", "2H Blunt", "1H Sharp", "2H Sharp", "Projectile").

BEGIN;

CREATE TABLE IF NOT EXISTS content.weapon_types (
    id integer PRIMARY KEY,
    code text NOT NULL UNIQUE,
    display_name text NOT NULL,
    description text NOT NULL
);

INSERT INTO content.weapon_types (id, code, display_name, description)
VALUES
    (0, '1h_blunt',        '1H Blunt',           'One-handed blunt weapons (maces, clubs, hammers)'),
    (1, '2h_blunt',        '2H Blunt',           'Two-handed blunt weapons (staves, flails, mauls)'),
    (2, '1h_sharp',        '1H Sharp',           'One-handed sharp weapons (swords, daggers, axes)'),
    (3, '2h_sharp',        '2H Sharp',           'Two-handed sharp weapons (greatswords, halberds, bows)'),
    (4, 'one_handed',      'One-Handed Weapons', 'Class proficiency: any one-handed weapon (1H Blunt or 1H Sharp)'),
    (7, 'blunt_weapons',   'Blunt Weapons',      'Class proficiency: blunt weapons only (1H Blunt or 2H Blunt)'),
    (8, 'all_weapons',     'All Weapons',        'Class proficiency: any weapon type'),
    (9, 'staff_and_dagger','Staff & Dagger',     'Class proficiency: staves and daggers only')
ON CONFLICT (id) DO UPDATE SET
    code = EXCLUDED.code,
    display_name = EXCLUDED.display_name,
    description = EXCLUDED.description;

-- Add human-readable weapon_type column to content.character_classes
ALTER TABLE content.character_classes
    ADD COLUMN IF NOT EXISTS weapon_type text;

UPDATE content.character_classes c
SET weapon_type = COALESCE(wt.display_name, 'Weapon #' || c.weapon::text)
FROM content.weapon_types wt
WHERE wt.id = c.weapon;

UPDATE content.character_classes
SET weapon_type = 'Weapon #' || weapon::text
WHERE weapon_type IS NULL;

ALTER TABLE content.character_classes
    ALTER COLUMN weapon_type SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'fk_character_classes_weapon_type'
    ) THEN
        ALTER TABLE content.character_classes
            ADD CONSTRAINT fk_character_classes_weapon_type
            FOREIGN KEY (weapon) REFERENCES content.weapon_types(id);
    END IF;
END $$;

-- Add human-readable weapon_type column to content.items
ALTER TABLE content.items
    ADD COLUMN IF NOT EXISTS weapon_type text;

UPDATE content.items i
SET weapon_type = CASE
    WHEN i.type = 2 THEN 'Projectile'
    WHEN i.type = 1 THEN COALESCE((SELECT wt.display_name FROM content.weapon_types wt WHERE wt.id = i.weapon), 'Weapon')
    ELSE NULL
END;

COMMIT;
