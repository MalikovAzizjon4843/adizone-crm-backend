-- V102 dan OLDIN (va keyin) — FAQAT O'QIYDI. Prod bazada crm_user bilan:
--   psql -X -f docs/ops/v102-hr-reasons-diag.sql
-- Hech narsa yozmaydi (BEGIN READ ONLY ... ROLLBACK).

BEGIN READ ONLY;

-- 1. Rad etish sabablari voronka bo'yicha. "(hammasi)" — pipeline_id NULL: hozir HR rad etish oynasida ham
--    ko'rinadi. V102 ularni SALES ga bog'laydi (faqat birinchi bajarishda).
SELECT r.id,
       r.name,
       r.requires_comment,
       r.is_active,
       r.sort_order,
       COALESCE(p.code, '(hammasi)')                                     AS voronka,
       (SELECT count(*) FROM leads l WHERE l.reject_reason_id = r.id)    AS lidlar,
       CASE WHEN r.pipeline_id IS NULL THEN 'V102 -> SALES' ELSE '' END  AS v102
  FROM lead_reject_reasons r
  LEFT JOIN lead_pipelines p ON p.id = r.pipeline_id
 ORDER BY COALESCE(p.sort_order, 0), r.sort_order, r.id;

-- 2. HR lidlari, HOZIRGI sababi bilan (sotuv sababi bilan rad etilganlar — V102 dan keyin ham tarixda qoladi,
--    faqat yangi rad etishda sotuv sababi HR da tanlanmaydi).
SELECT r.name AS sabab, COALESCE(rp.code, '(hammasi)') AS sabab_voronkasi, count(*) AS hr_lidlar
  FROM leads l
  JOIN lead_stages s ON s.code = l.status
  JOIN lead_pipelines p ON p.id = s.pipeline_id AND p.code = 'HR'
  LEFT JOIN lead_reject_reasons r ON r.id = l.reject_reason_id
  LEFT JOIN lead_pipelines rp ON rp.id = r.pipeline_id
 WHERE l.reject_reason_id IS NOT NULL
 GROUP BY r.name, rp.code
 ORDER BY count(*) DESC;

-- 3. V102 nomlari bilan to'qnashuv: shu nomli sabab bormi (qaysi voronkada). Global indeks
--    (ux_lead_reject_reasons_name) V102 da voronka ichidagiga almashtiriladi — to'qnashuv xato bermaydi.
SELECT v.name AS v102_nomi, r.id, r.name, COALESCE(p.code, '(hammasi)') AS voronka, r.is_active
  FROM (VALUES ('Nomzod mos kelmadi'), ('Javob bermadi / bog''lanib bo''lmadi'), ('Boshqa ish topdi'),
               ('Maosh/shart to''g''ri kelmadi'), ('Boshqa')) AS v (name)
  JOIN lead_reject_reasons r ON lower(btrim(r.name)) = lower(v.name)
  LEFT JOIN lead_pipelines p ON p.id = r.pipeline_id;

-- 4. Indekslar holati
SELECT relname AS indeks FROM pg_class
 WHERE relname IN ('ux_lead_reject_reasons_name', 'ux_lead_reject_reasons_pipeline_name');

-- 5. (4-savol diagnozi) HR bosqichlari va avtomatik "Yangi lid: bog'lanish" vazifasi. Vazifa faqat lid tushgan
--    BOSHLANG'ICH bosqich requires_task = TRUE bo'lsa yaratiladi (TaskService.createInitialTaskIfRequired).
SELECT s.sort_order, s.code, s.name_uz, s.kind, s.category, s.is_active, s.requires_task
  FROM lead_stages s
  JOIN lead_pipelines p ON p.id = s.pipeline_id AND p.code = 'HR'
 ORDER BY s.sort_order;

-- 6. HR lidlarining avtomatik vazifalari amalda (oxirgi 60 kun): mas'ul kim (sotuvchiga tushyaptimi).
SELECT u.id AS user_id, u.first_name || ' ' || u.last_name AS masul, u.role, t.status, count(*) AS vazifalar
  FROM tasks t
  JOIN leads l ON l.id = t.lead_id
  JOIN lead_stages s ON s.code = l.status
  JOIN lead_pipelines p ON p.id = s.pipeline_id AND p.code = 'HR'
  JOIN users u ON u.id = t.assigned_to
 WHERE t.auto_created = TRUE
   AND t.title = 'Yangi lid: bog''lanish'
   AND t.created_at >= LOCALTIMESTAMP - INTERVAL '60 days'
 GROUP BY u.id, u.first_name, u.last_name, u.role, t.status
 ORDER BY count(*) DESC;

ROLLBACK;
