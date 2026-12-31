-- Repeatable import -> content normalization pipeline (F-036 / F-041)
-- Transforms raw legacy tables in import.* directly into normalized 3NF content.* tables:
--   - Sifts import.messages into content.messages_combat, messages_monsters, messages_spells,
--     messages_items, and messages_system with semantic columns (no line1/line2/line3).
--   - Sifts import.spells into content.spells (casted player/mob spells only) and
--     content.abilities (non-casted item/monster/room/combat abilities & effects).
--   - Normalizes character_classes, character_races, items, monsters, shops, rooms,
--     text_blocks, actions, and all V001/V003 child tables idempotently.
--   - Uses defensive to_regclass('import.*') guards so partial imports never crash.
--
-- Usage:
--   psql -h localhost -U postgres -d mud_reimagined -v ON_ERROR_STOP=1 -f Database/scripts/import_to_content.sql

BEGIN;

-- ============================================================================
-- 1. Sift import.messages into normalized content.messages_* tables
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.messages') IS NOT NULL THEN
        -- 1a. Weapon hit & miss messages -> content.messages_combat
        IF to_regclass('import.items') IS NOT NULL THEN
            INSERT INTO content.messages_combat (source_legacy_id, message_kind, first_person_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'weapon_hit', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.items i
            JOIN import.messages m ON m.number = i."hit msg"
            WHERE i."hit msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                first_person_text = EXCLUDED.first_person_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_combat (source_legacy_id, message_kind, first_person_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'weapon_miss', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.items i
            JOIN import.messages m ON m.number = i."miss msg"
            WHERE i."miss msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                first_person_text = EXCLUDED.first_person_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;
        END IF;

        -- 1b. Monster attack hit / miss / dodge messages -> content.messages_combat
        -- 1c. Monster movement & death messages -> content.messages_monsters
        IF to_regclass('import.monsters') IS NOT NULL THEN
            INSERT INTO content.messages_combat (source_legacy_id, message_kind, first_person_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'monster_hit', '', COALESCE(m."line 1", ''), COALESCE(m."line 2", '')
            FROM import.monsters mon
            CROSS JOIN LATERAL (
                VALUES (mon."attack hit msg 0"), (mon."attack hit msg 1"), (mon."attack hit msg 2"),
                       (mon."attack hit msg 3"), (mon."attack hit msg 4")
            ) AS v(msg_id)
            JOIN import.messages m ON m.number = v.msg_id
            WHERE v.msg_id > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                first_person_text = EXCLUDED.first_person_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_combat (source_legacy_id, message_kind, first_person_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'monster_miss', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.monsters mon
            CROSS JOIN LATERAL (
                VALUES (mon."attack miss msg 0"), (mon."attack miss msg 1"), (mon."attack miss msg 2"),
                       (mon."attack miss msg 3"), (mon."attack miss msg 4")
            ) AS v(msg_id)
            JOIN import.messages m ON m.number = v.msg_id
            WHERE v.msg_id > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                first_person_text = EXCLUDED.first_person_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_combat (source_legacy_id, message_kind, first_person_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'monster_dodge', COALESCE(m."line 3", ''), COALESCE(m."line 1", ''), COALESCE(m."line 2", '')
            FROM import.monsters mon
            CROSS JOIN LATERAL (
                VALUES (mon."attack dodge msg 0"), (mon."attack dodge msg 1"), (mon."attack dodge msg 2"),
                       (mon."attack dodge msg 3"), (mon."attack dodge msg 4")
            ) AS v(msg_id)
            JOIN import.messages m ON m.number = v.msg_id
            WHERE v.msg_id > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                first_person_text = EXCLUDED.first_person_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_monsters (source_legacy_id, message_kind, enter_room_text, leave_room_text, chase_text, death_text)
            SELECT DISTINCT m.number, 'movement', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", ''), ''
            FROM import.monsters mon
            JOIN import.messages m ON m.number = mon."move msg"
            WHERE mon."move msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                enter_room_text = EXCLUDED.enter_room_text,
                leave_room_text = EXCLUDED.leave_room_text,
                chase_text = EXCLUDED.chase_text;

            INSERT INTO content.messages_monsters (source_legacy_id, message_kind, enter_room_text, leave_room_text, chase_text, death_text)
            SELECT DISTINCT m.number, 'death', '', '', '',
                   COALESCE(NULLIF(trim(m."line 3"), ''), NULLIF(trim(m."line 1"), ''), '')
            FROM import.monsters mon
            JOIN import.messages m ON m.number = mon."death msg"
            WHERE mon."death msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                death_text = EXCLUDED.death_text;
        END IF;

        -- 1d. Spell cast prelude & effect messages -> content.messages_spells
        IF to_regclass('import.spells') IS NOT NULL THEN
            INSERT INTO content.messages_spells (source_legacy_id, message_kind, caster_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'cast_prelude', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.spells s
            JOIN import.messages m ON m.number = s."cast msg a"
            WHERE s."cast msg a" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                caster_text = EXCLUDED.caster_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_spells (source_legacy_id, message_kind, caster_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'cast_effect', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.spells s
            JOIN import.messages m ON m.number = s."cast msg b"
            WHERE s."cast msg b" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                caster_text = EXCLUDED.caster_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;
        END IF;

        -- 1e. Item read/use & destruct messages -> content.messages_items
        IF to_regclass('import.items') IS NOT NULL THEN
            INSERT INTO content.messages_items (source_legacy_id, message_kind, user_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'use_or_read', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.items i
            JOIN import.messages m ON m.number = i."read msg"
            WHERE i."read msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                user_text = EXCLUDED.user_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;

            INSERT INTO content.messages_items (source_legacy_id, message_kind, user_text, target_text, room_observer_text)
            SELECT DISTINCT m.number, 'destruct', COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
            FROM import.items i
            JOIN import.messages m ON m.number = i."distruct msg"
            WHERE i."distruct msg" > 0
            ON CONFLICT (source_legacy_id, message_kind) DO UPDATE SET
                user_text = EXCLUDED.user_text,
                target_text = EXCLUDED.target_text,
                room_observer_text = EXCLUDED.room_observer_text;
        END IF;

        -- 1f. Remaining unreferenced / system messages -> content.messages_system
        INSERT INTO content.messages_system (source_legacy_id, primary_text, secondary_text, tertiary_text)
        SELECT m.number, COALESCE(m."line 1", ''), COALESCE(m."line 2", ''), COALESCE(m."line 3", '')
        FROM import.messages m
        WHERE NOT EXISTS (SELECT 1 FROM content.messages_combat c WHERE c.source_legacy_id = m.number)
          AND NOT EXISTS (SELECT 1 FROM content.messages_monsters mm WHERE mm.source_legacy_id = m.number)
          AND NOT EXISTS (SELECT 1 FROM content.messages_spells ms WHERE ms.source_legacy_id = m.number)
          AND NOT EXISTS (SELECT 1 FROM content.messages_items mi WHERE mi.source_legacy_id = m.number)
        ON CONFLICT (source_legacy_id) DO UPDATE SET
            primary_text = EXCLUDED.primary_text,
            secondary_text = EXCLUDED.secondary_text,
            tertiary_text = EXCLUDED.tertiary_text;
    END IF;
END $$;

-- ============================================================================
-- 2. Sift import.spells -> content.spells (casted) & content.abilities (other)
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.spells') IS NOT NULL THEN
        DROP TABLE IF EXISTS _import_monster_cast_spell_ids;
        CREATE TEMP TABLE _import_monster_cast_spell_ids (spell_id integer PRIMARY KEY) ON COMMIT DROP;

        IF to_regclass('import.monsters') IS NOT NULL THEN
            INSERT INTO _import_monster_cast_spell_ids (spell_id)
            SELECT DISTINCT v.spell_id
            FROM import.monsters mon
            CROSS JOIN LATERAL (
                VALUES (mon."spell number 0"), (mon."spell number 1"), (mon."spell number 2"),
                       (mon."spell number 3"), (mon."spell number 4")
            ) AS v(spell_id)
            WHERE v.spell_id > 0
            ON CONFLICT (spell_id) DO NOTHING;
        END IF;

        DROP TABLE IF EXISTS _import_classified_spells;
        CREATE TEMP TABLE _import_classified_spells ON COMMIT DROP AS
        SELECT
            s.number AS id,
            (
                s."magery a" > 0
                OR (s.mana > 0 AND (s."magery b" > 0 OR COALESCE(trim(s."short name"), '') <> ''))
                OR EXISTS (SELECT 1 FROM _import_monster_cast_spell_ids ms WHERE ms.spell_id = s.number)
                OR EXISTS (SELECT 1 FROM state.player_spells ps WHERE ps.spell_id = s.number)
            ) AS is_casted_spell
        FROM import.spells s;

        -- 2a. Upsert casted player/mob spells into content.spells
        INSERT INTO content.spells (
            id, name, short_name, level, desc_1, desc_2, cast_msg_a_id, cast_msg_b_id,
            msg_style, energy, mana, min_value, max_value, spell_type, resist_type,
            difficulty, target, duration, attack_type, resistability, magery_a, magery_b,
            level_cap, levels_max_increase, max_increase, levels_min_increase, min_increase,
            levels_dur_increase, dur_increase, undefined_01, undefined_02, description
        )
        SELECT
            s.number, s.name, s."short name", s.level, s."desc 1", s."desc 2",
            (SELECT ms.id FROM content.messages_spells ms WHERE ms.source_legacy_id = s."cast msg a" AND ms.message_kind = 'cast_prelude'),
            (SELECT ms.id FROM content.messages_spells ms WHERE ms.source_legacy_id = s."cast msg b" AND ms.message_kind = 'cast_effect'),
            s."msg style", s.energy, s.mana, s.min, s.max, s."spell type", s."type of resists",
            s.difficulty, s.target, s.duration, s."attack type", s."resist ability", s."magery a", s."magery b",
            s."level cap", s."lvls max increase", s."max increase", s."lvls min increase", s."min increase",
            s."lvls dur increase", s."dur increase", s.undefined01, s.undefined02,
            trim(concat_ws(' ', NULLIF(trim(s."desc 1"), ''), NULLIF(trim(s."desc 2"), '')))
        FROM import.spells s
        JOIN _import_classified_spells c ON c.id = s.number AND c.is_casted_spell
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            short_name = EXCLUDED.short_name,
            level = EXCLUDED.level,
            desc_1 = EXCLUDED.desc_1,
            desc_2 = EXCLUDED.desc_2,
            cast_msg_a_id = EXCLUDED.cast_msg_a_id,
            cast_msg_b_id = EXCLUDED.cast_msg_b_id,
            msg_style = EXCLUDED.msg_style,
            energy = EXCLUDED.energy,
            mana = EXCLUDED.mana,
            min_value = EXCLUDED.min_value,
            max_value = EXCLUDED.max_value,
            spell_type = EXCLUDED.spell_type,
            resist_type = EXCLUDED.resist_type,
            difficulty = EXCLUDED.difficulty,
            target = EXCLUDED.target,
            duration = EXCLUDED.duration,
            attack_type = EXCLUDED.attack_type,
            resistability = EXCLUDED.resistability,
            magery_a = EXCLUDED.magery_a,
            magery_b = EXCLUDED.magery_b,
            level_cap = EXCLUDED.level_cap,
            levels_max_increase = EXCLUDED.levels_max_increase,
            max_increase = EXCLUDED.max_increase,
            levels_min_increase = EXCLUDED.levels_min_increase,
            min_increase = EXCLUDED.min_increase,
            levels_dur_increase = EXCLUDED.levels_dur_increase,
            dur_increase = EXCLUDED.dur_increase,
            description = EXCLUDED.description;

        -- Refresh spell_abilities for casted spells
        DELETE FROM content.spell_abilities sa
        WHERE EXISTS (SELECT 1 FROM _import_classified_spells c WHERE c.id = sa.spell_id AND c.is_casted_spell);

        INSERT INTO content.spell_abilities (spell_id, slot_index, ability_id, ability_value)
        SELECT s.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.spells s
        JOIN _import_classified_spells c ON c.id = s.number AND c.is_casted_spell
        CROSS JOIN LATERAL (
            VALUES
                (0, s."ability 0", s."ability value 0"), (1, s."ability 1", s."ability value 1"),
                (2, s."ability 2", s."ability value 2"), (3, s."ability 3", s."ability value 3"),
                (4, s."ability 4", s."ability value 4"), (5, s."ability 5", s."ability value 5"),
                (6, s."ability 6", s."ability value 6"), (7, s."ability 7", s."ability value 7"),
                (8, s."ability 8", s."ability value 8"), (9, s."ability 9", s."ability value 9")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;

        -- 2b. Upsert non-casted entries into content.abilities
        INSERT INTO content.abilities (
            id, name, short_name, ability_category, level, desc_1, desc_2,
            cast_msg_a_id, cast_msg_b_id, msg_style, energy, mana,
            min_value, max_value, effect_type, resist_type, difficulty, target, duration,
            attack_type, resistability, level_cap,
            levels_max_increase, max_increase, levels_min_increase, min_increase,
            levels_dur_increase, dur_increase, description
        )
        SELECT
            s.number, s.name, s."short name",
            CASE
                WHEN to_regclass('import.monsters') IS NOT NULL AND EXISTS (
                    SELECT 1 FROM import.monsters m
                    WHERE s.number IN (m."attack hit spell 0", m."attack hit spell 1", m."attack hit spell 2", m."attack hit spell 3", m."attack hit spell 4")
                       OR (m."attack type 0" = 2 AND m."attack accu/spell 0" = s.number)
                       OR (m."attack type 1" = 2 AND m."attack accu/spell 1" = s.number)
                       OR (m."attack type 2" = 2 AND m."attack accu/spell 2" = s.number)
                       OR (m."attack type 3" = 2 AND m."attack accu/spell 3" = s.number)
                       OR (m."attack type 4" = 2 AND m."attack accu/spell 4" = s.number)
                ) THEN 'combat_proc'
                WHEN to_regclass('import.monsters') IS NOT NULL AND EXISTS (
                    SELECT 1 FROM import.monsters m WHERE m."death spell" = s.number OR m."create spell" = s.number
                ) THEN 'monster_trigger'
                WHEN to_regclass('import.rooms') IS NOT NULL AND EXISTS (
                    SELECT 1 FROM import.rooms r WHERE r.spell = s.number
                ) THEN 'room_effect'
                WHEN to_regclass('import.items') IS NOT NULL AND EXISTS (
                    SELECT 1 FROM import.items i
                    WHERE s.number IN (i."negate 0", i."negate 1", i."negate 2", i."negate 3", i."negate 4",
                                       i."negate 5", i."negate 6", i."negate 7", i."negate 8", i."negate 9")
                ) THEN 'item_effect'
                ELSE 'general'
            END,
            s.level, s."desc 1", s."desc 2",
            (SELECT ms.id FROM content.messages_spells ms WHERE ms.source_legacy_id = s."cast msg a" AND ms.message_kind = 'cast_prelude'),
            (SELECT ms.id FROM content.messages_spells ms WHERE ms.source_legacy_id = s."cast msg b" AND ms.message_kind = 'cast_effect'),
            s."msg style", s.energy, s.mana,
            s.min, s.max, s."spell type", s."type of resists", s.difficulty, s.target, s.duration,
            s."attack type", s."resist ability", s."level cap",
            s."lvls max increase", s."max increase", s."lvls min increase", s."min increase",
            s."lvls dur increase", s."dur increase",
            trim(concat_ws(' ', NULLIF(trim(s."desc 1"), ''), NULLIF(trim(s."desc 2"), '')))
        FROM import.spells s
        JOIN _import_classified_spells c ON c.id = s.number AND NOT c.is_casted_spell
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            short_name = EXCLUDED.short_name,
            ability_category = EXCLUDED.ability_category,
            level = EXCLUDED.level,
            desc_1 = EXCLUDED.desc_1,
            desc_2 = EXCLUDED.desc_2,
            cast_msg_a_id = EXCLUDED.cast_msg_a_id,
            cast_msg_b_id = EXCLUDED.cast_msg_b_id,
            msg_style = EXCLUDED.msg_style,
            energy = EXCLUDED.energy,
            mana = EXCLUDED.mana,
            min_value = EXCLUDED.min_value,
            max_value = EXCLUDED.max_value,
            effect_type = EXCLUDED.effect_type,
            resist_type = EXCLUDED.resist_type,
            difficulty = EXCLUDED.difficulty,
            target = EXCLUDED.target,
            duration = EXCLUDED.duration,
            attack_type = EXCLUDED.attack_type,
            resistability = EXCLUDED.resistability,
            level_cap = EXCLUDED.level_cap,
            levels_max_increase = EXCLUDED.levels_max_increase,
            max_increase = EXCLUDED.max_increase,
            levels_min_increase = EXCLUDED.levels_min_increase,
            min_increase = EXCLUDED.min_increase,
            levels_dur_increase = EXCLUDED.levels_dur_increase,
            dur_increase = EXCLUDED.dur_increase,
            description = EXCLUDED.description;

        -- Refresh ability_effects for non-casted abilities
        DELETE FROM content.ability_effects ae
        WHERE EXISTS (SELECT 1 FROM _import_classified_spells c WHERE c.id = ae.ability_id AND NOT c.is_casted_spell);

        INSERT INTO content.ability_effects (ability_id, slot_index, effect_code, effect_value)
        SELECT s.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.spells s
        JOIN _import_classified_spells c ON c.id = s.number AND NOT c.is_casted_spell
        CROSS JOIN LATERAL (
            VALUES
                (0, s."ability 0", s."ability value 0"), (1, s."ability 1", s."ability value 1"),
                (2, s."ability 2", s."ability value 2"), (3, s."ability 3", s."ability value 3"),
                (4, s."ability 4", s."ability value 4"), (5, s."ability 5", s."ability value 5"),
                (6, s."ability 6", s."ability value 6"), (7, s."ability 7", s."ability value 7"),
                (8, s."ability 8", s."ability value 8"), (9, s."ability 9", s."ability value 9")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;
    END IF;
END $$;

-- ============================================================================
-- 3. Upsert character_classes & character_class_abilities
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.classes') IS NOT NULL THEN
        INSERT INTO content.character_classes (
            id, name, min_hp, max_hp, exp_percent, magic_type, magic_level, weapon, armour, combat, title_text_id
        )
        SELECT
            number, name, "min hp", "max hp", "exp %", "magic type", "magic lvl", weapon, armour, combat, "title text"
        FROM import.classes
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            min_hp = EXCLUDED.min_hp,
            max_hp = EXCLUDED.max_hp,
            exp_percent = EXCLUDED.exp_percent,
            magic_type = EXCLUDED.magic_type,
            magic_level = EXCLUDED.magic_level,
            weapon = EXCLUDED.weapon,
            armour = EXCLUDED.armour,
            combat = EXCLUDED.combat,
            title_text_id = EXCLUDED.title_text_id;

        DELETE FROM content.character_class_abilities;
        INSERT INTO content.character_class_abilities (class_id, slot_index, ability_id, ability_value)
        SELECT c.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.classes c
        CROSS JOIN LATERAL (
            VALUES
                (0, c."ability 0", c."ability value 0"),
                (1, c."ability 1", c."ability value 1"),
                (2, c."ability 2", c."ability value 2"),
                (3, c."ability 3", c."ability value 3"),
                (4, c."ability 4", c."ability value 4"),
                (5, c."ability 5", c."ability value 5"),
                (6, c."ability 6", c."ability value 6"),
                (7, c."ability 7", c."ability value 7"),
                (8, c."ability 8", c."ability value 8"),
                (9, c."ability 9", c."ability value 9")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;
    END IF;
END $$;

-- ============================================================================
-- 4. Upsert character_races, character_race_stat_bounds & character_race_abilities
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.races') IS NOT NULL THEN
        INSERT INTO content.character_races (id, name, hp_bonus, cp, exp_percent)
        SELECT number, name, "hp bonus", cp, "exp %"
        FROM import.races
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            hp_bonus = EXCLUDED.hp_bonus,
            cp = EXCLUDED.cp,
            exp_percent = EXCLUDED.exp_percent;

        INSERT INTO content.character_race_stat_bounds (race_id, stat_key, min_value, max_value)
        SELECT r.number, v.stat_key, v.min_val, v.max_val
        FROM import.races r
        CROSS JOIN LATERAL (
            VALUES
                ('intellect', r."min int", r."max int"),
                ('willpower', r."min wil", r."max wil"),
                ('strength',  r."min str", r."max str"),
                ('health',    r."min hea", r."max hea"),
                ('agility',   r."min agl", r."max agl"),
                ('charm',     r."min chm", r."max chm")
        ) AS v(stat_key, min_val, max_val)
        ON CONFLICT (race_id, stat_key) DO UPDATE SET
            min_value = EXCLUDED.min_value,
            max_value = EXCLUDED.max_value;

        DELETE FROM content.character_race_abilities;
        INSERT INTO content.character_race_abilities (race_id, slot_index, ability_id, ability_value)
        SELECT r.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.races r
        CROSS JOIN LATERAL (
            VALUES
                (0, r."ability 0", r."ability value 0"),
                (1, r."ability 1", r."ability value 1"),
                (2, r."ability 2", r."ability value 2"),
                (3, r."ability 3", r."ability value 3"),
                (4, r."ability 4", r."ability value 4"),
                (5, r."ability 5", r."ability value 5"),
                (6, r."ability 6", r."ability value 6"),
                (7, r."ability 7", r."ability value 7"),
                (8, r."ability 8", r."ability value 8"),
                (9, r."ability 9", r."ability value 9")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;
    END IF;
END $$;

-- ============================================================================
-- 5. Upsert items & normalized item child tables
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.items') IS NOT NULL THEN
        INSERT INTO content.items (
            id, name, game_limit, weight, type, uses, cost, cost_type, min_hit, max_hit,
            ac, dr, weapon, armour, worn_on, accuracy, gettable, req_str, speed, robable,
            hit_msg_id, miss_msg_id, read_msg_id, destruct_msg_id,
            not_droppable, destroy_on_death, retain_after_uses, description
        )
        SELECT
            i.number, i.name, i."game limit", i.weight, i.type, i.uses, i.cost, i."cost type",
            i."min hit", i."max hit", i.ac, i.dr, i.weapon, i.armour, i."worn on", i.accuracy,
            i.gettable, i."req str", i.speed, i.robable,
            (SELECT mc.id FROM content.messages_combat mc WHERE mc.source_legacy_id = i."hit msg" AND mc.message_kind = 'weapon_hit'),
            (SELECT mc.id FROM content.messages_combat mc WHERE mc.source_legacy_id = i."miss msg" AND mc.message_kind = 'weapon_miss'),
            (SELECT mi.id FROM content.messages_items mi WHERE mi.source_legacy_id = i."read msg" AND mi.message_kind = 'use_or_read'),
            (SELECT mi.id FROM content.messages_items mi WHERE mi.source_legacy_id = i."distruct msg" AND mi.message_kind = 'destruct'),
            i."not droppable", i."destroy on death", i."retain after uses",
            trim(concat_ws(' ', NULLIF(trim(i.desc1), ''), NULLIF(trim(i.desc2), ''), NULLIF(trim(i.desc3), ''),
                                NULLIF(trim(i.desc4), ''), NULLIF(trim(i.desc5), ''), NULLIF(trim(i.desc6), '')))
        FROM import.items i
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            game_limit = EXCLUDED.game_limit,
            weight = EXCLUDED.weight,
            type = EXCLUDED.type,
            uses = EXCLUDED.uses,
            cost = EXCLUDED.cost,
            cost_type = EXCLUDED.cost_type,
            min_hit = EXCLUDED.min_hit,
            max_hit = EXCLUDED.max_hit,
            ac = EXCLUDED.ac,
            dr = EXCLUDED.dr,
            weapon = EXCLUDED.weapon,
            armour = EXCLUDED.armour,
            worn_on = EXCLUDED.worn_on,
            accuracy = EXCLUDED.accuracy,
            gettable = EXCLUDED.gettable,
            req_str = EXCLUDED.req_str,
            speed = EXCLUDED.speed,
            robable = EXCLUDED.robable,
            hit_msg_id = EXCLUDED.hit_msg_id,
            miss_msg_id = EXCLUDED.miss_msg_id,
            read_msg_id = EXCLUDED.read_msg_id,
            destruct_msg_id = EXCLUDED.destruct_msg_id,
            not_droppable = EXCLUDED.not_droppable,
            destroy_on_death = EXCLUDED.destroy_on_death,
            retain_after_uses = EXCLUDED.retain_after_uses,
            description = EXCLUDED.description;

        -- Sync item_allowed_classes
        DELETE FROM content.item_allowed_classes;
        INSERT INTO content.item_allowed_classes (item_id, class_id)
        SELECT DISTINCT i.number, v.class_id
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES
                (i."class 0"), (i."class 1"), (i."class 2"), (i."class 3"), (i."class 4"),
                (i."class 5"), (i."class 6"), (i."class 7"), (i."class 8"), (i."class 9")
        ) AS v(class_id)
        WHERE v.class_id > 0
          AND EXISTS (SELECT 1 FROM content.character_classes cc WHERE cc.id = v.class_id);

        -- Sync item_allowed_races
        DELETE FROM content.item_allowed_races;
        INSERT INTO content.item_allowed_races (item_id, race_id)
        SELECT DISTINCT i.number, v.race_id
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES
                (i."race 0"), (i."race 1"), (i."race 2"), (i."race 3"), (i."race 4"),
                (i."race 5"), (i."race 6"), (i."race 7"), (i."race 8"), (i."race 9")
        ) AS v(race_id)
        WHERE v.race_id > 0
          AND EXISTS (SELECT 1 FROM content.character_races cr WHERE cr.id = v.race_id);

        -- Sync item_abilities
        DELETE FROM content.item_abilities;
        INSERT INTO content.item_abilities (item_id, slot_index, ability_id, ability_value)
        SELECT i.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES
                (0,  i."ability 0",  i."ability value 0"),
                (1,  i."ability 1",  i."ability value 1"),
                (2,  i."ability 2",  i."ability value 2"),
                (3,  i."ability 3",  i."ability value 3"),
                (4,  i."ability 4",  i."ability value 4"),
                (5,  i."ability 5",  i."ability value 5"),
                (6,  i."ability 6",  i."ability value 6"),
                (7,  i."ability 7",  i."ability value 7"),
                (8,  i."ability 8",  i."ability value 8"),
                (9,  i."ability 9",  i."ability value 9"),
                (10, i."ability 10", i."ability value 10"),
                (11, i."ability 11", i."ability value 11"),
                (12, i."ability 12", i."ability value 12"),
                (13, i."ability 13", i."ability value 13"),
                (14, i."ability 14", i."ability value 14"),
                (15, i."ability 15", i."ability value 15"),
                (16, i."ability 16", i."ability value 16"),
                (17, i."ability 17", i."ability value 17"),
                (18, i."ability 18", i."ability value 18"),
                (19, i."ability 19", i."ability value 19")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;

        -- Sync item_open_currencies
        DELETE FROM content.item_open_currencies;
        INSERT INTO content.item_open_currencies (item_id, currency_type, amount)
        SELECT i.number, v.currency_type, v.amount
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES
                ('copper',   i.opencopper),
                ('silver',   i.opensilver),
                ('gold',     i.opengold),
                ('platinum', i.openplatinum),
                ('runic',    i.openrunic)
        ) AS v(currency_type, amount)
        WHERE v.amount <> 0;

        -- Sync item_negated_spells & item_negated_abilities
        DELETE FROM content.item_negated_spells;
        INSERT INTO content.item_negated_spells (item_id, spell_id)
        SELECT DISTINCT i.number, v.spell_id
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES (i."negate 0"), (i."negate 1"), (i."negate 2"), (i."negate 3"), (i."negate 4"),
                   (i."negate 5"), (i."negate 6"), (i."negate 7"), (i."negate 8"), (i."negate 9")
        ) AS v(spell_id)
        WHERE v.spell_id > 0
          AND EXISTS (SELECT 1 FROM content.spells s WHERE s.id = v.spell_id);

        DELETE FROM content.item_negated_abilities;
        INSERT INTO content.item_negated_abilities (item_id, ability_id)
        SELECT DISTINCT i.number, v.ability_id
        FROM import.items i
        CROSS JOIN LATERAL (
            VALUES (i."negate 0"), (i."negate 1"), (i."negate 2"), (i."negate 3"), (i."negate 4"),
                   (i."negate 5"), (i."negate 6"), (i."negate 7"), (i."negate 8"), (i."negate 9")
        ) AS v(ability_id)
        WHERE v.ability_id > 0
          AND EXISTS (SELECT 1 FROM content.abilities a WHERE a.id = v.ability_id);
    END IF;
END $$;

-- ============================================================================
-- 6. Upsert monsters & normalized monster child tables
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.monsters') IS NOT NULL THEN
        INSERT INTO content.monsters (
            id, name, monster_group, monster_index, weapon_number, ac, dr, follow, mr,
            hit_points, hp_regen, energy, game_limit, charm_level, charm_resist,
            backstab_defense, active, type, undead, alignment, gender, regen_time,
            date_killed, time_killed, move_msg_id, death_msg_id,
            greet_text_id, desc_text_id, talk_text_id, death_spell_id, create_spell_id,
            description, exp
        )
        SELECT
            m.number, m.name, m."group", m.index, m."weapon number", m.ac, m.dr, m.follow, m.mr,
            m."hit points", m."hp regen", m.energy, m."game limit", m."charm lvl", m."charm res",
            m."bs defense", m.active, m.type, m.undead, m.alignment, m.gender, m."regen time",
            m."date killed", m."time killed",
            (SELECT mm.id FROM content.messages_monsters mm WHERE mm.source_legacy_id = m."move msg" AND mm.message_kind = 'movement'),
            (SELECT mm.id FROM content.messages_monsters mm WHERE mm.source_legacy_id = m."death msg" AND mm.message_kind = 'death'),
            m."greet txt", m."desc txt", m."talk txt", m."death spell", m."create spell",
            trim(concat_ws(' ', NULLIF(trim(m."desc 1"), ''), NULLIF(trim(m."desc 2"), ''),
                                NULLIF(trim(m."desc 3"), ''), NULLIF(trim(m."desc 4"), ''))),
            COALESCE(m.experience, 0) * GREATEST(COALESCE(m."exp multiplier", 1), 1)
        FROM import.monsters m
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            monster_group = EXCLUDED.monster_group,
            monster_index = EXCLUDED.monster_index,
            weapon_number = EXCLUDED.weapon_number,
            ac = EXCLUDED.ac,
            dr = EXCLUDED.dr,
            follow = EXCLUDED.follow,
            mr = EXCLUDED.mr,
            hit_points = EXCLUDED.hit_points,
            hp_regen = EXCLUDED.hp_regen,
            energy = EXCLUDED.energy,
            game_limit = EXCLUDED.game_limit,
            charm_level = EXCLUDED.charm_level,
            charm_resist = EXCLUDED.charm_resist,
            backstab_defense = EXCLUDED.backstab_defense,
            active = EXCLUDED.active,
            type = EXCLUDED.type,
            undead = EXCLUDED.undead,
            alignment = EXCLUDED.alignment,
            gender = EXCLUDED.gender,
            regen_time = EXCLUDED.regen_time,
            move_msg_id = EXCLUDED.move_msg_id,
            death_msg_id = EXCLUDED.death_msg_id,
            greet_text_id = EXCLUDED.greet_text_id,
            desc_text_id = EXCLUDED.desc_text_id,
            talk_text_id = EXCLUDED.talk_text_id,
            death_spell_id = EXCLUDED.death_spell_id,
            create_spell_id = EXCLUDED.create_spell_id,
            description = EXCLUDED.description,
            exp = EXCLUDED.exp;

        -- Sync monster_attacks with normalized messages_combat FKs
        DELETE FROM content.monster_attacks;
        INSERT INTO content.monster_attacks (
            monster_id, slot_index, attack_type, accuracy_spell, attack_percent,
            min_hit_cast_percent, max_hit_cast_level, hit_msg_id, dodge_msg_id,
            miss_msg_id, energy, hit_spell_id
        )
        SELECT
            m.number, v.slot_index, v.attack_type, v.accuracy_spell, v.attack_percent,
            v.min_hit_cast_percent, v.max_hit_cast_level,
            (SELECT mc.id FROM content.messages_combat mc WHERE mc.source_legacy_id = v.hit_msg_id AND mc.message_kind = 'monster_hit'),
            (SELECT mc.id FROM content.messages_combat mc WHERE mc.source_legacy_id = v.dodge_msg_id AND mc.message_kind = 'monster_dodge'),
            (SELECT mc.id FROM content.messages_combat mc WHERE mc.source_legacy_id = v.miss_msg_id AND mc.message_kind = 'monster_miss'),
            v.energy, v.hit_spell_id
        FROM import.monsters m
        CROSS JOIN LATERAL (
            VALUES
                (0, m."attack type 0", m."attack accu/spell 0", m."attack % 0", m."attack min hit/cast % 0", m."attack max hit/cast lvl 0", m."attack hit msg 0", m."attack dodge msg 0", m."attack miss msg 0", m."attack energy 0", m."attack hit spell 0"),
                (1, m."attack type 1", m."attack accu/spell 1", m."attack % 1", m."attack min hit/cast % 1", m."attack max hit/cast lvl 1", m."attack hit msg 1", m."attack dodge msg 1", m."attack miss msg 1", m."attack energy 1", m."attack hit spell 1"),
                (2, m."attack type 2", m."attack accu/spell 2", m."attack % 2", m."attack min hit/cast % 2", m."attack max hit/cast lvl 2", m."attack hit msg 2", m."attack dodge msg 2", m."attack miss msg 2", m."attack energy 2", m."attack hit spell 2"),
                (3, m."attack type 3", m."attack accu/spell 3", m."attack % 3", m."attack min hit/cast % 3", m."attack max hit/cast lvl 3", m."attack hit msg 3", m."attack dodge msg 3", m."attack miss msg 3", m."attack energy 3", m."attack hit spell 3"),
                (4, m."attack type 4", m."attack accu/spell 4", m."attack % 4", m."attack min hit/cast % 4", m."attack max hit/cast lvl 4", m."attack hit msg 4", m."attack dodge msg 4", m."attack miss msg 4", m."attack energy 4", m."attack hit spell 4")
        ) AS v(slot_index, attack_type, accuracy_spell, attack_percent, min_hit_cast_percent, max_hit_cast_level, hit_msg_id, dodge_msg_id, miss_msg_id, energy, hit_spell_id)
        WHERE v.attack_type <> 0 OR v.attack_percent <> 0 OR v.accuracy_spell <> 0;

        -- Sync monster_spells (only casted spells in content.spells)
        DELETE FROM content.monster_spells;
        INSERT INTO content.monster_spells (monster_id, slot_index, spell_id, cast_percent, cast_level)
        SELECT m.number, v.slot_index, v.spell_id, v.cast_percent, v.cast_level
        FROM import.monsters m
        CROSS JOIN LATERAL (
            VALUES
                (0, m."spell number 0", m."spell cast % 0", m."spell cast lvl 0"),
                (1, m."spell number 1", m."spell cast % 1", m."spell cast lvl 1"),
                (2, m."spell number 2", m."spell cast % 2", m."spell cast lvl 2"),
                (3, m."spell number 3", m."spell cast % 3", m."spell cast lvl 3"),
                (4, m."spell number 4", m."spell cast % 4", m."spell cast lvl 4")
        ) AS v(slot_index, spell_id, cast_percent, cast_level)
        WHERE v.spell_id > 0
          AND EXISTS (SELECT 1 FROM content.spells s WHERE s.id = v.spell_id);

        -- Sync monster_loot_items
        DELETE FROM content.monster_loot_items;
        INSERT INTO content.monster_loot_items (monster_id, slot_index, item_id, uses, drop_percent)
        SELECT m.number, v.slot_index, v.item_id, v.uses, v.drop_percent
        FROM import.monsters m
        CROSS JOIN LATERAL (
            VALUES
                (0, m."item number 0", m."item uses 0", m."item drop % 0"),
                (1, m."item number 1", m."item uses 1", m."item drop % 1"),
                (2, m."item number 2", m."item uses 2", m."item drop % 2"),
                (3, m."item number 3", m."item uses 3", m."item drop % 3"),
                (4, m."item number 4", m."item uses 4", m."item drop % 4"),
                (5, m."item number 5", m."item uses 5", m."item drop % 5"),
                (6, m."item number 6", m."item uses 6", m."item drop % 6"),
                (7, m."item number 7", m."item uses 7", m."item drop % 7"),
                (8, m."item number 8", m."item uses 8", m."item drop % 8"),
                (9, m."item number 9", m."item uses 9", m."item drop % 9")
        ) AS v(slot_index, item_id, uses, drop_percent)
        WHERE v.item_id > 0
          AND EXISTS (SELECT 1 FROM content.items ci WHERE ci.id = v.item_id);

        -- Sync monster_abilities
        DELETE FROM content.monster_abilities;
        INSERT INTO content.monster_abilities (monster_id, slot_index, ability_id, ability_value)
        SELECT m.number, v.slot_index, v.ability_id, v.ability_value
        FROM import.monsters m
        CROSS JOIN LATERAL (
            VALUES
                (0, m."ability 0", m."ability value 0"),
                (1, m."ability 1", m."ability value 1"),
                (2, m."ability 2", m."ability value 2"),
                (3, m."ability 3", m."ability value 3"),
                (4, m."ability 4", m."ability value 4"),
                (5, m."ability 5", m."ability value 5"),
                (6, m."ability 6", m."ability value 6"),
                (7, m."ability 7", m."ability value 7"),
                (8, m."ability 8", m."ability value 8"),
                (9, m."ability 9", m."ability value 9")
        ) AS v(slot_index, ability_id, ability_value)
        WHERE v.ability_id <> 0;

        -- Sync monster_currencies
        DELETE FROM content.monster_currencies;
        INSERT INTO content.monster_currencies (monster_id, currency_type, amount)
        SELECT m.number, v.currency_type, v.amount
        FROM import.monsters m
        CROSS JOIN LATERAL (
            VALUES
                ('copper',   m.copper),
                ('silver',   m.silver),
                ('gold',     m.gold),
                ('platinum', m.platinum),
                ('runic',    m.runic)
        ) AS v(currency_type, amount)
        WHERE v.amount <> 0;
    END IF;
END $$;

-- ============================================================================
-- 7. Upsert shops & shop_items
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.shops') IS NOT NULL THEN
        INSERT INTO content.shops (
            id, name, desc_a, desc_b, desc_c, type, min_level, max_level, markup, class_limit
        )
        SELECT
            s.number, s.name, s."desc a", s."desc b", s."desc c",
            s.type, s."min lvl", s."max lvl", s.markup, s."class limit"
        FROM import.shops s
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            desc_a = EXCLUDED.desc_a,
            desc_b = EXCLUDED.desc_b,
            desc_c = EXCLUDED.desc_c,
            type = EXCLUDED.type,
            min_level = EXCLUDED.min_level,
            max_level = EXCLUDED.max_level,
            markup = EXCLUDED.markup,
            class_limit = EXCLUDED.class_limit;

        DELETE FROM content.shop_items;
        INSERT INTO content.shop_items (
            shop_id, item_id, max_stock, normal_stock, regen_time, regen_number, regen_percent
        )
        SELECT
            s.number, v.item_id, v.max_stock, v.normal_stock, v.regen_time, v.regen_number, v.regen_percent
        FROM import.shops s
        CROSS JOIN LATERAL (
            VALUES
                (s."item 0",  s."max 0",  s."normal 0",  s."regen time 0",  s."regen number0",  s."regen %0"),
                (s."item 1",  s."max 1",  s."normal 1",  s."regen time 1",  s."regen number1",  s."regen %1"),
                (s."item 2",  s."max 2",  s."normal 2",  s."regen time 2",  s."regen number2",  s."regen %2"),
                (s."item 3",  s."max 3",  s."normal 3",  s."regen time 3",  s."regen number3",  s."regen %3"),
                (s."item 4",  s."max 4",  s."normal 4",  s."regen time 4",  s."regen number4",  s."regen %4"),
                (s."item 5",  s."max 5",  s."normal 5",  s."regen time 5",  s."regen number5",  s."regen %5"),
                (s."item 6",  s."max 6",  s."normal 6",  s."regen time 6",  s."regen number6",  s."regen %6"),
                (s."item 7",  s."max 7",  s."normal 7",  s."regen time 7",  s."regen number7",  s."regen %7"),
                (s."item 8",  s."max 8",  s."normal 8",  s."regen time 8",  s."regen number8",  s."regen %8"),
                (s."item 9",  s."max 9",  s."normal 9",  s."regen time 9",  s."regen number9",  s."regen %9"),
                (s."item 10", s."max 10", s."normal 10", s."regen time 10", s."regen number10", s."regen %10"),
                (s."item 11", s."max 11", s."normal 11", s."regen time 11", s."regen number11", s."regen %11"),
                (s."item 12", s."max 12", s."normal 12", s."regen time 12", s."regen number12", s."regen %12"),
                (s."item 13", s."max 13", s."normal 13", s."regen time 13", s."regen number13", s."regen %13"),
                (s."item 14", s."max 14", s."normal 14", s."regen time 14", s."regen number14", s."regen %14"),
                (s."item 15", s."max 15", s."normal 15", s."regen time 15", s."regen number15", s."regen %15"),
                (s."item 16", s."max 16", s."normal 16", s."regen time 16", s."regen number16", s."regen %16"),
                (s."item 17", s."max 17", s."normal 17", s."regen time 17", s."regen number17", s."regen %17"),
                (s."item 18", s."max 18", s."normal 18", s."regen time 18", s."regen number18", s."regen %18"),
                (s."item 19", s."max 19", s."normal 19", s."regen time 19", s."regen number19", s."regen %19")
        ) AS v(item_id, max_stock, normal_stock, regen_time, regen_number, regen_percent)
        WHERE v.item_id > 0
          AND EXISTS (SELECT 1 FROM content.items ci WHERE ci.id = v.item_id);
    END IF;
END $$;

-- ============================================================================
-- 8. Upsert rooms, room_exits, room_placed_items & room_hidden_currencies
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.rooms') IS NOT NULL THEN
        -- Ensure rooms surrogate sequence is ahead of existing max(id) before upserting
        IF pg_get_serial_sequence('content.rooms', 'id') IS NOT NULL THEN
            PERFORM setval(
                pg_get_serial_sequence('content.rooms', 'id'),
                COALESCE((SELECT max(id) FROM content.rooms), 0) + 1,
                false
            );
        END IF;

        INSERT INTO content.rooms (
            map_number, room_number, ansi_map, type, shop_number, ganghouse_number,
            monster_type, min_index, max_index, max_regen, max_area, control_room,
            light, attributes, death_room, exit_room, command_text_id, delay,
            perm_npc_id, spell_id, description, name
        )
        SELECT
            r."map number", r."room number", r.ansimap, r.type, r."shop number", r."gang house number",
            r."mon type", r."min index", r."max index", r."max regen", r."max area", r."control room",
            r.light, r.attributes, r."death room", r."exit room", r."command text", r.delay,
            r."perm npc", r.spell,
            trim(concat_ws(' ',
                NULLIF(trim(r."desc 0"), ''), NULLIF(trim(r."desc 1"), ''), NULLIF(trim(r."desc 2"), ''),
                NULLIF(trim(r."desc 3"), ''), NULLIF(trim(r."desc 4"), ''), NULLIF(trim(r."desc 5"), ''),
                NULLIF(trim(r."desc 6"), '')
            )),
            trim(COALESCE(r.name, ''))
        FROM import.rooms r
        WHERE r."map number" IS NOT NULL AND r."room number" IS NOT NULL
        ON CONFLICT (map_number, room_number) DO UPDATE SET
            ansi_map = EXCLUDED.ansi_map,
            type = EXCLUDED.type,
            shop_number = EXCLUDED.shop_number,
            ganghouse_number = EXCLUDED.ganghouse_number,
            monster_type = EXCLUDED.monster_type,
            min_index = EXCLUDED.min_index,
            max_index = EXCLUDED.max_index,
            max_regen = EXCLUDED.max_regen,
            max_area = EXCLUDED.max_area,
            control_room = EXCLUDED.control_room,
            light = EXCLUDED.light,
            attributes = EXCLUDED.attributes,
            death_room = EXCLUDED.death_room,
            exit_room = EXCLUDED.exit_room,
            command_text_id = EXCLUDED.command_text_id,
            delay = EXCLUDED.delay,
            perm_npc_id = EXCLUDED.perm_npc_id,
            spell_id = EXCLUDED.spell_id,
            description = EXCLUDED.description,
            name = EXCLUDED.name;

        -- Sync normalized human-readable room attributes if V015 tables exist
        IF to_regclass('content.rooms_attributes') IS NOT NULL
           AND to_regclass('content.room_attribute_types') IS NOT NULL THEN
            DELETE FROM content.rooms_attributes;
            INSERT INTO content.rooms_attributes (room_id, attribute_code)
            SELECT r.id, t.code
            FROM content.rooms r
            JOIN content.room_attribute_types t
              ON (COALESCE(r.attributes, 0) & t.bit_mask) <> 0
            ON CONFLICT (room_id, attribute_code) DO NOTHING;
        END IF;

        -- Sync room_exits (exit_type_id = 8 crosses maps using param_1 as destination map_number)
        DELETE FROM content.room_exits;
        INSERT INTO content.room_exits (
            room_exit_id, room_id, leads_to_room_id, exit_direction, exit_type_id,
            param_1, param_2, param_3, param_4
        )
        SELECT
            row_number() OVER (ORDER BY src.id, v.exit_direction)::integer AS room_exit_id,
            src.id AS room_id,
            dst.id AS leads_to_room_id,
            v.exit_direction::smallint,
            v.exit_type_id,
            v.param_1,
            v.param_2,
            v.param_3,
            v.param_4
        FROM import.rooms r
        JOIN content.rooms src
          ON src.map_number = r."map number" AND src.room_number = r."room number"
        CROSS JOIN LATERAL (
            VALUES
                (0, r."exit 0", r."type 0", r."para1 0", r."para2 0", r."para3 0", r."para4 0"),
                (1, r."exit 1", r."type 1", r."para1 1", r."para2 1", r."para3 1", r."para4 1"),
                (2, r."exit 2", r."type 2", r."para1 2", r."para2 2", r."para3 2", r."para4 2"),
                (3, r."exit 3", r."type 3", r."para1 3", r."para2 3", r."para3 3", r."para4 3"),
                (4, r."exit 4", r."type 4", r."para1 4", r."para2 4", r."para3 4", r."para4 4"),
                (5, r."exit 5", r."type 5", r."para1 5", r."para2 5", r."para3 5", r."para4 5"),
                (6, r."exit 6", r."type 6", r."para1 6", r."para2 6", r."para3 6", r."para4 6"),
                (7, r."exit 7", r."type 7", r."para1 7", r."para2 7", r."para3 7", r."para4 7"),
                (8, r."exit 8", r."type 8", r."para1 8", r."para2 8", r."para3 8", r."para4 8"),
                (9, r."exit 9", r."type 9", r."para1 9", r."para2 9", r."para3 9", r."para4 9")
        ) AS v(exit_direction, dest_room_number, exit_type_id, param_1, param_2, param_3, param_4)
        JOIN content.rooms dst
          ON dst.map_number = CASE WHEN v.exit_type_id = 8 THEN v.param_1 ELSE r."map number" END
         AND dst.room_number = v.dest_room_number
        WHERE v.dest_room_number > 0;

        -- Sync room_placed_items
        DELETE FROM content.room_placed_items;
        INSERT INTO content.room_placed_items (map_number, room_number, item_id, hidden)
        SELECT r."map number", r."room number", v.item_id, false
        FROM import.rooms r
        CROSS JOIN LATERAL (
            VALUES
                (r."placed item 0"), (r."placed item 1"), (r."placed item 2"), (r."placed item 3"), (r."placed item 4"),
                (r."placed item 5"), (r."placed item 6"), (r."placed item 7"), (r."placed item 8"), (r."placed item 9")
        ) AS v(item_id)
        WHERE v.item_id > 0
          AND EXISTS (SELECT 1 FROM content.items ci WHERE ci.id = v.item_id);

        -- Sync room_hidden_currencies
        DELETE FROM content.room_hidden_currencies;
        INSERT INTO content.room_hidden_currencies (room_id, currency_type, amount)
        SELECT cr.id, v.currency_type, v.amount
        FROM import.rooms r
        JOIN content.rooms cr
          ON cr.map_number = r."map number" AND cr.room_number = r."room number"
        CROSS JOIN LATERAL (
            VALUES
                ('copper',   r.inviscopper),
                ('silver',   r.invissilver),
                ('gold',     r.invisgold),
                ('platinum', r.invisplatinum),
                ('runic',    r.invisrunic)
        ) AS v(currency_type, amount)
        WHERE v.amount <> 0;
    END IF;
END $$;

-- ============================================================================
-- 9. Upsert text_blocks & actions (optional legacy staging tables)
-- ============================================================================
DO $$
BEGIN
    IF to_regclass('import.textblocks') IS NOT NULL THEN
        INSERT INTO content.text_blocks (id, part_number, link_to, data)
        SELECT tb.number, tb."part #", tb."link to", tb.data
        FROM import.textblocks tb
        WHERE tb.number IS NOT NULL AND tb."part #" IS NOT NULL
        ON CONFLICT (id, part_number) DO UPDATE SET
            link_to = EXCLUDED.link_to,
            data = EXCLUDED.data;
    END IF;

    IF to_regclass('import.actions') IS NOT NULL THEN
        DELETE FROM content.actions;
        INSERT INTO content.actions (
            text, single_to_user, single_to_room, user_to_user, user_to_other_user,
            user_to_room, monster_to_user, monster_to_room, inventory_to_user,
            inventory_to_room, floor_item_to_user, floor_item_to_room
        )
        SELECT
            trim(a.action),
            trim(COALESCE(a."single to user", '')),
            trim(COALESCE(a."single to room", '')),
            trim(COALESCE(a."user to user", '')),
            trim(COALESCE(a."user to other user", '')),
            trim(COALESCE(a."user to room", '')),
            trim(COALESCE(a."monster to user", '')),
            trim(COALESCE(a."monster to room", '')),
            trim(COALESCE(a."inventory to user", '')),
            trim(COALESCE(a."inventory to room", '')),
            trim(COALESCE(a."floor item to user", '')),
            trim(COALESCE(a."floor item to room", ''))
        FROM import.actions a
        WHERE a.action IS NOT NULL AND trim(a.action) <> ''
        ORDER BY trim(a.action);
    END IF;
END $$;

COMMIT;
