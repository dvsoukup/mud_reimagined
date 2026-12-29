-- V007: Add Phone Number & Phone-Based 2FA columns to state.accounts (F-004)
-- - Stores normalized E.164 phone number, verification state, and phone 2FA requirement flag.

BEGIN;

ALTER TABLE state.accounts
    ADD COLUMN IF NOT EXISTS phone_number text,
    ADD COLUMN IF NOT EXISTS phone_verified boolean NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS phone_2fa_enabled boolean NOT NULL DEFAULT false;

CREATE INDEX IF NOT EXISTS ix_accounts_phone_number ON state.accounts (phone_number)
    WHERE phone_number IS NOT NULL;

INSERT INTO public.schema_migrations (version, description)
VALUES ('V007', 'Add phone number and phone-based 2FA columns to state.accounts')
ON CONFLICT (version) DO NOTHING;

COMMIT;
