-- To'lovni ikki usulga bo'lish: "Naqd + terminal" (PaymentMethod.CASH_AND_TERMINAL, kassa chelagi SPLIT).
-- Masalan 700 000 = 400 000 naqd + 300 000 terminal.
--
--   * payments.split_cash_part / split_terminal_part — to'lovning o'zida qismlar (chek, analitika). Faqat kassaga
--     CASH_AND_TERMINAL bilan tushgan to'lovda to'ldiriladi; boshqa hamma to'lovda ikkalasi NULL (mavjud yozuvlar
--     o'zgarmaydi). ck_payments_split_parts: ikkalasi NULL YOKI ikkalasi > 0 va yig'indisi = cash_amount
--     (kassaga tushgan real pul).
--   * cash_transactions — YANGI USTUN YO'Q: mavjud cash_part / card_part ishlatiladi. card_part = SPLIT usulining
--     naqdsiz qismi: CASH_AND_CARD da karta, CASH_AND_TERMINAL da terminal (kanal usuldan aniqlanadi —
--     PaymentChannel.split). Chelaklar (cash_balance / plastic_balance), teskari yozuv (REVERSAL), kassalararo
--     o'tkazma va kunlik topshirish shu ikki ustun bilan allaqachon ishlaydi.
--     ck_cash_transactions_cash_terminal: CASH_AND_TERMINAL yozuvida ikkala qism > 0 va yig'indisi = amount.
--   * Eski Hibernate enum CHECK lari (payment_method ... = ANY (ARRAY[...])) yangi qiymatni rad etadi —
--     CASH_AND_TERMINAL ni bilmaganlari o'chiriladi (EnumCheckConstraintCleaner ham ishga tushishda shuni qiladi;
--     bu yerda — ilova ishga tushguncha ham xavfsiz bo'lsin).
--
-- V95 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V96__payment_cash_terminal_split.sql
-- Idempotent (IF NOT EXISTS / pg_constraint tekshiruvi) — qayta bajarish xavfsiz. Matn ASCII.
-- Hibernate (ddl-auto: update) ustunlarni oldin yaratgan bo'lsa ham ishlaydi.
-- CHECK lar "IN (...)" siz ("= OR" uslubi) — EnumCheckConstraintCleaner ularga tegmaydi.
-- Har qismda IS NOT NULL aniq yozilgan: NULL qatnashgan ifoda NULL beradi va CHECK uni O'TKAZIB yuboradi.

BEGIN;

-- -- 1. payments: qismlar ---------------------------------------------------------
ALTER TABLE payments ADD COLUMN IF NOT EXISTS split_cash_part     NUMERIC(12,2);
ALTER TABLE payments ADD COLUMN IF NOT EXISTS split_terminal_part NUMERIC(12,2);

-- -- 2. Yangi qiymatni rad etadigan eski enum CHECK lari --------------------------
DO $$
DECLARE
    c record;
BEGIN
    FOR c IN
        SELECT conrelid::regclass::text AS tbl, conname
          FROM pg_constraint
         WHERE contype = 'c'
           AND connamespace = 'public'::regnamespace
           AND pg_get_constraintdef(oid) LIKE '%payment_method%'
           AND pg_get_constraintdef(oid) LIKE '%= ANY %ARRAY[%'
           AND pg_get_constraintdef(oid) NOT LIKE '%CASH_AND_TERMINAL%'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', c.tbl, c.conname);
        RAISE NOTICE 'V96: % (%) - eski payment_method CHECK o''chirildi', c.conname, c.tbl;
    END LOOP;
END $$;

-- -- 3. CHECK lar -----------------------------------------------------------------
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_payments_split_parts') THEN
        ALTER TABLE payments ADD CONSTRAINT ck_payments_split_parts
            CHECK ((split_cash_part IS NULL AND split_terminal_part IS NULL)
                OR (split_cash_part IS NOT NULL AND split_terminal_part IS NOT NULL AND cash_amount IS NOT NULL
                    AND split_cash_part > 0 AND split_terminal_part > 0
                    AND split_cash_part + split_terminal_part = cash_amount));
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_cash_transactions_cash_terminal') THEN
        ALTER TABLE cash_transactions ADD CONSTRAINT ck_cash_transactions_cash_terminal
            CHECK (payment_method IS NULL OR payment_method <> 'CASH_AND_TERMINAL'
                OR (cash_part IS NOT NULL AND card_part IS NOT NULL AND amount IS NOT NULL
                    AND cash_part > 0 AND card_part > 0 AND cash_part + card_part = amount));
    END IF;
END $$;

COMMIT;

-- -- 4. TEKSHIRUV (faqat o'qiydi) ---------------------------------------------------
-- Kutilgan: ikkala constraint bor; qismli to'lovlar soni (birinchi bajarishda 0).
SELECT (SELECT COUNT(*) FROM pg_constraint
         WHERE conname = 'ck_payments_split_parts' OR conname = 'ck_cash_transactions_cash_terminal') AS checks,
       (SELECT COUNT(*) FROM payments WHERE split_cash_part IS NOT NULL)                           AS split_payments;
