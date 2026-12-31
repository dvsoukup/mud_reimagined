-- V015: Normalize `content.rooms.attributes` bitmask into human-readable tables:
--   - `content.room_attribute_types`: lookup table defining each MajorMUD room attribute bit,
--     human-readable code, display name, and plain-English description.
--   - `content.rooms_attributes`: normalized junction table linking `content.rooms(id)` to
--     `content.room_attribute_types(code)` so room flags can be queried and edited directly
--     without decoding raw integer bitmasks.

BEGIN;

CREATE TABLE IF NOT EXISTS content.room_attribute_types (
    code          text PRIMARY KEY,
    bit_index     smallint NOT NULL UNIQUE,
    bit_mask      integer NOT NULL UNIQUE,
    display_name  text NOT NULL,
    description   text NOT NULL
);

INSERT INTO content.room_attribute_types (code, bit_index, bit_mask, display_name, description)
VALUES
    (
        'protected',
        0,
        1,
        'Protected (Safe Room)',
        'Safe room where combat and hostile actions are prohibited; players cannot enter while in combat.'
    ),
    (
        'patrol',
        1,
        2,
        'Guard Patrol Zone',
        'Patrollable town or road room that wandering town guards may traverse.'
    ),
    (
        'ownable',
        2,
        4,
        'Ownable Room',
        'Room that can be owned or claimed by a player or gang.'
    ),
    (
        'reserved_bit_4',
        3,
        8,
        'Legacy Flag (Bit 4)',
        'Legacy MajorMUD room attribute bit 4 (value 8), preserved for data compatibility.'
    ),
    (
        'clear_at_cleanup',
        4,
        16,
        'Clear Floor at Cleanup',
        'Ground items and clutter in this room are automatically cleared during periodic cleanup.'
    ),
    (
        'reserved_bit_6',
        5,
        32,
        'Legacy Flag (Bit 6)',
        'Legacy MajorMUD room attribute bit 6 (value 32), preserved for data compatibility.'
    ),
    (
        'gang_house',
        6,
        64,
        'Gang House',
        'Room belonging to a player gang house (access-controlled and deed-managed).'
    ),
    (
        'reserved_bit_8',
        7,
        128,
        'Legacy Flag (Bit 8)',
        'Legacy MajorMUD room attribute bit 8 (value 128), preserved for data compatibility.'
    )
ON CONFLICT (code) DO UPDATE SET
    bit_index    = EXCLUDED.bit_index,
    bit_mask     = EXCLUDED.bit_mask,
    display_name = EXCLUDED.display_name,
    description  = EXCLUDED.description;

CREATE TABLE IF NOT EXISTS content.rooms_attributes (
    room_id        integer NOT NULL REFERENCES content.rooms(id) ON DELETE CASCADE,
    attribute_code text    NOT NULL REFERENCES content.room_attribute_types(code) ON UPDATE CASCADE ON DELETE RESTRICT,
    PRIMARY KEY (room_id, attribute_code)
);

CREATE INDEX IF NOT EXISTS ix_content_rooms_attributes_code
    ON content.rooms_attributes (attribute_code);

-- Backfill normalized room attributes from existing `content.rooms.attributes` bitmask
INSERT INTO content.rooms_attributes (room_id, attribute_code)
SELECT r.id, t.code
FROM content.rooms r
JOIN content.room_attribute_types t
  ON (COALESCE(r.attributes, 0) & t.bit_mask) <> 0
ON CONFLICT (room_id, attribute_code) DO NOTHING;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V015', 'Normalize content.rooms.attributes bitmask into content.room_attribute_types and content.rooms_attributes')
ON CONFLICT (version) DO NOTHING;

COMMIT;
