-- ==============================================================================
-- 018_users_status.sql
-- 1. Add account status column ('active', 'suspended', 'banned') to public.users
-- 2. Restrict client-side PostgREST UPDATE on public.users to safe profile columns
-- ==============================================================================

ALTER TABLE public.users
  ADD COLUMN IF NOT EXISTS status VARCHAR(20) NOT NULL DEFAULT 'active';

DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1
    FROM pg_constraint
    WHERE conname = 'users_status_check'
      AND conrelid = 'public.users'::regclass
  ) THEN
    ALTER TABLE public.users
      ADD CONSTRAINT users_status_check
      CHECK (status IN ('active', 'suspended', 'banned'));
  END IF;
END
$$;

-- Prevent anon/authenticated clients from self-modifying role or status via PostgREST
REVOKE UPDATE ON public.users FROM anon, authenticated;
GRANT UPDATE (username, avatar_url, updated_at) ON public.users TO authenticated;
