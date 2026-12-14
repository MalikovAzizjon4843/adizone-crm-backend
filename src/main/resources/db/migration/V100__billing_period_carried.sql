-- Guruhga ko'chirishda joriy davr yangi yozilmaga "ko'chirilgan davr" bo'lib o'tadi (buyurtmachi xatosi 2026-12-14,
-- SG 551 / SG 483: transfer → muzlatish qaytarimi 0 bo'lib qolgan).
--
--   * billing_periods.carried_from_period_id — manba davr (eski yozilmaning transfer kunini qamragan davri; zanjirda —
--     oldingi ko'chirilgan davr). NULL — oddiy (o'z accrual'i bilan yozilgan) davr.
--   * billing_periods.carried_tx_id          — shu davr bilan yangi yozilmaga o'tgan TRANSFER_IN yozuvi (qarz yoki
--     ortiqcha to'lov); balans ko'chmagan bo'lsa NULL.
--
-- Ko'chirilgan davrda charge_tx_id = NULL: davr summasi manba yozilmada allaqachon PERIOD_CHARGE bilan olingan, yangi
-- yozilmada ledger yozuvi yo'q (ikki marta hisoblanmaydi). Shu sababli payroll, KPI, yig'imlar, retention
-- (charge_tx_id IS NOT NULL / paid_on filtrlari) uni sanamaydi; muzlatish, o'qishni tugatish, langar cheklovi va
-- keyingi transfer esa uni yozilmaning joriy davri sifatida ko'radi.
--
-- Mavjud yozuvlar o'zgarmaydi: yangi ustunlar NULL. Eski transferlar uchun ko'chirilgan davr ta'mir orqali yoziladi:
--   GET  /api/admin/repair/transfer-carried-periods            (dryRun hisobot)
--   POST /api/admin/repair/transfer-carried-periods?dryRun=false
-- Ta'sirlangan yozilmalar ro'yxati (faqat o'qiydi): docs/ops/transfer-carried-periods.sql
--
-- FK qo'yilmaydi: migratsiya rollback'i (BillingMigrationService) davrlarni o'chiradi — manba davrga havola uni
-- bloklamasin. Indeks — ta'mir va hisobot uchun.
--
-- V99 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V100__billing_period_carried.sql
-- Idempotent (IF NOT EXISTS) — qayta bajarish xavfsiz. Hibernate (ddl-auto: update) ustunlarni oldin yaratgan bo'lsa ham
-- ishlaydi. Matn ASCII.

BEGIN;

ALTER TABLE billing_periods ADD COLUMN IF NOT EXISTS carried_from_period_id BIGINT;
ALTER TABLE billing_periods ADD COLUMN IF NOT EXISTS carried_tx_id          BIGINT;

CREATE INDEX IF NOT EXISTS idx_billing_periods_carried_from
    ON billing_periods (carried_from_period_id)
    WHERE carried_from_period_id IS NOT NULL;

-- Bitta TRANSFER_IN — bitta ko'chirilgan davr (ta'mir idempotentligi uchun qo'shimcha himoya)
CREATE UNIQUE INDEX IF NOT EXISTS uk_billing_periods_carried_tx
    ON billing_periods (carried_tx_id)
    WHERE carried_tx_id IS NOT NULL;

COMMIT;
