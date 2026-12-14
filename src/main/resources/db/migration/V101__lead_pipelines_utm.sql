-- Lid voronkalari (pipelines) va sayt lidlari UTM atributsiyasi.
--   * lead_pipelines              — voronkalar: SALES ("Sotuv", default, counts_in_sales) va HR ("Vakansiya",
--                                   sotuv hisobotlariga kirmaydi). visible_roles — vergulli rollar ro'yxati
--                                   (SUPER_ADMIN har doim ko'radi — LeadStageService).
--   * lead_stages.pipeline_id     — bosqich qaysi voronkada. Mavjud bosqichlar → SALES; VAKANSIYA / SUHBAT
--                                   (OPEN, kod VAKANS% / SUHBAT%) → HR. Bosqich kodlari GLOBAL unikal qoladi —
--                                   lidning voronkasi uning bosqichidan aniqlanadi (leads da alohida ustun YO'Q).
--                                   HR ga qo'shimcha: HR_HIRED ("Ishga olindi", OPEN/WON) va HR_REJECTED
--                                   ("Rad etildi", REJECTED/LOST) — faqat bosqichlar jadvali BO'SH bo'lmasa (bo'sh bazani
--                                   LeadStageSeeder to'ldiradi va HR bosqichlarini o'zi qo'shadi).
--   * meta_lead_forms.pipeline_id — forma lidlari tushadigan voronka (NULL — default). "Vakansiya" formalari
--                                   (lead_type = HR, nomida "vakans", yoki lidlari "...vakansiya..." kampaniyasidan) → HR.
--   * lead_reject_reasons.pipeline_id — sabab qaysi voronka uchun (NULL — hammasi uchun).
--   * leads: utm_source, utm_medium, utm_campaign, utm_content, utm_term, click_id, landing_url, referrer,
--            first_seen_at — sayt formasi (POST /api/leads/public) atributsiyasi.
--   * utm_links                   — tayyor UTM havolalar (utm_content = kreativ nomi). HAQIQIY DELETE YO'Q: archived.
--
-- V99 dan KEYIN (V100 bilan bir kunda bo'lishi mumkin), ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN,
-- QO'LDA, crm_user bilan:
--   PGCLIENTENCODING=UTF8 psql -X -v ON_ERROR_STOP=1 -f V101__lead_pipelines_utm.sql
-- Avval docs/ops/lead-pipelines-diag.sql (faqat o'qiydi) — qaysi bosqich / forma HR ga ketishini ko'ring.
-- Fayl UTF-8 (kirill nomlar) — mijoz kodirovkasi UTF8 bo'lsin.
-- Idempotent: IF NOT EXISTS, pg_constraint / pg_class tekshiruvlari; bosqich va forma voronkasi faqat NULL bo'lsa
-- qo'yiladi — admin keyin o'zgartirgan qiymat qayta bajarishda ustidan yozilmaydi.
-- Hibernate (ddl-auto: update) ustun/jadvalni oldin yaratgan bo'lsa ham ishlaydi.
-- CHECK lar "IN (...)" siz — EnumCheckConstraintCleaner ularga tegmaydi.

BEGIN;

-- ── 1. lead_pipelines ────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS lead_pipelines (
    id               BIGSERIAL     PRIMARY KEY,
    code             VARCHAR(50)   NOT NULL,
    name_uz          VARCHAR(100)  NOT NULL,
    name_ru          VARCHAR(100)  NOT NULL,
    name_en          VARCHAR(100)  NOT NULL,
    sort_order       INTEGER       NOT NULL DEFAULT 0,
    is_default       BOOLEAN       NOT NULL DEFAULT FALSE,
    active           BOOLEAN       NOT NULL DEFAULT TRUE,
    counts_in_sales  BOOLEAN       NOT NULL DEFAULT TRUE,
    visible_roles    VARCHAR(255)  NOT NULL DEFAULT 'SUPER_ADMIN,ADMIN,SALES_HEAD,SALES_MANAGER',
    created_at       TIMESTAMP     NOT NULL DEFAULT LOCALTIMESTAMP,   -- Toshkent vaqti, zonasiz
    updated_at       TIMESTAMP
);

-- Hibernate yaratgan (yoki qisman) jadval uchun — yetishmagan ustunlar
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS code            VARCHAR(50);
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS name_uz         VARCHAR(100);
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS name_ru         VARCHAR(100);
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS name_en         VARCHAR(100);
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS sort_order      INTEGER;
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS is_default      BOOLEAN;
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS active          BOOLEAN;
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS counts_in_sales BOOLEAN;
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS visible_roles   VARCHAR(255);
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS created_at      TIMESTAMP;
ALTER TABLE lead_pipelines ADD COLUMN IF NOT EXISTS updated_at      TIMESTAMP;

UPDATE lead_pipelines SET sort_order = 0 WHERE sort_order IS NULL;
UPDATE lead_pipelines SET is_default = FALSE WHERE is_default IS NULL;
UPDATE lead_pipelines SET active = TRUE WHERE active IS NULL;
UPDATE lead_pipelines SET counts_in_sales = TRUE WHERE counts_in_sales IS NULL;
UPDATE lead_pipelines SET visible_roles = 'SUPER_ADMIN,ADMIN,SALES_HEAD,SALES_MANAGER' WHERE visible_roles IS NULL;
UPDATE lead_pipelines SET created_at = LOCALTIMESTAMP WHERE created_at IS NULL;

ALTER TABLE lead_pipelines ALTER COLUMN sort_order SET DEFAULT 0;
ALTER TABLE lead_pipelines ALTER COLUMN sort_order SET NOT NULL;
ALTER TABLE lead_pipelines ALTER COLUMN is_default SET DEFAULT FALSE;
ALTER TABLE lead_pipelines ALTER COLUMN is_default SET NOT NULL;
ALTER TABLE lead_pipelines ALTER COLUMN active SET DEFAULT TRUE;
ALTER TABLE lead_pipelines ALTER COLUMN active SET NOT NULL;
ALTER TABLE lead_pipelines ALTER COLUMN counts_in_sales SET DEFAULT TRUE;
ALTER TABLE lead_pipelines ALTER COLUMN counts_in_sales SET NOT NULL;
ALTER TABLE lead_pipelines ALTER COLUMN visible_roles SET DEFAULT 'SUPER_ADMIN,ADMIN,SALES_HEAD,SALES_MANAGER';
ALTER TABLE lead_pipelines ALTER COLUMN visible_roles SET NOT NULL;
ALTER TABLE lead_pipelines ALTER COLUMN created_at SET DEFAULT LOCALTIMESTAMP;
ALTER TABLE lead_pipelines ALTER COLUMN created_at SET NOT NULL;

-- Seed — faqat yo'q bo'lsa (admin o'zgartirgan nom / rollar qayta bajarishda tiklanmaydi).
-- SALES default bo'ladi faqat boshqa default yo'q bo'lsa.
INSERT INTO lead_pipelines (code, name_uz, name_ru, name_en, sort_order, is_default, active, counts_in_sales,
                            visible_roles, created_at)
SELECT 'SALES', 'Sotuv', 'Продажи', 'Sales', 1,
       NOT EXISTS (SELECT 1 FROM lead_pipelines WHERE is_default = TRUE),
       TRUE, TRUE, 'SUPER_ADMIN,ADMIN,SALES_HEAD,SALES_MANAGER', LOCALTIMESTAMP
WHERE NOT EXISTS (SELECT 1 FROM lead_pipelines WHERE code = 'SALES');

INSERT INTO lead_pipelines (code, name_uz, name_ru, name_en, sort_order, is_default, active, counts_in_sales,
                            visible_roles, created_at)
SELECT 'HR', 'Vakansiya', 'Вакансии', 'Vacancies', 2, FALSE, TRUE, FALSE,
       'SUPER_ADMIN,ADMIN,SALES_HEAD', LOCALTIMESTAMP
WHERE NOT EXISTS (SELECT 1 FROM lead_pipelines WHERE code = 'HR');

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_pipelines_code') THEN
        CREATE UNIQUE INDEX ux_lead_pipelines_code ON lead_pipelines (code);
    END IF;
    -- Bittadan ortiq default bo'lmasin (servis ham tekshiradi)
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_pipelines_default') THEN
        IF (SELECT count(*) FROM lead_pipelines WHERE is_default = TRUE) > 1 THEN
            RAISE NOTICE 'lead_pipelines: bir nechta default — ux_lead_pipelines_default qo''yilmadi';
        ELSE
            CREATE UNIQUE INDEX ux_lead_pipelines_default ON lead_pipelines (is_default) WHERE is_default = TRUE;
        END IF;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_lead_pipelines_code') THEN
        ALTER TABLE lead_pipelines ADD CONSTRAINT ck_lead_pipelines_code
            CHECK (char_length(btrim(code)) > 0);
    END IF;
END $$;

-- ── 2. lead_stages.pipeline_id ───────────────────────────────────────────────
ALTER TABLE lead_stages ADD COLUMN IF NOT EXISTS pipeline_id BIGINT;

-- VAKANSIYA / SUHBAT → HR (faqat hali voronkasiz OPEN bosqichlar). V95 "Vakansiya" ni OTHER qilgan edi —
-- HR voronkasida u birinchi (faol) bosqich, shuning uchun OTHER → ACTIVE (admin keyin o'zgartirishi mumkin).
UPDATE lead_stages s
   SET pipeline_id = p.id,
       category    = CASE WHEN s.category = 'OTHER' THEN 'ACTIVE' ELSE s.category END
  FROM lead_pipelines p
 WHERE p.code = 'HR'
   AND s.pipeline_id IS NULL
   AND s.kind = 'OPEN'
   AND (s.code = 'VAKANSIYA' OR s.code = 'SUHBAT' OR s.code LIKE 'VAKANS%' OR s.code LIKE 'SUHBAT%');

-- Qolgan hammasi — default voronka (SALES)
UPDATE lead_stages s
   SET pipeline_id = (SELECT p.id FROM lead_pipelines p WHERE p.is_default = TRUE ORDER BY p.id LIMIT 1)
 WHERE s.pipeline_id IS NULL;

ALTER TABLE lead_stages ALTER COLUMN pipeline_id SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'lead_stages'::regclass AND contype = 'f'
                     AND confrelid = 'lead_pipelines'::regclass) THEN
        ALTER TABLE lead_stages ADD CONSTRAINT fk_lead_stages_pipeline
            FOREIGN KEY (pipeline_id) REFERENCES lead_pipelines (id);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_lead_stages_pipeline ON lead_stages (pipeline_id, sort_order);

-- HR yakuniy bosqichlari — kod yo'q bo'lsa. Bo'sh bosqichlar jadvaliga yozilmaydi: aks holda LeadStageSeeder
-- "jadval to'ldirilgan" deb sotuv bosqichlarini seed qilmay qo'yardi (yangi o'rnatish / pgtest).
INSERT INTO lead_stages (uuid, code, name_uz, name_ru, name_en, color, sort_order, kind, requires_amount,
                         requires_task, category, is_active, funnel_step, pipeline_id, created_at, updated_at)
SELECT gen_random_uuid(), 'HR_HIRED', 'Ishga olindi', 'Принят на работу', 'Hired', 'success',
       (SELECT COALESCE(MAX(sort_order), 0) + 1 FROM lead_stages),
       'OPEN', FALSE, FALSE, 'WON', TRUE, 'NONE', p.id, LOCALTIMESTAMP, LOCALTIMESTAMP
  FROM lead_pipelines p
 WHERE p.code = 'HR'
   AND EXISTS (SELECT 1 FROM lead_stages)
   AND NOT EXISTS (SELECT 1 FROM lead_stages WHERE code = 'HR_HIRED');

INSERT INTO lead_stages (uuid, code, name_uz, name_ru, name_en, color, sort_order, kind, requires_amount,
                         requires_task, category, is_active, funnel_step, pipeline_id, created_at, updated_at)
SELECT gen_random_uuid(), 'HR_REJECTED', 'Rad etildi', 'Отказ', 'Rejected', 'danger',
       (SELECT COALESCE(MAX(sort_order), 0) + 1 FROM lead_stages),
       'REJECTED', FALSE, FALSE, 'LOST', TRUE, 'NONE', p.id, LOCALTIMESTAMP, LOCALTIMESTAMP
  FROM lead_pipelines p
 WHERE p.code = 'HR'
   AND EXISTS (SELECT 1 FROM lead_stages)
   AND NOT EXISTS (SELECT 1 FROM lead_stages WHERE code = 'HR_REJECTED');

-- ── 3. meta_lead_forms.pipeline_id ───────────────────────────────────────────
ALTER TABLE meta_lead_forms ADD COLUMN IF NOT EXISTS pipeline_id BIGINT;

-- "Vakansiya" formalari → HR. Faqat hali tanlanmagan (NULL) formalar — admin SALES ni aniq tanlagan bo'lsa tegilmaydi.
UPDATE meta_lead_forms f
   SET pipeline_id = p.id
  FROM lead_pipelines p
 WHERE p.code = 'HR'
   AND f.pipeline_id IS NULL
   AND (f.lead_type = 'HR'
        OR lower(f.name) LIKE '%vakans%' OR lower(f.name) LIKE '%ваканс%'
        OR f.form_id IN (SELECT DISTINCT l.meta_form_id FROM leads l
                          WHERE l.meta_form_id IS NOT NULL
                            AND (lower(l.meta_campaign_name) LIKE '%vakans%'
                                 OR lower(l.meta_campaign_name) LIKE '%ваканс%')));

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'meta_lead_forms'::regclass AND contype = 'f'
                     AND confrelid = 'lead_pipelines'::regclass) THEN
        ALTER TABLE meta_lead_forms ADD CONSTRAINT fk_meta_lead_forms_pipeline
            FOREIGN KEY (pipeline_id) REFERENCES lead_pipelines (id);
    END IF;
END $$;

-- ── 4. lead_reject_reasons.pipeline_id (NULL — barcha voronkalar) ───────────
ALTER TABLE lead_reject_reasons ADD COLUMN IF NOT EXISTS pipeline_id BIGINT;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'lead_reject_reasons'::regclass AND contype = 'f'
                     AND confrelid = 'lead_pipelines'::regclass) THEN
        ALTER TABLE lead_reject_reasons ADD CONSTRAINT fk_lead_reject_reasons_pipeline
            FOREIGN KEY (pipeline_id) REFERENCES lead_pipelines (id);
    END IF;
END $$;

-- ── 5. leads: UTM atributsiyasi ──────────────────────────────────────────────
ALTER TABLE leads ADD COLUMN IF NOT EXISTS utm_source    VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS utm_medium    VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS utm_campaign  VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS utm_content   VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS utm_term      VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS click_id      VARCHAR(255);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS landing_url   VARCHAR(2048);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS referrer      VARCHAR(2048);
ALTER TABLE leads ADD COLUMN IF NOT EXISTS first_seen_at TIMESTAMP;

CREATE INDEX IF NOT EXISTS idx_leads_utm_source   ON leads (utm_source)   WHERE utm_source IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_leads_utm_campaign ON leads (utm_campaign) WHERE utm_campaign IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_leads_utm_content  ON leads (utm_content)  WHERE utm_content IS NOT NULL;
-- Hisobotlar voronkani bosqich kodi orqali ajratadi
CREATE INDEX IF NOT EXISTS idx_leads_status       ON leads (status);

-- ── 6. utm_links ─────────────────────────────────────────────────────────────
CREATE TABLE IF NOT EXISTS utm_links (
    id            BIGSERIAL      PRIMARY KEY,
    name          VARCHAR(150)   NOT NULL,
    base_url      VARCHAR(2048)  NOT NULL,
    utm_source    VARCHAR(255)   NOT NULL,
    utm_medium    VARCHAR(255)   NOT NULL,
    utm_campaign  VARCHAR(255)   NOT NULL,
    utm_content   VARCHAR(255),
    utm_term      VARCHAR(255),
    created_by    BIGINT,
    created_at    TIMESTAMP      NOT NULL DEFAULT LOCALTIMESTAMP,
    updated_at    TIMESTAMP,
    archived      BOOLEAN        NOT NULL DEFAULT FALSE
);

ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS name         VARCHAR(150);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS base_url     VARCHAR(2048);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS utm_source   VARCHAR(255);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS utm_medium   VARCHAR(255);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS utm_campaign VARCHAR(255);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS utm_content  VARCHAR(255);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS utm_term     VARCHAR(255);
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS created_by   BIGINT;
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS created_at   TIMESTAMP;
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS updated_at   TIMESTAMP;
ALTER TABLE utm_links ADD COLUMN IF NOT EXISTS archived     BOOLEAN;

UPDATE utm_links SET archived = FALSE WHERE archived IS NULL;
UPDATE utm_links SET created_at = LOCALTIMESTAMP WHERE created_at IS NULL;
ALTER TABLE utm_links ALTER COLUMN archived SET DEFAULT FALSE;
ALTER TABLE utm_links ALTER COLUMN archived SET NOT NULL;
ALTER TABLE utm_links ALTER COLUMN created_at SET DEFAULT LOCALTIMESTAMP;
ALTER TABLE utm_links ALTER COLUMN created_at SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint
                   WHERE conrelid = 'utm_links'::regclass AND contype = 'f'
                     AND confrelid = 'users'::regclass) THEN
        ALTER TABLE utm_links ADD CONSTRAINT fk_utm_links_created_by
            FOREIGN KEY (created_by) REFERENCES users (id);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_utm_links_name') THEN
        ALTER TABLE utm_links ADD CONSTRAINT ck_utm_links_name CHECK (char_length(btrim(name)) > 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_utm_links_base_url') THEN
        ALTER TABLE utm_links ADD CONSTRAINT ck_utm_links_base_url
            CHECK (base_url LIKE 'http://%' OR base_url LIKE 'https://%');
    END IF;
    -- Bitta UTM to'plami — bitta havola (lidlar soni shu kalit bo'yicha). Dublikat bo'lsa indeks qo'yilmaydi.
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_utm_links_params') THEN
        IF EXISTS (SELECT 1 FROM utm_links
                   GROUP BY lower(utm_source), lower(utm_medium), lower(utm_campaign),
                            lower(COALESCE(utm_content, '')), lower(COALESCE(utm_term, ''))
                   HAVING count(*) > 1) THEN
            RAISE NOTICE 'utm_links: takroriy UTM to''plami bor — ux_utm_links_params qo''yilmadi';
        ELSE
            CREATE UNIQUE INDEX ux_utm_links_params ON utm_links (
                lower(utm_source), lower(utm_medium), lower(utm_campaign),
                lower(COALESCE(utm_content, '')), lower(COALESCE(utm_term, '')));
        END IF;
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_utm_links_archived ON utm_links (archived, created_at);

COMMIT;
