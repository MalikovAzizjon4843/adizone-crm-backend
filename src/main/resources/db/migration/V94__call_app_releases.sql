-- "Adizone Qo'ng'iroqlar": Android ilova (APK) relizlari — CRM orqali tarqatish va yangilash (docs/design/calls.md §4.9, §7.5).
--   * call_app_releases — SUPER_ADMIN yuklagan APK. Fayl diskda (app.calls.apk-dir, standart /opt/crm/uploads/apk/),
--                         bazada nisbiy yo'l (file_path), SHA-256 (server hisoblaydi) va hajm.
--     version_code       — Android versionCode; UNIQUE, har yangi reliz avvalgi eng kattasidan KATTA (servis tekshiradi).
--     version_name       — "1.0.3" kabi; yuklab olish fayli nomi "adizone-calls-{version_name}.apk".
--     min_supported_version_code — ilova o'z versionCode'i bundan past bo'lsa majburiy yangilanadi (NULL — cheklov yo'q).
--     is_active          — faol relizlardan eng katta version_code — "eng so'nggi" (GET /api/calls/app/version,
--                          ochiq GET /api/calls/download/latest.apk). Nofaol qilish — ortga qaytarish (rollback).
--     uploaded_by        — yuklagan xodim (o'chirilsa NULL).
--
-- V93 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V94__call_app_releases.sql
-- Idempotent (IF NOT EXISTS / pg_constraint tekshiruvi) — qayta bajarish xavfsiz. Mavjud ma'lumotga tegmaydi.
-- Hibernate (ddl-auto: update) jadvalni oldin yaratgan bo'lsa ham ishlaydi: ustunlar ADD COLUMN IF NOT EXISTS,
-- cheklovlar nomi bo'yicha tekshiriladi.
-- CHECK lar "IN (...)" siz — EnumCheckConstraintCleaner ularga tegmaydi.
-- Disk: /opt/crm/uploads/apk/ — `crm` foydalanuvchisi yoza olsin (servis katalogni o'zi yaratadi).

BEGIN;

CREATE TABLE IF NOT EXISTS call_app_releases (
    id                          BIGSERIAL     PRIMARY KEY,
    version_code                INTEGER       NOT NULL,
    version_name                VARCHAR(50)   NOT NULL,
    file_path                   VARCHAR(255)  NOT NULL,   -- app.calls.apk-dir ga nisbatan
    sha256                      VARCHAR(64)   NOT NULL,   -- hex, server hisoblaydi
    size_bytes                  BIGINT        NOT NULL,
    min_supported_version_code  INTEGER,
    notes                       VARCHAR(2000),
    is_active                   BOOLEAN       NOT NULL DEFAULT TRUE,
    uploaded_by                 BIGINT,
    created_at                  TIMESTAMP     NOT NULL    -- Toshkent vaqti, zonasiz (ilova yozadi)
);

-- Hibernate yaratgan (yoki qisman) jadval uchun — yetishmagan ustunlar
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS version_code               INTEGER;
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS version_name               VARCHAR(50);
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS file_path                  VARCHAR(255);
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS sha256                     VARCHAR(64);
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS size_bytes                 BIGINT;
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS min_supported_version_code INTEGER;
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS notes                      VARCHAR(2000);
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS is_active                  BOOLEAN;
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS uploaded_by                BIGINT;
ALTER TABLE call_app_releases ADD COLUMN IF NOT EXISTS created_at                 TIMESTAMP;

UPDATE call_app_releases SET is_active = TRUE WHERE is_active IS NULL;
ALTER TABLE call_app_releases ALTER COLUMN is_active SET DEFAULT TRUE;
ALTER TABLE call_app_releases ALTER COLUMN is_active SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN version_code SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN version_name SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN file_path SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN sha256 SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN size_bytes SET NOT NULL;
ALTER TABLE call_app_releases ALTER COLUMN created_at SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ux_call_app_releases_version_code') THEN
        ALTER TABLE call_app_releases ADD CONSTRAINT ux_call_app_releases_version_code UNIQUE (version_code);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_call_app_releases_version_code') THEN
        ALTER TABLE call_app_releases ADD CONSTRAINT ck_call_app_releases_version_code CHECK (version_code > 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_call_app_releases_min_supported') THEN
        ALTER TABLE call_app_releases ADD CONSTRAINT ck_call_app_releases_min_supported
            CHECK (min_supported_version_code IS NULL
                OR (min_supported_version_code > 0 AND min_supported_version_code <= version_code));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_call_app_releases_size') THEN
        ALTER TABLE call_app_releases ADD CONSTRAINT ck_call_app_releases_size CHECK (size_bytes > 0);
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fk_call_app_releases_uploaded_by') THEN
        ALTER TABLE call_app_releases ADD CONSTRAINT fk_call_app_releases_uploaded_by
            FOREIGN KEY (uploaded_by) REFERENCES users (id) ON DELETE SET NULL;
    END IF;
END $$;

COMMIT;
