-- V102: the number of Umami web-vitals samples behind each reader_engagement_daily row's percentiles.
--
-- The nightly read-back already read a per-path sample count and dropped it, so the admin summary
-- could not say how much data a daily p75 rests on. Zero means "no vitals sample" (every row written
-- before this migration, and any day without a sample); the percentile columns stay NULL there.
--
-- Idempotent / DDL-only.

ALTER TABLE reader_engagement_daily ADD COLUMN IF NOT EXISTS vitals_samples INTEGER NOT NULL DEFAULT 0;
