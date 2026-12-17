-- One-shot PostgreSQL upgrade from the fixed product/region/channel metadata columns to the
-- generic dimensions JSON map. This script is NOT executed automatically by the application
-- (H2 tests and fresh databases use schema-postgresql.sql directly); run it manually during an
-- upgrade window, then reindex Elasticsearch and clear old cached answers.
--
-- JSON is encoded deterministically with sorted keys (channel, product, region) and null values
-- stripped so legacy metadata maps exactly to the Java Dimensions representation.
-- jsonb_build_object + jsonb_strip_nulls are PostgreSQL-specific.

ALTER TABLE document_catalog
    ADD COLUMN IF NOT EXISTS dimensions TEXT;

UPDATE document_catalog
SET dimensions = jsonb_strip_nulls(jsonb_build_object(
        'channel', channel,
        'product', product_code,
        'region', region))::text
WHERE dimensions IS NULL;

ALTER TABLE document_catalog
    ALTER COLUMN dimensions SET NOT NULL;

ALTER TABLE document_catalog
    DROP COLUMN IF EXISTS product_code;

ALTER TABLE document_catalog
    DROP COLUMN IF EXISTS region;

ALTER TABLE document_catalog
    DROP COLUMN IF EXISTS channel;

ALTER TABLE answer_trace
    ADD COLUMN IF NOT EXISTS dimensions TEXT;

UPDATE answer_trace
SET dimensions = jsonb_strip_nulls(jsonb_build_object(
        'channel', channel,
        'product', product_code,
        'region', region))::text
WHERE dimensions IS NULL;

ALTER TABLE answer_trace
    ALTER COLUMN dimensions SET NOT NULL;

ALTER TABLE answer_trace
    DROP COLUMN IF EXISTS product_code;

ALTER TABLE answer_trace
    DROP COLUMN IF EXISTS region;

ALTER TABLE answer_trace
    DROP COLUMN IF EXISTS channel;
