-- Muzlatilgan o'quvchilarda "Muddati o'tgan" (OVERDUE) — diagnoz (2026-12-13).
--
-- FAQAT O'QIYDI: SELECT lar, hech narsa yozmaydi. O'zgaruvchi / placeholder yo'q — tayyor buyruq:
--   psql -X -f docs/ops/frozen-overdue-diag.sql
-- Matn ASCII. Natijani buyurtmachiga ko'rsatishdan oldin 3-so'rovni ko'ring: u bo'sh bo'lsa,
-- muzlatilganlardagi barcha OVERDUE — muzlatishdan OLDINGI haqiqiy qarz.
--
-- Qoida (kod): holat SG bo'yicha BillingStatusService.displayStatus (billing/BillingStatusService.java:185) —
-- qarz (balance < 0, debt_since <= bugun) har doim ustun, FROZEN faqat qarz yo'q bo'lsa.
-- O'quvchi holati BillingSnapshotService.refreshStudent (billing/BillingSnapshotService.java:141) — BIRORTA SG si
-- OVERDUE bo'lsa (yopilgan yoki boshqa guruhdagisi ham) — OVERDUE.
-- Muzlatilgan SG ga yangi davr yozilmaydi (AccrualCalculator.isAccruable: frozen_from IS NOT NULL -> false), muzlatish
-- esa frozen_from dan keyingi qismni PERIOD_REFUND bilan qaytaradi (EnrollmentLifecycleService.freeze).
-- Demak qolgan qarz = muzlatishdan oldingi o'qilgan kunlar / darslar uchun to'lanmagan summa.


-- 1. Hozir muzlatilgan yozilmasi bor va to'lov holati OVERDUE bo'lgan o'quvchilar (umumiy ko'rinish).
SELECT s.id                                      AS student_id,
       s.admission_number                        AS raqami,
       s.last_name || ' ' || s.first_name        AS ismi,
       s.status                                  AS oquvchi_holati,
       s.payment_status                          AS tolov_holati,
       s.balance                                 AS balans,
       s.debt                                    AS qarz,
       string_agg(g.group_name || ' (muzlatilgan ' || sg.frozen_from || ')', '; ' ORDER BY sg.frozen_from)
                                                 AS muzlatilgan_guruhlar
FROM students s
JOIN student_groups sg ON sg.student_id = s.id AND sg.frozen_from IS NOT NULL
JOIN groups g          ON g.id = sg.group_id
WHERE s.payment_status = 'OVERDUE'
GROUP BY s.id, s.admission_number, s.last_name, s.first_name, s.status, s.payment_status, s.balance, s.debt
ORDER BY s.debt DESC NULLS LAST, s.id;


-- 2. Shu o'quvchilarning QARZLI yozilmalari: qarz qaysi guruhda va qachondan (debt_since) — muzlatishga nisbatan.
--    qarz_joyi: MUZLATILGAN_SG_OLDIN   — muzlatilgan guruh, qarz frozen_from dan oldin boshlangan (haqiqiy qarz)
--               MUZLATILGAN_SG_KEYIN   — muzlatilgan guruh, qarz frozen_from da yoki keyin boshlangan (TEKSHIRISH KERAK)
--               BOSHQA_FAOL_GURUH      — o'quvchining boshqa (muzlatilmagan, faol) guruhidagi qarz
--               YOPILGAN_GURUH         — chiqib ketilgan guruhdan qolgan qarz
SELECT s.id                                      AS student_id,
       s.admission_number                        AS raqami,
       s.last_name || ' ' || s.first_name        AS ismi,
       g.group_name                              AS guruh,
       sg.id                                     AS student_group_id,
       sg.payment_type                           AS tolov_turi,
       sg.frozen_from,
       sg.leave_date,
       sg.payment_status                         AS sg_holati,
       sg.balance                                AS sg_balans,
       sg.debt_since,
       CASE
           WHEN sg.frozen_from IS NOT NULL AND sg.debt_since <  sg.frozen_from THEN 'MUZLATILGAN_SG_OLDIN'
           WHEN sg.frozen_from IS NOT NULL                                      THEN 'MUZLATILGAN_SG_KEYIN'
           WHEN sg.is_active                                                    THEN 'BOSHQA_FAOL_GURUH'
           ELSE 'YOPILGAN_GURUH'
       END                                       AS qarz_joyi
FROM students s
JOIN student_groups sg ON sg.student_id = s.id AND sg.balance < 0
JOIN groups g          ON g.id = sg.group_id
WHERE s.payment_status = 'OVERDUE'
  AND EXISTS (SELECT 1 FROM student_groups f WHERE f.student_id = s.id AND f.frozen_from IS NOT NULL)
ORDER BY s.id, sg.debt_since;


-- 3. XATO BELGISI: muzlatilgan SG da frozen_from dan KEYIN boshlangan, qaytarilmagan (to'lanmagan) davrlar.
--    Bo'sh bo'lishi kerak. Qator bo'lsa — muzlatilgandan keyingi davr qarz sifatida qolgan.
SELECT s.id                                      AS student_id,
       s.admission_number                        AS raqami,
       s.last_name || ' ' || s.first_name        AS ismi,
       g.group_name                              AS guruh,
       sg.frozen_from,
       bp.id                                     AS period_id,
       bp.period_start                           AS davr_boshi,
       bp.period_end                             AS davr_oxiri,
       bp.status                                 AS davr_holati,
       bp.amount                                 AS summa,
       COALESCE(bp.refunded_amount, 0)           AS qaytarilgan,
       bp.amount - COALESCE(bp.refunded_amount, 0) AS qolgan,
       bp.paid_on                                AS tolangan_sana,
       bp.migration_run_id
FROM student_groups sg
JOIN students s        ON s.id = sg.student_id
JOIN groups g          ON g.id = sg.group_id
JOIN billing_periods bp ON bp.student_group_id = sg.id
WHERE sg.frozen_from IS NOT NULL
  AND bp.period_start >= sg.frozen_from
  AND bp.status IN ('CHARGED', 'PARTIALLY_REFUNDED')
  AND bp.amount - COALESCE(bp.refunded_amount, 0) > 0
ORDER BY s.id, bp.period_start;


-- 4. OVERDUE muzlatilganlarning to'lanmagan davrlari (boshi, oxiri, summa) — muzlatishdan oldinmi / keyinmi.
--    paid_on NULL — davr to'liq yopilmagan (PeriodCoverageService, FIFO bo'yicha). Kesishgan davr: muzlatish
--    kunigacha bo'lgan qismi qarz, qolgani qaytarilgan (qaytarilgan ustuni).
SELECT s.id                                      AS student_id,
       s.admission_number                        AS raqami,
       s.last_name || ' ' || s.first_name        AS ismi,
       g.group_name                              AS guruh,
       sg.frozen_from,
       bp.period_start                           AS davr_boshi,
       bp.period_end                             AS davr_oxiri,
       bp.amount                                 AS summa,
       COALESCE(bp.refunded_amount, 0)           AS qaytarilgan,
       bp.amount - COALESCE(bp.refunded_amount, 0) AS qolgan,
       CASE
           WHEN bp.period_end   <  sg.frozen_from THEN 'OLDIN'
           WHEN bp.period_start >= sg.frozen_from THEN 'KEYIN'
           ELSE 'KESISHADI'
       END                                       AS muzlatishga_nisbatan,
       sg.balance                                AS sg_balans,
       s.balance                                 AS oquvchi_balans
FROM students s
JOIN student_groups sg  ON sg.student_id = s.id AND sg.frozen_from IS NOT NULL
JOIN groups g           ON g.id = sg.group_id
JOIN billing_periods bp ON bp.student_group_id = sg.id
WHERE s.payment_status = 'OVERDUE'
  AND bp.paid_on IS NULL
  AND bp.status IN ('CHARGED', 'PARTIALLY_REFUNDED')
  AND bp.amount - COALESCE(bp.refunded_amount, 0) > 0
ORDER BY s.id, bp.period_start;


-- 5. Muzlatilgan SG ledgeridagi frozen_from dan keyingi QARZ yozuvlari (charge / jarima / dars), qaytarilmaganlari.
--    PER_LESSON guruhlar va qo'lda yozuvlar uchun. Bo'sh bo'lishi kutiladi.
SELECT s.id                                      AS student_id,
       s.last_name || ' ' || s.first_name        AS ismi,
       g.group_name                              AS guruh,
       sg.frozen_from,
       t.id                                      AS tx_id,
       t.type,
       t.amount,
       t.effective_date,
       t.note
FROM student_groups sg
JOIN students s             ON s.id = sg.student_id
JOIN groups g               ON g.id = sg.group_id
JOIN balance_transactions t ON t.student_group_id = sg.id
WHERE sg.frozen_from IS NOT NULL
  AND t.amount < 0
  AND t.effective_date >= sg.frozen_from
  AND COALESCE((SELECT SUM(r.amount) FROM balance_transactions r WHERE r.related_tx_id = t.id), 0) + t.amount < 0
ORDER BY s.id, t.effective_date;
