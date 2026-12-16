SET default_transaction_read_only = on;
-- Muzlatilgan qarzdorlar (xodimlar shikoyati 2026-12-17, A holati) — FAQAT O'QIYDI.
--   PGOPTIONS='-c default_transaction_read_only=on' psql "$PROD_RO_URL" -X -v ON_ERROR_STOP=1 \
--     -f docs/ops/frozen-debtors-diag.sql
-- Hech narsa yozmaydi. Matn ASCII.
--
-- Qoida (kod, DebtorService.inScope / scopeSpec):
--   qarzdor yozilma  = balance < 0 AND debt_since <= bugun - grace   (app.billing.grace-days, standart 0)
--   default doira    = ochiq (is_active OR frozen_from IS NOT NULL), o'quvchi ACTIVE/FROZEN,
--                      MUZLATILGAN EMAS (frozen_from IS NULL va eski v1 muzlatish: nofaol + exit_reason = 'FROZEN')
--   includeFrozen    = muzlatilganlar ham
--   qarzdor o'quvchi = doiradagi kamida bitta yozilmasi qarzdor; qarz = doiradagi qarzli yozilmalar yig'indisi.
-- Bugun — Asia/Tashkent bo'yicha (billing soati). grace boshqa bo'lsa — pastdagi "0" ni o'zgartiring.


-- 1. Hozir qarzdor bo'lgan MUZLATILGAN yozilmalar (ism, guruh, qarz, muzlatilgan sana) — default ro'yxatda endi yo'q.
WITH p AS (SELECT (now() AT TIME ZONE 'Asia/Tashkent')::date AS today, 0 AS grace)
SELECT s.id                                        AS student_id,
       s.admission_number                          AS raqami,
       s.last_name || ' ' || s.first_name          AS ismi,
       s.phone                                     AS telefon,
       s.status                                    AS oquvchi_holati,
       g.group_name                                AS guruh,
       sg.id                                       AS student_group_id,
       -sg.balance                                 AS qarz,
       sg.debt_since                               AS qarz_boshlangan,
       p.today - sg.debt_since                     AS kun,
       COALESCE(sg.frozen_from, sg.exit_date, sg.leave_date) AS muzlatilgan_sana,
       CASE WHEN sg.frozen_from IS NULL THEN 'ESKI_V1' ELSE '' END AS izoh
  FROM student_groups sg
  JOIN students s ON s.id = sg.student_id
  JOIN groups g   ON g.id = sg.group_id
  CROSS JOIN p
 WHERE sg.balance < 0
   AND sg.debt_since IS NOT NULL
   AND sg.debt_since <= p.today - p.grace
   AND (sg.frozen_from IS NOT NULL
        OR (COALESCE(sg.is_active, false) = false AND sg.exit_reason = 'FROZEN'))
 ORDER BY sg.debt_since, s.id;


-- 2. Qarzdorlar soni va qarz: muzlatilganlar BILAN (eski xulq) va muzlatilganlarsiz (yangi default).
--    yangi_default = /api/payments/debtors, /debtors/summary, dashboard, analitika soni.
--    faqat_muzlatilgan_sababli = eski ro'yxatda bor edi, yangisida yo'q (boshqa qarzdor faol guruhi yo'q).
WITH p AS (SELECT (now() AT TIME ZONE 'Asia/Tashkent')::date AS today, 0 AS grace),
sgs AS (
    SELECT sg.student_id,
           -sg.balance AS debt,
           (sg.debt_since <= p.today - p.grace) AS overdue,
           (sg.frozen_from IS NOT NULL
            OR (COALESCE(sg.is_active, false) = false AND sg.exit_reason = 'FROZEN')) AS frozen
      FROM student_groups sg
      JOIN students s ON s.id = sg.student_id
      CROSS JOIN p
     WHERE sg.balance < 0
       AND sg.debt_since IS NOT NULL
       AND (sg.is_active = true OR sg.frozen_from IS NOT NULL)          -- ochiq (scope=ACTIVE)
       AND s.status IN ('ACTIVE', 'FROZEN')
),
per_student AS (
    SELECT student_id,
           bool_or(overdue)                       AS debtor_with_frozen,
           bool_or(overdue AND NOT frozen)        AS debtor_without_frozen,
           sum(debt)                              AS debt_with_frozen,
           sum(debt) FILTER (WHERE NOT frozen)    AS debt_without_frozen
      FROM sgs
     GROUP BY student_id
)
SELECT count(*) FILTER (WHERE debtor_with_frozen)                               AS qarzdorlar_frozen_bilan,
       count(*) FILTER (WHERE debtor_without_frozen)                            AS qarzdorlar_frozensiz_yangi_default,
       count(*) FILTER (WHERE debtor_with_frozen AND NOT debtor_without_frozen) AS faqat_muzlatilgan_sababli,
       COALESCE(sum(debt_with_frozen) FILTER (WHERE debtor_with_frozen), 0)              AS qarz_frozen_bilan,
       COALESCE(sum(debt_without_frozen) FILTER (WHERE debtor_without_frozen), 0)        AS qarz_frozensiz
  FROM per_student;
