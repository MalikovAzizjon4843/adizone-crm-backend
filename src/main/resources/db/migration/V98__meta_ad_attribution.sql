-- Meta lidlari: qaysi reklama (video) orqali kelgani (buyurtmachi so'rovi 2026-12-13).
--
--   * leads.meta_ad_id / meta_ad_name / meta_adset_id / meta_adset_name / meta_campaign_id / meta_campaign_name,
--     meta_platform (fb / ig / ...), meta_is_organic — lid yaratilganda Graph GET /{leadgen_id} dan
--     (MetaAdAttributionService). Nomlar uchun ads_read kerak: ruxsat bo'lmasa faqat ID lar yoziladi
--     (meta_attribution_status = IDS_ONLY), nomlar keyin backfill bilan.
--   * leads.meta_attribution_status — FULL | IDS_ONLY | NOT_FOUND | ERROR; NULL — hali urinilmagan (eski lidlar).
--   * meta_ads — reklama nomlari keshi: bir xil reklama har lidda qayta so'ralmaydi; thumbnail_url — creative
--     rasmi (ads_read bo'lsa). names_status / thumbnail_status — oxirgi urinish natijasi (ruxsat yo'q bo'lsa
--     *_checked_at dan keyin ma'lum vaqt qayta so'ralmaydi).
--
-- Mavjud lidlar o'zgarmaydi: ustunlar NULL. To'ldirish — POST /api/admin/meta/backfill-ad-attribution (avval dryRun=true).
--
-- V97 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V98__meta_ad_attribution.sql
-- Idempotent (IF NOT EXISTS) — qayta bajarish xavfsiz. Matn ASCII. Hibernate (ddl-auto: update) ustunlarni oldin
-- yaratgan bo'lsa ham ishlaydi. Token va sirlar bu jadvallarga YOZILMAYDI.

BEGIN;

-- -- 1. leads ---------------------------------------------------------------------------
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_ad_id              VARCHAR(64);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_ad_name            VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_adset_id           VARCHAR(64);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_adset_name         VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_campaign_id        VARCHAR(64);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_campaign_name      VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_platform           VARCHAR(20);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_is_organic         BOOLEAN;
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_attribution_status VARCHAR(20);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS meta_attributed_at      TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_leads_meta_ad_id
    ON leads (meta_ad_id) WHERE meta_ad_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_leads_meta_campaign_id
    ON leads (meta_campaign_id) WHERE meta_campaign_id IS NOT NULL;

-- -- 2. meta_ads (nomlar keshi) -------------------------------------------------------------
CREATE TABLE IF NOT EXISTS meta_ads (
    ad_id                VARCHAR(64)   PRIMARY KEY,
    ad_name              VARCHAR(255),
    adset_id             VARCHAR(64),
    adset_name           VARCHAR(255),
    campaign_id          VARCHAR(64),
    campaign_name        VARCHAR(255),
    thumbnail_url        VARCHAR(2000),
    names_status         VARCHAR(20),
    names_checked_at     TIMESTAMP,
    thumbnail_status     VARCHAR(20),
    thumbnail_checked_at TIMESTAMP,
    updated_at           TIMESTAMP     NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_meta_ads_campaign ON meta_ads (campaign_id);

COMMIT;
