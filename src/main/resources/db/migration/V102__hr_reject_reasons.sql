-- Vakansiya (HR) voronkasi uchun rad etish sabablari (buyurtmachi so'rovi 2026-12-14).
--
--   1. Voronkasiz (pipeline_id IS NULL = "barcha voronkalar") sabablar SALES ga bog'lanadi - hozirgi sotuv sabablari
--      ("O'qishga kirgan", "Lokatsiya to'g'ri kelmadi" ...) HR rad etish oynasida ko'rinmasin. Faqat BIRINCHI bajarishda:
--      HR da V102 seed sabablaridan birortasi allaqachon bo'lsa - qadam o'tkazib yuboriladi (admin keyin ataylab NULL
--      qilgan sabab qayta bajarishda yana SALES ga bog'lanmaydi). SALES topilmasa - default voronka.
--   2. Nom noyobligi GLOBAL dan VORONKA ICHIDA ga o'tadi: ux_lead_reject_reasons_name (lower(btrim(name))) o'rniga
--      ux_lead_reject_reasons_pipeline_name (COALESCE(pipeline_id, 0), lower(btrim(name))) - HR "Boshqa" sotuvdagi
--      "Boshqa" bilan to'qnashmasin. Servis (LeadRejectReasonService) qo'shimcha tekshiradi: voronkasiz (NULL) sabab
--      har qaysi voronkadagi bir xil nom bilan ham takror hisoblanadi.
--   3. HR sabablari - HR voronkasiga, faqat shu voronkada shu nom yo'q bo'lsa (admin o'zgartirgan / nofaol qilgani
--      tiklanmaydi): "Nomzod mos kelmadi", "Javob bermadi / bog'lanib bo'lmadi", "Boshqa ish topdi",
--      "Maosh/shart to'g'ri kelmadi", "Boshqa" (izoh majburiy - requires_comment = TRUE).
--      HR voronkasi yo'q bo'lsa (V101 bajarilmagan) - hech narsa qo'shilmaydi, NOTICE.
--
-- V101 dan KEYIN, ILOVANI YANGI JAR BILAN ISHGA TUSHIRISHDAN OLDIN, QO'LDA, crm_user bilan:
--   psql -X -v ON_ERROR_STOP=1 -f V102__hr_reject_reasons.sql
-- Avval docs/ops/v102-hr-reasons-diag.sql (faqat o'qiydi) - qaysi sabablar SALES ga ketishini ko'ring.
-- Idempotent - qayta bajarish xavfsiz. Matn ASCII. Yangi ustun yo'q (pipeline_id V101 da).

BEGIN;

-- -- 0. Diagnoz (NOTICE) ------------------------------------------------------
DO $$
DECLARE
    v_null  INTEGER;
    v_sales INTEGER;
    v_hr    INTEGER;
BEGIN
    SELECT count(*) FILTER (WHERE r.pipeline_id IS NULL),
           count(*) FILTER (WHERE p.code = 'SALES'),
           count(*) FILTER (WHERE p.code = 'HR')
      INTO v_null, v_sales, v_hr
      FROM lead_reject_reasons r
      LEFT JOIN lead_pipelines p ON p.id = r.pipeline_id;
    RAISE NOTICE 'V102 oldin: voronkasiz (hammasi uchun) = %, SALES = %, HR = %', v_null, v_sales, v_hr;
END $$;

-- -- 1. Voronkasiz sabablar -> SALES (faqat birinchi bajarishda) --------------
DO $$
DECLARE
    v_sales_id BIGINT;
    v_hr_id    BIGINT;
    v_done     BOOLEAN;
    v_n        INTEGER;
BEGIN
    SELECT id INTO v_hr_id FROM lead_pipelines WHERE code = 'HR';
    SELECT id INTO v_sales_id FROM lead_pipelines WHERE code = 'SALES';
    IF v_sales_id IS NULL THEN
        SELECT id INTO v_sales_id FROM lead_pipelines WHERE is_default = TRUE ORDER BY id LIMIT 1;
    END IF;
    IF v_sales_id IS NULL THEN
        RAISE NOTICE 'V102: SALES / default voronka yo''q (V101 bajarilmaganmi?) - sabablar bog''lanmadi';
        RETURN;
    END IF;
    v_done := v_hr_id IS NOT NULL AND EXISTS (
        SELECT 1 FROM lead_reject_reasons
         WHERE pipeline_id = v_hr_id
           AND lower(btrim(name)) IN ('nomzod mos kelmadi', 'javob bermadi / bog''lanib bo''lmadi',
                                      'boshqa ish topdi', 'maosh/shart to''g''ri kelmadi', 'boshqa'));
    IF v_done THEN
        RAISE NOTICE 'V102: HR sabablari allaqachon bor - voronkasiz sabablar qayta bog''lanmadi';
        RETURN;
    END IF;
    UPDATE lead_reject_reasons SET pipeline_id = v_sales_id WHERE pipeline_id IS NULL;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    RAISE NOTICE 'V102: % ta voronkasiz sabab SALES (id=%) ga bog''landi', v_n, v_sales_id;
END $$;

-- -- 2. Nom noyobligi - voronka ichida ----------------------------------------
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_reject_reasons_pipeline_name') THEN
        IF EXISTS (SELECT 1 FROM lead_reject_reasons
                   GROUP BY COALESCE(pipeline_id, 0), lower(btrim(name)) HAVING count(*) > 1) THEN
            RAISE NOTICE 'V102: voronka ichida takroriy nomlar bor - ux_lead_reject_reasons_pipeline_name qo''yilmadi';
        ELSE
            CREATE UNIQUE INDEX ux_lead_reject_reasons_pipeline_name
                ON lead_reject_reasons (COALESCE(pipeline_id, 0), lower(btrim(name)));
        END IF;
    END IF;
    -- Eski global indeks faqat yangisi turgan bo'lsa olib tashlanadi (aks holda noyoblik umuman qolmasdi)
    IF EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_reject_reasons_pipeline_name')
       AND EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_reject_reasons_name') THEN
        DROP INDEX ux_lead_reject_reasons_name;
    END IF;
END $$;

-- -- 3. HR sabablari ----------------------------------------------------------
-- Global indeks hali turgan bo'lsa (2-qadam o'tkazib yuborilgan) va nom boshqa voronkada bor bo'lsa - o'sha sabab
-- qo'shilmaydi (unique xatosi o'rniga NOTICE), qolganlari qo'shiladi.
DO $$
DECLARE
    v_hr_id  BIGINT;
    v_global BOOLEAN;
    v_rec    RECORD;
    v_n      INTEGER := 0;
BEGIN
    SELECT id INTO v_hr_id FROM lead_pipelines WHERE code = 'HR';
    IF v_hr_id IS NULL THEN
        RAISE NOTICE 'V102: HR voronkasi yo''q (V101 bajarilmaganmi?) - HR sabablari qo''shilmadi';
        RETURN;
    END IF;
    v_global := EXISTS (SELECT 1 FROM pg_class WHERE relname = 'ux_lead_reject_reasons_name');
    FOR v_rec IN
        SELECT * FROM (VALUES
            (1, 'Nomzod mos kelmadi',                    FALSE),
            (2, 'Javob bermadi / bog''lanib bo''lmadi', FALSE),
            (3, 'Boshqa ish topdi',                      FALSE),
            (4, 'Maosh/shart to''g''ri kelmadi',         FALSE),
            (5, 'Boshqa',                                TRUE)
        ) AS t (sort_order, name, requires_comment)
    LOOP
        IF EXISTS (SELECT 1 FROM lead_reject_reasons
                    WHERE COALESCE(pipeline_id, 0) = v_hr_id AND lower(btrim(name)) = lower(v_rec.name)) THEN
            CONTINUE;
        END IF;
        IF v_global AND EXISTS (SELECT 1 FROM lead_reject_reasons WHERE lower(btrim(name)) = lower(v_rec.name)) THEN
            RAISE NOTICE 'V102: "%" boshqa voronkada bor va global indeks turibdi - qo''shilmadi', v_rec.name;
            CONTINUE;
        END IF;
        INSERT INTO lead_reject_reasons (name, requires_comment, sort_order, is_active, pipeline_id, created_at)
        VALUES (v_rec.name, v_rec.requires_comment, v_rec.sort_order, TRUE, v_hr_id, LOCALTIMESTAMP);
        v_n := v_n + 1;
    END LOOP;
    RAISE NOTICE 'V102: % ta HR sababi qo''shildi', v_n;
END $$;

COMMIT;
