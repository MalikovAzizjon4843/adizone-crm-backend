-- Kassa yozuvi "qo'lda kiritilgan" belgisi va uni bekor qilish (buyurtmachi hodisasi 2026-12-14).
--
--   cash_transactions.manual_entry BOOLEAN NOT NULL DEFAULT FALSE
--     TRUE  - qo'lda kiritilgan: POST /api/cash-registers/{id}/income, /{id}/expense, /transfer.
--     FALSE - avtomatik: o'quvchi to'lovi, imtihon, oylik, xarajat moduli (/api/finance/expenses), kitob sotuvi/xaridi,
--             o'quvchiga qaytarish, kunlik topshirish, cut-over, REVERSAL.
--   Faqat TRUE kirim/chiqimni SA bekor qila oladi: POST /api/cash-registers/transactions/{id}/void (sabab majburiy,
--   asl yozuv o'chirilmaydi - REVERSAL qo'shiladi, chelaklar qaytadi, audit CASH_VOID). Yangi ilova har yangi yozuvga
--   belgini O'ZI qo'yadi (avtomatik - FALSE, qo'lda - TRUE); bu skript faqat ESKI (NULL) yozuvlarni belgilaydi.
--
-- Eski yozuv uchun qoida - EHTIYOTKOR (shubhali yozuv FALSE qoladi, ya'ni bekor qilinmaydi):
--   INCOME  - payment_id / exam_registration_id / book_sale_id / related_tx_id yo'q, kategoriya bor va SYSTEM emas,
--             eski to'lov kirimi emas (izoh "To'lov #..." yoki nomi "O'quvchi to'lovi" emas), kitob sotuviga bog'lanmagan.
--   EXPENSE - payroll_id / book_supplier_payment_id / related_tx_id yo'q, kategoriya bor va SYSTEM emas, nomi AYNAN
--             kategoriya nomi (qo'lda chiqim shunday nomlanadi; xarajat moduli - "Kategoriya: sarlavha"), va shu kassa,
--             summa, sana, kategoriya bilan xarajat (expenses) qatori YO'Q.
--   TRANSFER - "Ko'chirish (chiqim|kirim)", cut-over emas (o'tkazma bekor qilinmaydi - faqat ma'lumot uchun).
--   Hammasi - status COMPLETED. Qolgan NULL lar - FALSE.
--
-- V103 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN (yoki keyin - farqi yo'q), QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V104__cash_manual_entry.sql
-- Idempotent - qayta bajarish xavfsiz (faqat NULL qatorlarga tegadi). Matn ASCII. Summalar, chelaklar, kategoriyalar,
-- hisobotlar - o'zgarmaydi. Diagnoz: docs/ops/cash-online-expense-diag.sql.

BEGIN;

-- -- 0. Himoya va diagnoz (NOTICE) ----------------------------------------------
DO $$
DECLARE
    v_missing TEXT;
    v_has_col BOOLEAN;
    v_null    BIGINT := 0;
    v_true    BIGINT := 0;
BEGIN
    SELECT string_agg(t, ', ') INTO v_missing
      FROM unnest(ARRAY['cash_transactions', 'cash_categories', 'expenses', 'book_sales']) AS t
     WHERE to_regclass('public.' || t) IS NULL;
    IF v_missing IS NOT NULL THEN
        RAISE EXCEPTION 'V104: jadval(lar) topilmadi: % - avval V86/V87 bajarilgan bo''lishi kerak', v_missing;
    END IF;
    v_has_col := EXISTS (SELECT 1 FROM information_schema.columns
                          WHERE table_schema = 'public' AND table_name = 'cash_transactions'
                            AND column_name = 'manual_entry');
    IF v_has_col THEN
        EXECUTE 'SELECT count(*) FILTER (WHERE manual_entry IS NULL), count(*) FILTER (WHERE manual_entry)
                   FROM cash_transactions' INTO v_null, v_true;
    END IF;
    RAISE NOTICE 'V104 oldin: manual_entry ustuni = %, NULL = %, TRUE = %', v_has_col, v_null, v_true;
END $$;

-- -- 1. Ustun (Hibernate ddl-auto: update oldin qo'shgan bo'lsa ham ishlaydi) -------
ALTER TABLE cash_transactions ADD COLUMN IF NOT EXISTS manual_entry BOOLEAN;

-- -- 2. Eski qo'lda kirim / chiqim / o'tkazma -> TRUE ------------------------------
UPDATE cash_transactions t
   SET manual_entry = TRUE
 WHERE t.manual_entry IS NULL
   AND t.status = 'COMPLETED'
   AND t.related_tx_id IS NULL
   AND (
        (t.type = 'INCOME'
         AND t.payment_id IS NULL
         AND t.exam_registration_id IS NULL
         AND t.book_sale_id IS NULL
         AND t.category IS NOT NULL
         AND NOT EXISTS (SELECT 1 FROM cash_categories c WHERE c.code = t.category AND c.scope = 'SYSTEM')
         AND COALESCE(t.note, '') NOT LIKE 'To''lov #%'
         AND COALESCE(t.transaction_name, '') <> 'O''quvchi to''lovi'
         AND NOT EXISTS (SELECT 1 FROM book_sales s WHERE s.cash_transaction_id = t.id))
     OR (t.type = 'EXPENSE'
         AND t.payroll_id IS NULL
         AND t.book_supplier_payment_id IS NULL
         AND t.category IS NOT NULL
         AND EXISTS (SELECT 1 FROM cash_categories c
                      WHERE c.code = t.category AND c.scope <> 'SYSTEM' AND c.name = t.transaction_name)
         AND NOT EXISTS (SELECT 1 FROM expenses e
                          WHERE e.cash_register_id = t.cash_register_id
                            AND e.amount = t.amount
                            AND e.expense_date = t.transaction_date
                            AND e.category = t.category))
     OR (t.type = 'TRANSFER'
         AND t.transaction_name IN ('Ko''chirish (chiqim)')
         AND COALESCE(t.note, '') NOT LIKE 'Cut-over%')
   );

-- O'tkazmaning kirim qatori (related_tx_id = chiqim qatori) - chiqim qatori bilan birga
UPDATE cash_transactions t
   SET manual_entry = TRUE
 WHERE t.manual_entry IS NULL
   AND t.type = 'TRANSFER'
   AND t.transaction_name = 'Ko''chirish (kirim)'
   AND COALESCE(t.note, '') NOT LIKE 'Cut-over%';

-- -- 3. Qolgan eski yozuvlar - avtomatik (FALSE); keyin DEFAULT va NOT NULL -----------
UPDATE cash_transactions SET manual_entry = FALSE WHERE manual_entry IS NULL;
ALTER TABLE cash_transactions ALTER COLUMN manual_entry SET DEFAULT FALSE;
ALTER TABLE cash_transactions ALTER COLUMN manual_entry SET NOT NULL;

-- -- 4. Natija (NOTICE) -------------------------------------------------------------
DO $$
DECLARE
    v_rec RECORD;
BEGIN
    FOR v_rec IN
        SELECT type, manual_entry, count(*) AS n
          FROM cash_transactions
         GROUP BY type, manual_entry
         ORDER BY type, manual_entry
    LOOP
        RAISE NOTICE 'V104 keyin: % manual_entry=% - % ta', v_rec.type, v_rec.manual_entry, v_rec.n;
    END LOOP;
END $$;

COMMIT;
