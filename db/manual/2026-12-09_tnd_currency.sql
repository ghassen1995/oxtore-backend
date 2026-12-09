-- Client amendment 2026-11-15 (addendum §21): the app is Tunisia-only now, so every boutique's currency is TND.
-- TndCurrencyMigration runs the same statement at startup; this file is for running it by hand. Idempotent.

UPDATE stores SET currency = 'TND' WHERE currency IS DISTINCT FROM 'TND';
