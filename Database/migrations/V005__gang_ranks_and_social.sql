-- V005: Gang Rank Hierarchy (F-031) & Social Indexes
--
-- State schema changes (3NF):
--   - Adds `rank` column with strict CHECK constraint ('LEADER', 'CAPTAIN', 'SERGEANT', 'MEMBER')
--     to `state.gang_members`.
--   - Backfills existing gang leaders to 'LEADER'.
--   - Enforces at most one 'LEADER' per gang via partial unique index.
--   - Adds lookup indexes for gang roster/rank queries and player membership lookups.

BEGIN;

-- ============================================================================
-- 1. Gang Member Rank Column & Constraints
-- ============================================================================

ALTER TABLE state.gang_members
    ADD COLUMN IF NOT EXISTS rank text NOT NULL DEFAULT 'MEMBER';

-- Convert legacy integer rank column to text rank names if needed
DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM information_schema.columns
        WHERE table_schema = 'state'
          AND table_name = 'gang_members'
          AND column_name = 'rank'
          AND data_type <> 'text'
    ) THEN
        ALTER TABLE state.gang_members
            ALTER COLUMN rank DROP DEFAULT,
            ALTER COLUMN rank TYPE text USING (
                CASE rank::text
                    WHEN '3' THEN 'LEADER'
                    WHEN '2' THEN 'CAPTAIN'
                    WHEN '1' THEN 'SERGEANT'
                    ELSE 'MEMBER'
                END
            ),
            ALTER COLUMN rank SET DEFAULT 'MEMBER';
    END IF;
END $$;

ALTER TABLE state.gang_members
    DROP CONSTRAINT IF EXISTS ck_gang_members_rank;

ALTER TABLE state.gang_members
    ADD CONSTRAINT ck_gang_members_rank CHECK (
        rank IN ('LEADER', 'CAPTAIN', 'SERGEANT', 'MEMBER')
    );

-- Backfill any existing gang leader rows to LEADER rank
UPDATE state.gang_members gm
SET rank = 'LEADER'
FROM state.gangs g
WHERE gm.gang_id = g.id
  AND gm.player_id = g.leader_player_id
  AND gm.rank <> 'LEADER';

-- ============================================================================
-- 2. Indexes & Single-Leader Integrity Constraint
-- ============================================================================

CREATE UNIQUE INDEX IF NOT EXISTS ux_gang_members_single_leader
    ON state.gang_members (gang_id)
    WHERE rank = 'LEADER';

CREATE INDEX IF NOT EXISTS ix_gang_members_gang_rank
    ON state.gang_members (gang_id, rank);

CREATE INDEX IF NOT EXISTS ix_gang_members_player_id
    ON state.gang_members (player_id);

CREATE INDEX IF NOT EXISTS ix_gangs_lower_name
    ON state.gangs (lower(name));

-- ============================================================================
-- 3. Record Migration
-- ============================================================================

INSERT INTO public.schema_migrations (version, description)
VALUES ('V005', 'Add gang member rank hierarchy constraint and social lookup indexes');

COMMIT;
