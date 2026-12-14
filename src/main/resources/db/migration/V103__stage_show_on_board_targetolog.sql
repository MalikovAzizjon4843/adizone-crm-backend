-- Bosqichni kanban doskasidan yashirish va TARGETOLOG roli (buyurtmachi so'rovi 2026-12-14).
--
--   1. lead_stages.show_on_board BOOLEAN NOT NULL DEFAULT TRUE - FALSE bo'lsa bosqich kanban va kanban-stats
--      ustunlaridan chiqadi (ro'yxat, qidiruv, filtr, lid kartasi, analitika, konversiya, bulk - o'zgarmaydi).
--      Mavjud bosqichlar - TRUE (avvalgi xulq). Hibernate (ddl-auto: update) ustunni oldin qo'shgan bo'lsa ham
--      ishlaydi: NULL -> TRUE, DEFAULT va NOT NULL qayta qo'yiladi.
--   2. users.role = 'TARGETOLOG' (faqat o'qish roli). Rol Java enumida (UserRole) - alohida jadval yo'q, seed
--      ma'lumoti yo'q. Faqat himoya: rollar ro'yxatini sanab o'tadigan eski CHECK constraint (Hibernate
--      @Enumerated yaratgan, masalan users_role_check) TARGETOLOG ni bilmasa - o'chiriladi (EnumCheckConstraintCleaner
--      ilova ishga tushganda ham shuni qiladi; migratsiya undan oldin bajariladi). Faqat 'SALES_HEAD' ni sanab,
--      'TARGETOLOG' ni sanamagan CHECK lar - boshqa constraintlarga tegilmaydi.
--
-- V102 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V103__stage_show_on_board_targetolog.sql
-- Idempotent - qayta bajarish xavfsiz. Matn ASCII. Lidlar, bosqich kodlari, kind/category - o'zgarmaydi.

BEGIN;

-- -- 0. Diagnoz (NOTICE) ------------------------------------------------------
DO $$
DECLARE
    v_has_col BOOLEAN;
    v_hidden  INTEGER := 0;
    v_targ    INTEGER;
BEGIN
    v_has_col := EXISTS (SELECT 1 FROM information_schema.columns
                          WHERE table_name = 'lead_stages' AND column_name = 'show_on_board');
    IF v_has_col THEN
        EXECUTE 'SELECT count(*) FROM lead_stages WHERE show_on_board IS NOT TRUE' INTO v_hidden;
    END IF;
    SELECT count(*) INTO v_targ FROM users WHERE role = 'TARGETOLOG';
    RAISE NOTICE 'V103 oldin: show_on_board ustuni = %, doskadan yashirin bosqichlar = %, TARGETOLOG foydalanuvchilar = %',
        v_has_col, v_hidden, v_targ;
END $$;

-- -- 1. lead_stages.show_on_board ---------------------------------------------
ALTER TABLE lead_stages ADD COLUMN IF NOT EXISTS show_on_board BOOLEAN;
UPDATE lead_stages SET show_on_board = TRUE WHERE show_on_board IS NULL;
ALTER TABLE lead_stages ALTER COLUMN show_on_board SET DEFAULT TRUE;
ALTER TABLE lead_stages ALTER COLUMN show_on_board SET NOT NULL;

-- -- 2. Rollarni sanaydigan eski CHECK lar (TARGETOLOG siz) --------------------
DO $$
DECLARE
    v_rec RECORD;
    v_n   INTEGER := 0;
BEGIN
    FOR v_rec IN
        SELECT c.conrelid::regclass::text AS tbl, c.conname
          FROM pg_constraint c
         WHERE c.contype = 'c'
           AND c.connamespace = 'public'::regnamespace
           AND pg_get_constraintdef(c.oid) LIKE '%''SALES_HEAD''%'
           AND pg_get_constraintdef(c.oid) NOT LIKE '%''TARGETOLOG''%'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', v_rec.tbl, v_rec.conname);
        RAISE NOTICE 'V103: rol CHECK o''chirildi: % (%)', v_rec.conname, v_rec.tbl;
        v_n := v_n + 1;
    END LOOP;
    RAISE NOTICE 'V103: % ta rol CHECK o''chirildi', v_n;
END $$;

COMMIT;
