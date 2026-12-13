-- O'qishni guruh tugashidan oldin tugatish (buyurtmachi so'rovi 2026-12-13).
--
--   * student_groups.planned_end_date    — o'quvchining oxirgi o'qish kuni. Shu kuni (yoki keyin) boshlanadigan davr
--     ochilmaydi; shu kun tushgan davr summasi darslar bo'yicha: min(c, dars narxi x darslar[period_start, sana]).
--     Kunlik billing job shu kuni yozilmani yopadi (exit_reason_code = GRADUATED, leave_date = exit_date = sana).
--     Guruh end_date bilan birga — samarali tugash = ikkalasidan kichigi (V81 qoidasi umumlashtirildi).
--   * student_groups.planned_end_amount  — oxirgi davr summasi qo'lda (SA/ADMIN, izoh majburiy); NULL — darslar bo'yicha.
--   * student_groups.planned_end_comment — izoh.
--   * billing_periods.manual_amount      — davr summasi qo'lda belgilangan (qayta hisob va bekor qilish uni topadi).
--
-- Mavjud yozuvlar o'zgarmaydi: yangi ustunlar NULL / FALSE, hech bir davr qayta hisoblanmaydi.
--
-- V96 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V97__student_group_planned_end.sql
-- Idempotent (IF NOT EXISTS / pg_constraint tekshiruvi) — qayta bajarish xavfsiz. Matn ASCII.
-- Hibernate (ddl-auto: update) ustunlarni oldin yaratgan bo'lsa ham ishlaydi (manual_amount NULL lari FALSE qilinadi).

BEGIN;

-- -- 1. student_groups ---------------------------------------------------------------
ALTER TABLE student_groups ADD COLUMN IF NOT EXISTS planned_end_date    DATE;
ALTER TABLE student_groups ADD COLUMN IF NOT EXISTS planned_end_amount  NUMERIC(12,2);
ALTER TABLE student_groups ADD COLUMN IF NOT EXISTS planned_end_comment VARCHAR(500);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_student_groups_planned_end_amount') THEN
        ALTER TABLE student_groups ADD CONSTRAINT ck_student_groups_planned_end_amount
            CHECK (planned_end_amount IS NULL
                OR (planned_end_amount >= 0 AND planned_end_date IS NOT NULL));
    END IF;
END $$;

-- Kunlik job: "bugun yoki undan oldin tugaydigan ochiq yozilmalar"
CREATE INDEX IF NOT EXISTS idx_student_groups_planned_end
    ON student_groups (planned_end_date)
    WHERE planned_end_date IS NOT NULL;

-- -- 2. billing_periods ----------------------------------------------------------------
-- NOT NULL DEFAULT bilan qo'shish PostgreSQL 11+ da jadvalni qayta yozmaydi.
ALTER TABLE billing_periods ADD COLUMN IF NOT EXISTS manual_amount BOOLEAN NOT NULL DEFAULT FALSE;
-- Hibernate ustunni oldin NULL-li qilib yaratgan bo'lsa
UPDATE billing_periods SET manual_amount = FALSE WHERE manual_amount IS NULL;
ALTER TABLE billing_periods ALTER COLUMN manual_amount SET DEFAULT FALSE;
ALTER TABLE billing_periods ALTER COLUMN manual_amount SET NOT NULL;

COMMIT;
