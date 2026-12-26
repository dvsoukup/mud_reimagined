-- Repeatable import -> content normalization pipeline (F-036 / F-041)
-- Transforms raw legacy tables in import.* directly into normalized 3NF content.* tables:
--   - Sifts import.messages into content.messages_combat, messages_monsters, messages_spells,
--     messages_items, and messages_system with semantic columns (no line1/line2/line3).
--   - Sifts import.spells into content.spells (casted player/mob spells only) and
--     content.abilities (non-casted item/monster/room/combat abilities & effects).
--   - Upserts all normalized core and child tables safely inside a single transaction.
--
-- Usage:
--   psql -h localhost -U postgres -d mud_reimagined -v ON_ERROR_STOP=1 -f Database/scripts/import_to_content.sql

BEGIN;

-- ============================================================================
-- 1. Sift import.messages into normalized content.messages_* tables
-- ============================================================================

-- 1a. Weapon hit & miss messages -> content.messages_combat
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

-- 1b. Monster attack hit / miss / dodge messages -> content.messages_combat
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

-- 1c. Monster movement & death messages -> content.messages_monsters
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

-- 1d. Spell cast prelude & effect messages -> content.messages_spells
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

-- 1e. Item read/use & destruct messages -> content.messages_items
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

-- ============================================================================
-- 2. Sift import.spells -> content.spells (casted) & content.abilities (other)
-- ============================================================================

CREATE TEMP TABLE _import_monster_cast_spell_ids ON COMMIT DROP AS
SELECT DISTINCT v.spell_id
FROM import.monsters mon
CROSS JOIN LATERAL (
    VALUES (mon."spell number 0"), (mon."spell number 1"), (mon."spell number 2"),
           (mon."spell number 3"), (mon."spell number 4")
) AS v(spell_id)
WHERE v.spell_id > 0;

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
        WHEN EXISTS (
            SELECT 1 FROM import.monsters m
            WHERE s.number IN (m."attack hit spell 0", m."attack hit spell 1", m."attack hit spell 2", m."attack hit spell 3", m."attack hit spell 4")
               OR (m."attack type 0" = 2 AND m."attack accu/spell 0" = s.number)
               OR (m."attack type 1" = 2 AND m."attack accu/spell 1" = s.number)
               OR (m."attack type 2" = 2 AND m."attack accu/spell 2" = s.number)
               OR (m."attack type 3" = 2 AND m."attack accu/spell 3" = s.number)
               OR (m."attack type 4" = 2 AND m."attack accu/spell 4" = s.number)
        ) THEN 'combat_proc'
        WHEN EXISTS (SELECT 1 FROM import.monsters m WHERE m."death spell" = s.number OR m."create spell" = s.number) THEN 'monster_trigger'
        WHEN EXISTS (SELECT 1 FROM import.rooms r WHERE r.spell = s.number) THEN 'room_effect'
        WHEN EXISTS (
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

-- ============================================================================
-- 3. Upsert character_classes, character_races, items, monsters, shops
-- ============================================================================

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

COMMIT;
