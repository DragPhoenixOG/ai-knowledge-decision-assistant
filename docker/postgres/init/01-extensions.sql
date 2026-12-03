-- Runs once, on first initialisation of the Postgres data volume.
-- Flyway migrations also issue CREATE EXTENSION IF NOT EXISTS, so this is belt-and-braces.
CREATE EXTENSION IF NOT EXISTS vector;
