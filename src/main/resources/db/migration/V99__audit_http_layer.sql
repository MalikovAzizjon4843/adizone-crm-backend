-- Audit: deyarli har bir API (buyurtmachi so'rovi 2026-12-13) — umumiy HTTP audit qatlami.
--
--   * source          — ANNOTATION (@Audited servis amali) | HTTP (faqat so'rov qatlami, HttpAuditFilter).
--                       NULL — V99 dan oldingi yozuv, ANNOTATION deb hisoblanadi (ilova shunday o'qiydi).
--   * module          — students, payments, cash, expenses, payroll, groups, leads, ... (AuditModules).
--   * http_method, path (shablon, query'siz: /api/students/{id}/groups/{enrollmentId}), status_code,
--     success, duration_ms — so'rov natijasi. success NULL (eski yozuv) — true deb hisoblanadi.
--   * request_summary — so'rov qisqa mazmuni (JSON, <= 2 KB, parol/token/karta/pasport va h.k. NIQOBLANGAN;
--                       fayl yuklashda faqat nomi va hajmi).
--
-- Eski yozuvlar O'ZGARMAYDI: UPDATE yo'q, ustunlar standart qiymatsiz (PostgreSQL 11+ da ADD COLUMN NULL —
-- jadval qayta yozilmaydi, bir zumda). Indekslar CREATE INDEX IF NOT EXISTS; katta jadvalda (> 1 mln qator)
-- ish vaqtida bajarish kerak bo'lsa — pastdagi CREATE INDEX larni tranzaksiyadan tashqarida CONCURRENTLY bilan
-- qo'lda bajaring (izoh oxirida).
--
-- V98 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V99__audit_http_layer.sql
-- Idempotent (IF NOT EXISTS) — qayta bajarish xavfsiz. Matn ASCII. Hibernate (ddl-auto: update) ustunlarni
-- oldin yaratgan bo'lsa ham ishlaydi (mavjud ustun o'tkazib yuboriladi).

BEGIN;

-- -- 1. Ustunlar ------------------------------------------------------------------------------
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS source          VARCHAR(20);
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS module          VARCHAR(40);
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS http_method     VARCHAR(10);
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS path            VARCHAR(255);
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS status_code     INTEGER;
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS success         BOOLEAN;
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS duration_ms     BIGINT;
ALTER TABLE audit_logs ADD COLUMN IF NOT EXISTS request_summary TEXT;

-- Hibernate oldin boshqa uzunlik bilan yaratgan bo'lsa ham — kamida shu uzunlik (qisqartirmaydi).
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'audit_logs' AND column_name = 'path'
                 AND character_maximum_length IS NOT NULL AND character_maximum_length < 255) THEN
        ALTER TABLE audit_logs ALTER COLUMN path TYPE VARCHAR(255);
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'audit_logs' AND column_name = 'module'
                 AND character_maximum_length IS NOT NULL AND character_maximum_length < 40) THEN
        ALTER TABLE audit_logs ALTER COLUMN module TYPE VARCHAR(40);
    END IF;
END $$;

-- -- 2. Indekslar --------------------------------------------------------------------------------
-- created_at (idx_audit_created), user_id (idx_audit_user), (entity_type, entity_id), action — avvaldan bor
-- (Hibernate @Index). Bu yerda IF NOT EXISTS: Hibernate yaratmagan muhitda ham bo'lsin.
CREATE INDEX IF NOT EXISTS idx_audit_created ON audit_logs (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_user    ON audit_logs (user_id);
CREATE INDEX IF NOT EXISTS idx_audit_entity  ON audit_logs (entity_type, entity_id);
CREATE INDEX IF NOT EXISTS idx_audit_action  ON audit_logs (action);
CREATE INDEX IF NOT EXISTS idx_audit_module  ON audit_logs (module);
CREATE INDEX IF NOT EXISTS idx_audit_success ON audit_logs (success);
CREATE INDEX IF NOT EXISTS idx_audit_source  ON audit_logs (source);
-- Saqlash muddati job'i (AuditRetentionJob): "HTTP va created_at < cutoff" — qisman indeks.
CREATE INDEX IF NOT EXISTS idx_audit_http_created
    ON audit_logs (created_at) WHERE source = 'HTTP';

COMMIT;

-- Ish vaqtida, katta jadvalda (qulflamasdan) — yuqoridagi indekslar o'rniga, BEGIN/COMMIT siz, birma-bir:
--   CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_audit_module  ON audit_logs (module);
--   CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_audit_success ON audit_logs (success);
--   CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_audit_source  ON audit_logs (source);
--   CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_audit_http_created ON audit_logs (created_at) WHERE source = 'HTTP';
--
-- Tekshirish (faqat o'qiydi):
--   SELECT column_name, data_type, character_maximum_length FROM information_schema.columns
--   WHERE table_name = 'audit_logs' ORDER BY ordinal_position;
--   SELECT indexname FROM pg_indexes WHERE tablename = 'audit_logs' ORDER BY indexname;
