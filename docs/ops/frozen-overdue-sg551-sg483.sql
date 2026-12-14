-- Muzlatilgan, lekin qarzi to'liq oy summasida qolgan ikki yozilma — chuqur diagnoz (2026-12-14).
--   SG 551 — 0-000267 Xudoyberdiyeva Shahzoda: frozen_from 12.12.2026, debt_since 05.12.2026, qarz 700 000
--   SG 483 — 0-000203 To'laganova Iroda:       frozen_from 01.12.2026, debt_since 15.11.2026, qarz 400 000
--
-- FAQAT O'QIYDI: bitta READ ONLY tranzaksiya, oxirida ROLLBACK. Placeholder yo'q — tayyor buyruq:
--   psql -X -f docs/ops/frozen-overdue-sg551-sg483.sql
-- Faqat V52+ ustunlari ishlatiladi (V99 audit ustunlari shart emas).
--
-- Nimaga qarash kerak (EnrollmentLifecycleService.freeze/planFreeze):
--   * MONTHLY da muzlatish faqat status = CHARGED, charge_tx_id bor, amount > 0 bo'lgan va period_end >= frozen_from
--     davrlarni qaytaradi (kesishganini — kunlar bo'yicha proporsional). Boshqa davr / boshqa qarz yozuvi qaytarilmaydi.
--   * PER_LESSON da muzlatish hech narsa yozmaydi; billing_periods ham bo'lmaydi.
--   * frozen-overdue-diag.sql 4-so'rovi faqat paid_on IS NULL, status IN (CHARGED, PARTIALLY_REFUNDED),
--     amount - refunded_amount > 0 bo'lgan DAVRLARni ko'radi. Qarz davr bo'lmagan yozuvdan bo'lsa — u yerda chiqmaydi.

BEGIN TRANSACTION READ ONLY;


-- 0. Yozilma pasporti: to'lov turi, langar, muzlatish maydonlari, ledger yig'indisi va saqlangan balans.
SELECT sg.id                                       AS sg_id,
       s.id                                        AS student_id,
       s.admission_number                          AS raqami,
       s.last_name || ' ' || s.first_name          AS ismi,
       g.id                                        AS group_id,
       g.group_name                                AS guruh,
       g.status                                    AS guruh_holati,
       sg.payment_type,
       sg.study_format,
       sg.is_trial,
       sg.join_date,
       sg.payment_start_date                       AS langar,
       sg.is_active,
       sg.frozen_from,
       sg.exit_date,
       sg.leave_date,
       sg.exit_reason,
       sg.exit_reason_code,
       sg.exit_notes,
       sg.billing_hold,
       sg.discount_percentage,
       sg.monthly_price_override,
       sg.lesson_price,
       sg.planned_end_date,
       sg.payment_status                           AS sg_holati,
       sg.balance                                  AS sg_balans_saqlangan,
       (SELECT COALESCE(SUM(t.amount), 0) FROM balance_transactions t WHERE t.student_group_id = sg.id)
                                                   AS sg_balans_ledger,
       sg.debt_since,
       (SELECT COUNT(*) FROM billing_periods bp WHERE bp.student_group_id = sg.id)
                                                   AS davrlar_soni,
       s.status                                    AS oquvchi_holati,
       s.payment_status                            AS oquvchi_tolov_holati,
       s.balance                                   AS oquvchi_balans,
       s.debt                                      AS oquvchi_qarz,
       sg.created_at,
       sg.updated_at
FROM student_groups sg
JOIN students s ON s.id = sg.student_id
JOIN groups g   ON g.id = sg.group_id
WHERE sg.id IN (551, 483)
ORDER BY sg.id;


-- 1. Barcha billing davrlari. q4_holati — nega diag 4-so'rovida chiqmagani;
--    muzlatish_nomzodi — freeze shu davrga PERIOD_REFUND yozishi kerak edimi; kutilgan_qaytarim — kodning formulasi.
SELECT bp.student_group_id                         AS sg_id,
       bp.id                                       AS period_id,
       bp.period_start                             AS davr_boshi,
       bp.period_end                               AS davr_oxiri,
       bp.fee,
       bp.discount_percentage,
       bp.amount                                   AS summa,
       bp.status                                   AS holat,
       COALESCE(bp.refunded_amount, 0)             AS qaytarilgan,
       bp.amount - COALESCE(bp.refunded_amount, 0) AS qolgan,
       bp.charge_tx_id,
       bp.paid_on,
       bp.paid_tx_id,
       bp.coverage_source,
       bp.migration_run_id,
       bp.manual_amount,
       bp.prorated_lessons,
       bp.lesson_price,
       bp.due_date,
       bp.grace_until,
       bp.created_at,
       CASE
           WHEN bp.period_end   <  sg.frozen_from THEN 'OLDIN'
           WHEN bp.period_start >= sg.frozen_from THEN 'KEYIN'
           ELSE 'KESISHADI'
       END                                         AS muzlatishga_nisbatan,
       CASE
           WHEN bp.paid_on IS NOT NULL                                  THEN 'YOQ: paid_on bor (FIFO yopilgan)'
           WHEN bp.status NOT IN ('CHARGED', 'PARTIALLY_REFUNDED')      THEN 'YOQ: holat ' || bp.status
           WHEN bp.amount - COALESCE(bp.refunded_amount, 0) <= 0        THEN 'YOQ: qolgan 0'
           ELSE 'HA'
       END                                         AS q4_holati,
       (bp.status = 'CHARGED' AND bp.charge_tx_id IS NOT NULL AND bp.amount > 0
           AND bp.period_end >= sg.frozen_from)    AS muzlatish_nomzodi,
       CASE
           WHEN bp.period_end < sg.frozen_from     THEN 0
           WHEN bp.period_start >= sg.frozen_from THEN bp.amount
           ELSE ROUND(bp.amount * ((bp.period_end - sg.frozen_from) + 1)
                      / ((bp.period_end - bp.period_start) + 1), 2)
       END                                         AS kutilgan_qaytarim
FROM billing_periods bp
JOIN student_groups sg ON sg.id = bp.student_group_id
WHERE bp.student_group_id IN (551, 483)
ORDER BY bp.student_group_id, bp.period_start, bp.id;


-- 2. Ledger (balance_transactions) — xronologik, yig'ma balans bilan. Qarz qaysi turdagi yozuvdan ekanini ko'rsatadi:
--    PERIOD_CHARGE (davr), LESSON_CHARGE (dars), TRANSFER_IN/OUT (boshqa guruhdan ko'chgan), MIGRATION / MANUAL_ADJUST
--    (migratsiya yoki qo'lda), REVERSAL (bekor qilingan to'lov), PENALTY, REFUND_PAYOUT. qaytarilgan_qism —
--    shu yozuvga related_tx_id bilan bog'langan yozuvlar yig'indisi (PERIOD_REFUND, REVERSAL).
SELECT t.student_group_id                          AS sg_id,
       t.id                                        AS tx_id,
       t.effective_date                            AS sana,
       t.created_at                                AS yozilgan,
       t.type                                      AS tur,
       t.amount                                    AS summa,
       SUM(t.amount) OVER (PARTITION BY t.student_group_id
                           ORDER BY t.effective_date, t.created_at, t.id)
                                                   AS yigma_balans,
       t.balance_after,
       t.related_tx_id,
       t.billing_period_id,
       t.reference_id,
       t.migration_run_id,
       COALESCE((SELECT SUM(r.amount) FROM balance_transactions r WHERE r.related_tx_id = t.id), 0)
                                                   AS qaytarilgan_qism,
       CASE
           WHEN t.effective_date < sg.frozen_from THEN 'OLDIN'
           ELSE 'MUZLATISH KUNI / KEYIN'
       END                                         AS muzlatishga_nisbatan,
       u.username                                  AS kim,
       t.note                                      AS izoh
FROM balance_transactions t
JOIN student_groups sg ON sg.id = t.student_group_id
LEFT JOIN users u      ON u.id = t.created_by
WHERE t.student_group_id IN (551, 483)
ORDER BY t.student_group_id, t.effective_date, t.created_at, t.id;


-- 3. O'quvchining holat tarixi: muzlatish qachon, kim, qanday sabab bilan (freeze oqimi
--    "Muzlatildi: <guruh>" izohi va balance_snapshot yozadi; boshqa yo'l bilan muzlatilgan bo'lsa bu qator bo'lmaydi).
SELECT h.student_id,
       s.admission_number                          AS raqami,
       h.id                                        AS history_id,
       h.changed_at                                AS qachon,
       h.from_status                               AS oldingi,
       h.to_status                                 AS yangi,
       h.reason                                    AS sabab,
       h.notes                                     AS izoh,
       h.balance_snapshot                          AS balans_shu_paytda,
       u.username                                  AS kim,
       h.meta_json
FROM student_status_history h
JOIN students s  ON s.id = h.student_id
LEFT JOIN users u ON u.id = h.changed_by
WHERE h.student_id IN (SELECT student_id FROM student_groups WHERE id IN (551, 483))
ORDER BY h.student_id, h.changed_at, h.id;


-- 4. Audit: muzlatish va shu yozilma/o'quvchi bo'yicha boshqa amallar (kim, qachon, tafsilot — changes ichida
--    qaytarilgan summa va qatorlar). Muzlatish audit yozuvi "O'quvchi muzlatildi" (EnrollmentAudit.freeze).
SELECT a.created_at                                AS qachon,
       a.username                                  AS kim,
       a.user_role                                 AS rol,
       a.action,
       a.entity_type,
       a.entity_id,
       a.entity_label,
       a.summary,
       a.details_json
FROM audit_logs a
WHERE (a.entity_type = 'Student'
       AND a.entity_id IN (SELECT student_id FROM student_groups WHERE id IN (551, 483)))
   OR (a.entity_type = 'StudentGroup' AND a.entity_id IN (551, 483))
ORDER BY a.entity_id, a.created_at, a.id;


-- 5. O'quvchining BARCHA yozilmalari va ko'chirish bog'lanishlari: qarz boshqa guruhdan TRANSFER_IN bilan kelganmi.
SELECT sg.student_id,
       sg.id                                       AS sg_id,
       g.group_name                                AS guruh,
       sg.payment_type,
       sg.join_date,
       sg.payment_start_date                       AS langar,
       sg.is_active,
       sg.frozen_from,
       sg.leave_date,
       sg.exit_reason_code,
       sg.balance,
       sg.debt_since,
       sg.payment_status
FROM student_groups sg
JOIN groups g ON g.id = sg.group_id
WHERE sg.student_id IN (SELECT student_id FROM student_groups WHERE id IN (551, 483))
ORDER BY sg.student_id, sg.join_date, sg.id;

SELECT l.student_id,
       l.old_student_group_id,
       l.new_student_group_id,
       l.source,
       l.mode,
       l.continued_anchor,
       l.refunded_amount,
       l.moved_amount,
       l.created_at
FROM enrollment_transfer_links l
WHERE l.old_student_group_id IN (551, 483) OR l.new_student_group_id IN (551, 483)
ORDER BY l.created_at;


-- 6. To'lovlar (bekor qilinganlari ham) — shu o'quvchilarning shu guruhdagi.
SELECT p.student_id,
       p.id                                        AS payment_id,
       p.receipt_number,
       p.payment_date,
       p.amount,
       p.payment_method,
       p.status,
       p.period_from,
       p.period_to,
       p.discount_amount,
       p.balance_used,
       p.cancelled_at,
       p.cancel_reason,
       p.created_at
FROM payments p
WHERE p.student_group_id IN (551, 483)
   OR (p.student_id, p.group_id) IN (SELECT student_id, group_id FROM student_groups WHERE id IN (551, 483))
ORDER BY p.student_id, p.payment_date, p.id;


-- 7. Davomat (billable = PRESENT / ABSENT / LATE) muzlatishdan oldin / keyin — PER_LESSON qarzini va
--    "muzlatish sanasi oxirgi billable davomatdan oldin emas" qoidasini tekshirish uchun.
SELECT sg.id                                       AS sg_id,
       COUNT(*) FILTER (WHERE a.attendance_date <  sg.frozen_from
                          AND a.status IN ('PRESENT', 'ABSENT', 'LATE')) AS billable_oldin,
       COUNT(*) FILTER (WHERE a.attendance_date >= sg.frozen_from
                          AND a.status IN ('PRESENT', 'ABSENT', 'LATE')) AS billable_keyin,
       MIN(a.attendance_date)                      AS birinchi_dars,
       MAX(a.attendance_date) FILTER (WHERE a.status IN ('PRESENT', 'ABSENT', 'LATE')) AS oxirgi_billable
FROM student_groups sg
LEFT JOIN attendance a ON a.student_id = sg.student_id AND a.group_id = sg.group_id
WHERE sg.id IN (551, 483)
GROUP BY sg.id, sg.frozen_from
ORDER BY sg.id;

ROLLBACK;
