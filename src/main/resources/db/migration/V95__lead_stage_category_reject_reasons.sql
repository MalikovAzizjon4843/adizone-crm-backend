-- Lidlar: bosqich toifasi, rad etish sabablari, kengaytirilgan filtr indekslari.
--   * lead_stages.category      — ACTIVE | WON | LOST | OTHER. Kanban/hisobot "faol / yutilgan / yo'qotilgan" kesimi.
--                                 kind = CONVERTED → doim WON, kind = REJECTED → doim LOST, LOST faqat REJECTED da
--                                 (servis ham, ck_lead_stages_category_kind ham tekshiradi).
--                                 Boshlang'ich tasnif: to'lov bosqichlari (ONLINE_PAID / OFFLINE_PAID yoki
--                                 requires_amount) — WON; "Vakansiya" — OTHER; qolgan OPEN — ACTIVE.
--   * lead_reject_reasons       — rad etish sabablari spravochnigi. HAQIQIY DELETE YO'Q: faqat is_active = false.
--   * leads.reject_reason_id    — joriy rad etish sababi (FK, ON DELETE SET NULL EMAS — sabab o'chirilmaydi),
--     leads.reject_comment      — izoh (requires_comment bo'lsa majburiy). REJECTED dan chiqarilganda ikkalasi
--                                 tozalanadi — sabab lead_status_history da qoladi.
--     leads.rejected_at         — V53 da bor (director dashboard: BIRINCHI rad etilish, write-once) — tegilmaydi.
--   * lead_status_history.reject_reason_id / reject_comment — REJECTED ga o'tishdagi sabab (lenta STAGE_CHANGED).
--   * Indekslar: leads (reject_reason_id) qisman, leads (created_by). Vazifa filtri — mavjud idx_tasks_lead.
--
-- V94 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   PGCLIENTENCODING=UTF8 psql -X -v ON_ERROR_STOP=1 -f V95__lead_stage_category_reject_reasons.sql
-- Fayl UTF-8 (sabab nomida kirill: "Sifatsiz lid (Не квал)") — mijoz kodirovkasi UTF8 bo'lsin.
-- Idempotent (IF NOT EXISTS / pg_constraint tekshiruvi) — qayta bajarish xavfsiz.
-- Hibernate (ddl-auto: update) ustun/jadvalni oldin yaratgan bo'lsa ham ishlaydi.
-- CHECK lar "IN (...)" siz ("= OR" uslubi) — EnumCheckConstraintCleaner ularga tegmaydi.

BEGIN;

-- ── 1. lead_stages.category ──────────────────────────────────────────────────
ALTER TABLE lead_stages ADD COLUMN IF NOT EXISTS category VARCHAR(20);

-- Tizim turlari — o'zgarmas qoida
UPDATE lead_stages SET category = 'WON'
 WHERE kind = 'CONVERTED' AND (category IS NULL OR category <> 'WON');
UPDATE lead_stages SET category = 'LOST'
 WHERE kind = 'REJECTED' AND (category IS NULL OR category <> 'LOST');

-- Boshlang'ich tasnif — faqat hali tasniflanmagan (NULL) yoki standart (ACTIVE, Hibernate DEFAULT) qatorlar:
-- admin keyin qo'ygan toifa qayta bajarishda ustidan yozilmaydi (WON/OTHER ga tegilmaydi).
UPDATE lead_stages SET category = 'WON'
 WHERE kind = 'OPEN' AND (category IS NULL OR category = 'ACTIVE')
   AND (code = 'ONLINE_PAID' OR code = 'OFFLINE_PAID' OR requires_amount = TRUE);

UPDATE lead_stages SET category = 'OTHER'
 WHERE kind = 'OPEN' AND (category IS NULL OR category = 'ACTIVE')
   AND (code = 'VACANCY' OR code LIKE 'VAKANS%'
        OR lower(name_uz) LIKE '%vakans%' OR lower(name_ru) LIKE '%ваканс%' OR lower(name_en) LIKE '%vacanc%');

UPDATE lead_stages SET category = 'ACTIVE' WHERE category IS NULL;

ALTER TABLE lead_stages ALTER COLUMN category SET DEFAULT 'ACTIVE';
ALTER TABLE lead_stages ALTER COLUMN category SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_stages_category') THEN
        ALTER TABLE lead_stages ADD CONSTRAINT ck_lead_stages_category
            CHECK (category = 'ACTIVE' OR category = 'WON' OR category = 'LOST' OR category = 'OTHER');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_stages_category_kind') THEN
        ALTER TABLE lead_stages ADD CONSTRAINT ck_lead_stages_category_kind
            CHECK ((kind <> 'CONVERTED' OR category = 'WON')
               AND (kind <> 'REJECTED' OR category = 'LOST')
               AND (kind = 'REJECTED' OR category <> 'LOST'));
    END IF;
END $$;

-- ── 2. lead_reject_reasons ───────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS lead_reject_reasons (
    id                BIGSERIAL     PRIMARY KEY,
    name              VARCHAR(150)  NOT NULL,
    requires_comment  BOOLEAN       NOT NULL DEFAULT FALSE,
    sort_order        INTEGER       NOT NULL DEFAULT 0,
    is_active         BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at        TIMESTAMP     NOT NULL DEFAULT LOCALTIMESTAMP   -- Toshkent vaqti, zonasiz
);

-- Hibernate yaratgan (yoki qisman) jadval uchun — yetishmagan ustunlar
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS name             VARCHAR(150);
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS requires_comment BOOLEAN;
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS sort_order       INTEGER;
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS is_active        BOOLEAN;
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS created_at       TIMESTAMP;

UPDATE lead_reject_reasons SET requires_comment = FALSE WHERE requires_comment IS NULL;
UPDATE lead_reject_reasons SET sort_order = 0 WHERE sort_order IS NULL;
UPDATE lead_reject_reasons SET is_active = TRUE WHERE is_active IS NULL;
UPDATE lead_reject_reasons SET created_at = LOCALTIMESTAMP WHERE created_at IS NULL;

ALTER TABLE lead_reject_reasons ALTER COLUMN requires_comment SET DEFAULT FALSE;
ALTER TABLE lead_reject_reasons ALTER COLUMN requires_comment SET NOT NULL;
ALTER TABLE lead_reject_reasons ALTER COLUMN sort_order SET DEFAULT 0;
ALTER TABLE lead_reject_reasons ALTER COLUMN sort_order SET NOT NULL;
ALTER TABLE lead_reject_reasons ALTER COLUMN is_active SET DEFAULT TRUE;
ALTER TABLE lead_reject_reasons ALTER COLUMN is_active SET NOT NULL;
ALTER TABLE lead_reject_reasons ALTER COLUMN created_at SET DEFAULT LOCALTIMESTAMP;
ALTER TABLE lead_reject_reasons ALTER COLUMN created_at SET NOT NULL;
ALTER TABLE lead_reject_reasons ALTER COLUMN name SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_reject_reasons_name') THEN
        ALTER TABLE lead_reject_reasons ADD CONSTRAINT ck_lead_reject_reasons_name
            CHECK (char_length(btrim(name)) > 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_reject_reasons_sort_order') THEN
        ALTER TABLE lead_reject_reasons ADD CONSTRAINT ck_lead_reject_reasons_sort_order
            CHECK (sort_order >= 0);
    END IF;
    -- Nom registrsiz noyob. Dublikat bo'lsa (ilova migratsiyadan oldin ishlagan bo'lsa) — indeks qo'yilmaydi,
    -- migratsiya yiqilmaydi: servis baribir tekshiradi, dublikatni qo'lda tuzatib qayta bajarish mumkin.
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_reject_reasons_name') THEN
        IF EXISTS (SELECT lower(btrim(name)) FROM lead_reject_reasons
                   GROUP BY lower(btrim(name)) HAVING count(*) > 1) THEN
            RAISE NOTICE 'lead_reject_reasons: takroriy nomlar bor — ux_lead_reject_reasons_name qo''yilmadi';
        ELSE
            CREATE UNIQUE INDEX ux_lead_reject_reasons_name ON lead_reject_reasons (lower(btrim(name)));
        END IF;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_lead_reject_reasons_sort ON lead_reject_reasons (sort_order, id);

-- Boshlang'ich sabablar — FAQAT BO'SH jadvalga (LeadRejectReasonSeeder bilan bir xil qoida):
-- admin nofaol qilgan / nomini o'zgartirgan sabab qayta bajarishda tiklanmaydi.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM lead_reject_reasons) THEN
        INSERT INTO lead_reject_reasons (name, requires_comment, sort_order, is_active, created_at) VALUES
            ('O''qishga kirgan',           FALSE, 1, TRUE, LOCALTIMESTAMP),
            ('Boshqa joy tanlagan',        FALSE, 2, TRUE, LOCALTIMESTAMP),
            ('Ehtiyoj yo''qoldi',          FALSE, 3, TRUE, LOCALTIMESTAMP),
            ('Lokatsiya to''g''ri kelmadi', TRUE,  4, TRUE, LOCALTIMESTAMP),
            ('Noto''g''ri raqam',          FALSE, 5, TRUE, LOCALTIMESTAMP),
            ('Sifatsiz lid (Не квал)',     FALSE, 6, TRUE, LOCALTIMESTAMP);
    END IF;
END $$;

-- ── 3. leads: joriy rad etish sababi ─────────────────────────────────────────
ALTER TABLE leads ADD COLUMN IF NOT EXISTS reject_reason_id BIGINT;
ALTER TABLE leads ADD COLUMN IF NOT EXISTS reject_comment   TEXT;
ALTER TABLE leads ADD COLUMN IF NOT EXISTS rejected_at      TIMESTAMP;   -- V53 da bor; bu yerda faqat himoya

-- ── 4. lead_status_history: o'tishdagi sabab ─────────────────────────────────
ALTER TABLE lead_status_history ADD COLUMN IF NOT EXISTS reject_reason_id BIGINT;
ALTER TABLE lead_status_history ADD COLUMN IF NOT EXISTS reject_comment   TEXT;

DO $$
BEGIN
    -- FK: ON DELETE — standart (NO ACTION). Sabab o'chirilmaydi, faqat nofaol qilinadi.
    -- Hibernate xuddi shu nom bilan yaratgan bo'lsa (@ForeignKey) yoki boshqa nomli FK bo'lsa — qo'shilmaydi.
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'leads'::regclass AND contype = 'f'
                     AND confrelid = 'lead_reject_reasons'::regclass) THEN
        ALTER TABLE leads ADD CONSTRAINT fk_leads_reject_reason
            FOREIGN KEY (reject_reason_id) REFERENCES lead_reject_reasons (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'lead_status_history'::regclass AND contype = 'f'
                     AND confrelid = 'lead_reject_reasons'::regclass) THEN
        ALTER TABLE lead_status_history ADD CONSTRAINT fk_lead_status_history_reject_reason
            FOREIGN KEY (reject_reason_id) REFERENCES lead_reject_reasons (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_leads_reject_comment_len') THEN
        ALTER TABLE leads ADD CONSTRAINT ck_leads_reject_comment_len
            CHECK (reject_comment IS NULL OR char_length(reject_comment) <= 2000);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_status_history_reject_comment_len') THEN
        ALTER TABLE lead_status_history ADD CONSTRAINT ck_lead_status_history_reject_comment_len
            CHECK (reject_comment IS NULL OR char_length(reject_comment) <= 2000);
    END IF;
END $$;

-- ── 5. Filtr indekslari ──────────────────────────────────────────────────────
CREATE INDEX IF NOT EXISTS idx_leads_reject_reason ON leads (reject_reason_id) WHERE reject_reason_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_leads_created_by    ON leads (created_by);

COMMIT;
