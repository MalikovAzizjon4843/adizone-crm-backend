-- =====================================================================================================
-- V101 oldidan prod diagnostikasi — FAQAT O'QIYDI (SELECT). Voronkalar (Sotuv / Vakansiya) va UTM.
--
--   PGCLIENTENCODING=UTF8 psql -X -v ON_ERROR_STOP=1 -f docs/ops/lead-pipelines-diag.sql
--
-- Hech narsa yozmaydi: tranzaksiya READ ONLY. V101 dan KEYIN ham ishlaydi (pipeline_id bo'lsa — ko'rsatadi).
-- =====================================================================================================
BEGIN TRANSACTION READ ONLY;

-- 1) Bosqichlar (V95 toifalari bilan) va ulardagi lidlar soni --------------------------------------------
SELECT s.sort_order, s.code, s.name_uz, s.kind, s.category, s.is_active,
       COUNT(l.id)                                         AS leads,
       COUNT(l.id) FILTER (WHERE l.created_at >= now() - interval '30 days') AS leads_30d
FROM lead_stages s
LEFT JOIN leads l ON l.status = s.code
GROUP BY s.id, s.sort_order, s.code, s.name_uz, s.kind, s.category, s.is_active
ORDER BY s.sort_order, s.id;

-- 2) Bosqichi lead_stages da YO'Q lidlar (eski / o'chirilgan kodlar) — V101 dan keyin default (Sotuv) voronkada
SELECT l.status, COUNT(*) AS leads
FROM leads l
WHERE NOT EXISTS (SELECT 1 FROM lead_stages s WHERE s.code = l.status)
GROUP BY l.status
ORDER BY leads DESC;

-- 3) V101 HR ga ko'chiradigan bosqichlar: VAKANSIYA / SUHBAT (va VAKANS% / SUHBAT% o'xshashlari), OPEN
SELECT s.code, s.name_uz, s.kind, s.category, s.is_active, COUNT(l.id) AS leads,
       MIN(l.created_at) AS first_lead, MAX(l.created_at) AS last_lead
FROM lead_stages s
LEFT JOIN leads l ON l.status = s.code
WHERE s.kind = 'OPEN'
  AND (s.code IN ('VAKANSIYA', 'SUHBAT') OR s.code LIKE 'VAKANS%' OR s.code LIKE 'SUHBAT%')
GROUP BY s.code, s.name_uz, s.kind, s.category, s.is_active
ORDER BY s.code;

-- 3a) Ulardagi lidlarning mas'ullari (SALES_MANAGER bo'lsa — V101 dan keyin standart ko'rinmaydi, visible_roles!)
SELECT l.status, u.role, COALESCE(u.username, '(biriktirilmagan)') AS operator, COUNT(*) AS leads
FROM leads l
LEFT JOIN users u ON u.id = l.assigned_user_id
WHERE l.status IN ('VAKANSIYA', 'SUHBAT') OR l.status LIKE 'VAKANS%' OR l.status LIKE 'SUHBAT%'
GROUP BY l.status, u.role, u.username
ORDER BY l.status, leads DESC;

-- 3b) Ular sotuv hisobotlarida hozir qancha og'irlik qiladi (joriy oy, yaratilgan)
SELECT COUNT(*) FILTER (WHERE l.status IN ('VAKANSIYA', 'SUHBAT') OR l.status LIKE 'VAKANS%'
                              OR l.status LIKE 'SUHBAT%')               AS hr_leads_this_month,
       COUNT(*)                                                         AS all_leads_this_month
FROM leads l
WHERE l.created_at >= date_trunc('month', now());

-- 4) Meta formalari: V101 qaysilarini HR voronkasiga bog'laydi --------------------------------------------
--    qoidasi: lead_type = 'HR' YOKI nomida vakans / ваканс YOKI lidlarining meta_campaign_name da vakans
SELECT f.form_id, f.name, f.lead_type, f.active, f.default_stage_code,
       COUNT(l.id)                                                       AS leads,
       COUNT(l.id) FILTER (WHERE l.status IN ('VAKANSIYA', 'SUHBAT'))    AS leads_in_hr_stages,
       string_agg(DISTINCT l.meta_campaign_name, ' | ')                  AS campaigns,
       CASE WHEN f.lead_type = 'HR' THEN 'lead_type=HR'
            WHEN lower(f.name) LIKE '%vakans%' OR lower(f.name) LIKE '%ваканс%' THEN 'forma nomi'
            WHEN bool_or(lower(l.meta_campaign_name) LIKE '%vakans%'
                         OR lower(l.meta_campaign_name) LIKE '%ваканс%') THEN 'kampaniya nomi'
            ELSE NULL END                                                AS goes_to_hr_by
FROM meta_lead_forms f
LEFT JOIN leads l ON l.meta_form_id = f.form_id
GROUP BY f.id, f.form_id, f.name, f.lead_type, f.active, f.default_stage_code
ORDER BY goes_to_hr_by NULLS LAST, leads DESC;

-- 4a) "MA | vakansiya operator…" kampaniyasi: formalar va lidlar qaysi bosqichda
SELECT l.meta_campaign_name, l.meta_form_id, l.status, COUNT(*) AS leads,
       MIN(l.created_at) AS first_lead, MAX(l.created_at) AS last_lead
FROM leads l
WHERE lower(l.meta_campaign_name) LIKE '%vakans%' OR lower(l.meta_campaign_name) LIKE '%ваканс%'
GROUP BY l.meta_campaign_name, l.meta_form_id, l.status
ORDER BY l.meta_campaign_name, leads DESC;

-- 5) Vakansiya formasi lidlari hali SOTUV bosqichlarida (V101 ularni KO'CHIRMAYDI — qo'lda, quyida 7-band)
SELECT l.id, l.full_name, l.status, l.created_at, l.meta_form_id, l.meta_campaign_name
FROM leads l
WHERE (lower(l.meta_campaign_name) LIKE '%vakans%' OR lower(l.meta_campaign_name) LIKE '%ваканс%')
  AND l.status NOT IN ('VAKANSIYA', 'SUHBAT')
  AND l.status NOT LIKE 'VAKANS%' AND l.status NOT LIKE 'SUHBAT%'
  AND COALESCE(l.converted, FALSE) = FALSE
ORDER BY l.created_at DESC
LIMIT 200;

-- 6) Sayt lidlari va UTM (V101 dan keyin ma'noli): manba bo'yicha, Meta bo'lmaganlar
SELECT COALESCE(l.source, '(null)') AS source, COUNT(*) AS leads,
       COUNT(*) FILTER (WHERE l.meta_leadgen_id IS NOT NULL) AS meta_leads,
       COUNT(*) FILTER (WHERE l.created_at >= now() - interval '30 days') AS leads_30d
FROM leads l
GROUP BY l.source
ORDER BY leads DESC;

-- 6a) V101 dan keyin: UTM to'ldirilganlik (ustun bo'lmasa — xato beradi, V101 dan oldin o'tkazib yuboring)
-- SELECT COUNT(*) FILTER (WHERE utm_source IS NOT NULL) AS with_utm, COUNT(*) AS website_leads
-- FROM leads WHERE upper(source) = 'WEBSITE' AND meta_leadgen_id IS NULL AND created_at >= now() - interval '30 days';

-- 6b) V101 dan keyin: voronkalar va bosqichlar
-- SELECT p.code, p.is_default, p.counts_in_sales, p.visible_roles, s.code AS stage, s.kind, s.category,
--        (SELECT COUNT(*) FROM leads l WHERE l.status = s.code) AS leads
-- FROM lead_pipelines p JOIN lead_stages s ON s.pipeline_id = p.id ORDER BY p.sort_order, s.sort_order;

ROLLBACK;

-- =====================================================================================================
-- 7) IXTIYORIY TUZATISH (V101 DAN KEYIN, QO'LDA, faqat 5-band ro'yxatini ko'rib chiqib) — vakansiya kampaniyasi
--    lidlarini HR voronkasining birinchi bosqichiga ko'chirish. Tarix (lead_status_history) yozilmaydi — kerak bo'lsa
--    UI dagi bulk-status ({@code POST /api/leads/bulk-status}) afzal: u tarix, audit va vazifalarni ham yuritadi.
--
-- BEGIN;
-- UPDATE leads l SET status = 'VAKANSIYA', updated_at = now()
-- WHERE (lower(l.meta_campaign_name) LIKE '%vakans%' OR lower(l.meta_campaign_name) LIKE '%ваканс%')
--   AND l.status IN (SELECT s.code FROM lead_stages s JOIN lead_pipelines p ON p.id = s.pipeline_id
--                    WHERE p.code = 'SALES' AND s.kind = 'OPEN')
--   AND COALESCE(l.converted, FALSE) = FALSE;
-- -- tekshiring, keyin: COMMIT;  (yoki ROLLBACK;)
-- =====================================================================================================
