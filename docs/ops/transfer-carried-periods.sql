-- ═══════════════════════════════════════════════════════════════════════════════════════════════
-- Guruhga ko'chirishda yangi yozilmaga o'tmagan joriy davr — ta'sirlangan yozilmalar (FAQAT O'QIYDI).
--
-- Xato (prod 2026-12-14, docs/ops/frozen-overdue-sg551-sg483.sql): transfer (POST /api/students/{id}/transfer-group)
-- yangi yozilma langarini eski davr oxiridan keyin qo'yadi (continuedAnchor), qarz/ortiqchani TRANSFER_OUT/IN bilan
-- o'tkazadi, lekin joriy davr eski yozilmada qoladi — yangi yozilmada billing_periods yo'q. Muzlatish (planFreeze)
-- faqat yozilmaning o'z davrlarini qaytaradi → qaytarim 0 (SG 551: 700 000 × 24/31 ≈ 541 935 kutilgan; SG 483:
-- 400 000 × 14/30 ≈ 186 667). O'qishni tugatish va langar cheklovi ham shu davrni ko'rmaydi.
--
-- Java'dagi ko'rinishi (AYNAN shu qoidalar): GET /api/admin/repair/transfer-carried-periods (TransferCarryRepairService,
-- dryRun hisobot). Ta'mir: POST /api/admin/repair/transfer-carried-periods?dryRun=false (V100 dan keyin).
--
-- Qirra (eski S → yangi T, ko'chirish kuni D = COALESCE(S.exit_date, S.leave_date)); S — "Boshqa guruhga o'tdi"
-- (exit_reason_code TRANSFERRED; kodsiz eski yozuvda exit_reason TRANSFERRED) bilan yopilgan, muzlatilmagan:
--   LEDGER    — T dagi TRANSFER_IN.related_tx_id → S dagi TRANSFER_OUT;
--   LINK      — enrollment_transfer_links (source ≠ FROZEN_READD), ledger juftligi yo'q bo'lsa;
--   SIGNATURE — ledger izi yo'q (balans 0 bo'lgan): T — o'sha o'quvchi, T.id > S.id, |T.join_date − D| ≤ 7,
--               T.payment_start_date = (S ning D ni qamragan davri oxiri) + 1.
-- Bir nechta qirra bo'lsa — eng kech D. Manba davr: S ning D ni qamragan, CHARGED / PARTIALLY_REFUNDED,
-- amount − refunded_amount > 0 davri; S da bo'lmasa — S ga kiruvchi qirra bo'yicha oldingisida (A → B → C, ≤ 5 qadam).
-- Nomzod T: o'zi TRANSFERRED bilan yopilmagan (oraliq emas), PER_LESSON / sinov emas, T da manba davr boshi bilan
-- davr yo'q (bo'lsa — allaqachon tiklangan). Izoh ustuni: OWN_PERIOD_OVERLAP — T ning o'z (qaytarilmagan) davri
-- [D, manba davr oxiri] bilan kesishadi (qo'lda ko'rib chiqish; ta'mir tegmaydi), BILLING_HOLD — ta'mir o'tkazib yuboradi.
--
-- Kutilgan qaytarim (faqat muzlatilgan T, frozen_from bo'yicha, oddiy muzlatish formulasi; Money.uzs — butun so'm, HALF_UP):
--   davr oxiri < frozen_from → 0; davr boshi ≥ frozen_from → qolgan; aks holda
--   min(round(amount × (oxiri − frozen_from + 1) / (oxiri − boshi + 1)), qolgan).
-- Faol / chiqarilgan T ga qaytarim yo'q (chiqishda joriy davr qaytarilmaydi, §13 #3). Tugash sanasi (guruh end_date yoki
-- planned_end_date) davr ichida bo'lsa — ta'mir oxirgi davrni darslar bo'yicha qayta hisoblaydi (SQL da "RECALC" belgisi,
-- summasini Java dryRun ko'rsatadi).
--
-- Faqat V52+ ustunlari (V100 ustunlari shart emas — ta'mirdan oldin ham, keyin ham ishlaydi). Placeholder yo'q:
--   psql -X -f docs/ops/transfer-carried-periods.sql
-- ═══════════════════════════════════════════════════════════════════════════════════════════════

BEGIN TRANSACTION READ ONLY;

-- Bitta so'rov: har qator — ta'sirlangan yozilma; oxirgi ustunlar — holat × izoh bo'yicha jami.
-- Prod ssenariylari SG 551 va SG 483 shu ro'yxatda (kutilgan qaytarim 541 935 va 186 667).
WITH RECURSIVE
src_exit AS (
    SELECT sg.id, sg.student_id, COALESCE(sg.exit_date, sg.leave_date) AS exit_day
    FROM student_groups sg
    WHERE sg.is_active = FALSE
      AND sg.frozen_from IS NULL
      AND (sg.exit_reason_code = 'TRANSFERRED'
           OR (sg.exit_reason_code IS NULL AND UPPER(TRIM(sg.exit_reason)) = 'TRANSFERRED'))
      AND NOT (sg.exit_reason IS NOT NULL AND UPPER(TRIM(sg.exit_reason)) = 'FROZEN')
),
ledger_edge AS (
    SELECT tin.student_group_id                         AS target_id,
           tout.student_group_id                        AS source_id,
           COALESCE(se.exit_day, tout.effective_date)   AS day,
           tin.id                                       AS in_tx_id,
           tin.amount                                   AS in_amount,
           tin.effective_date                           AS in_date,
           'LEDGER'::text                               AS kind
    FROM balance_transactions tin
    JOIN balance_transactions tout ON tout.id = tin.related_tx_id AND tout.type = 'TRANSFER_OUT'
    JOIN src_exit se               ON se.id = tout.student_group_id
    WHERE tin.type = 'TRANSFER_IN'
      AND tin.student_group_id <> tout.student_group_id
),
link_edge AS (
    SELECT l.new_student_group_id AS target_id, l.old_student_group_id AS source_id, se.exit_day AS day,
           NULL::bigint AS in_tx_id, NULL::numeric AS in_amount, NULL::date AS in_date, 'LINK'::text AS kind
    FROM enrollment_transfer_links l
    JOIN src_exit se ON se.id = l.old_student_group_id
    WHERE COALESCE(l.source, '') <> 'FROZEN_READD'
      AND se.exit_day IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM ledger_edge le
                      WHERE le.target_id = l.new_student_group_id AND le.source_id = l.old_student_group_id)
),
edge0 AS (
    SELECT * FROM ledger_edge
    UNION ALL
    SELECT * FROM link_edge
),
sig_edge AS (
    SELECT t.id AS target_id, se.id AS source_id, se.exit_day AS day, NULL::bigint AS in_tx_id,
           NULL::numeric AS in_amount, NULL::date AS in_date, 'SIGNATURE'::text AS kind
    FROM src_exit se
    JOIN student_groups t ON t.student_id = se.student_id AND t.id > se.id
                          AND t.join_date IS NOT NULL AND ABS(t.join_date - se.exit_day) <= 7
    WHERE se.exit_day IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM edge0 e WHERE e.target_id = t.id)
      AND t.payment_start_date = (
          SELECT bp.period_end + 1 FROM billing_periods bp
          WHERE bp.student_group_id = se.id AND bp.period_start <= se.exit_day AND bp.period_end >= se.exit_day
            AND bp.status IN ('CHARGED', 'PARTIALLY_REFUNDED')
            AND bp.amount - COALESCE(bp.refunded_amount, 0) > 0
          ORDER BY bp.period_start DESC LIMIT 1)
),
edges AS (
    SELECT DISTINCT ON (target_id) *
    FROM (SELECT * FROM edge0 UNION ALL SELECT * FROM sig_edge) x
    ORDER BY target_id, day DESC
),
chain AS (
    SELECT e.target_id, e.source_id AS hop_id, e.day, 0 AS depth
    FROM edges e
    UNION ALL
    SELECT c.target_id, e.source_id, c.day, c.depth + 1
    FROM chain c
    JOIN edges e ON e.target_id = c.hop_id
    WHERE c.depth < 5
      AND e.source_id <> c.hop_id
      AND NOT EXISTS (SELECT 1 FROM billing_periods bp
                      WHERE bp.student_group_id = c.hop_id AND bp.period_start <= c.day AND bp.period_end >= c.day
                        AND bp.status IN ('CHARGED', 'PARTIALLY_REFUNDED')
                        AND bp.amount - COALESCE(bp.refunded_amount, 0) > 0)
),
resolved AS (
    SELECT DISTINCT ON (c.target_id)
           c.target_id, c.depth, bp.id AS period_id, bp.student_group_id AS period_sg_id,
           bp.period_start, bp.period_end, bp.amount, COALESCE(bp.refunded_amount, 0) AS refunded
    FROM chain c
    JOIN billing_periods bp ON bp.student_group_id = c.hop_id AND bp.period_start <= c.day AND bp.period_end >= c.day
                           AND bp.status IN ('CHARGED', 'PARTIALLY_REFUNDED')
                           AND bp.amount - COALESCE(bp.refunded_amount, 0) > 0
    ORDER BY c.target_id, c.depth, bp.period_start DESC
),
affected AS (
SELECT t.id                                                AS sg_id,
       s.id                                                AS student_id,
       s.admission_number                                  AS raqami,
       s.last_name || ' ' || s.first_name                  AS ismi,
       g.group_name                                        AS guruh,
       CASE WHEN t.frozen_from IS NOT NULL
                 OR (t.is_active = FALSE AND UPPER(TRIM(COALESCE(t.exit_reason, ''))) = 'FROZEN') THEN 'FROZEN'
            WHEN t.is_active THEN 'ACTIVE' ELSE 'CLOSED' END AS holat,
       t.exit_reason_code,
       t.join_date,
       t.payment_start_date                                AS langar,
       t.frozen_from,
       t.leave_date,
       t.planned_end_date,
       g.end_date                                          AS guruh_tugashi,
       e.kind                                              AS qirra,
       e.source_id                                         AS manba_sg,
       gs.group_name                                       AS manba_guruh,
       e.day                                               AS kochirish_kuni,
       e.in_tx_id                                          AS transfer_in_id,
       e.in_amount                                         AS transfer_in_summa,
       e.in_date                                           AS transfer_in_sana,
       r.period_id                                         AS manba_davr_id,
       r.period_sg_id                                      AS manba_davr_sg,
       r.period_start                                      AS davr_boshi,
       r.period_end                                        AS davr_oxiri,
       r.amount                                            AS davr_summa,
       r.refunded                                          AS qaytarilgan,
       r.depth                                             AS zanjir,
       CASE
           WHEN t.frozen_from IS NULL OR r.period_end < t.frozen_from THEN 0
           WHEN r.period_start >= t.frozen_from THEN r.amount - r.refunded
           ELSE LEAST(ROUND(r.amount * ((r.period_end - t.frozen_from) + 1)
                            / ((r.period_end - r.period_start) + 1), 0),
                      r.amount - r.refunded)
       END                                                 AS kutilgan_qaytarim,
       (SELECT COALESCE(SUM(x.amount), 0) FROM balance_transactions x WHERE x.student_group_id = t.id)
                                                           AS hozirgi_balans,
       CASE
           WHEN EXISTS (SELECT 1 FROM billing_periods o
                        WHERE o.student_group_id = t.id AND o.period_start <> r.period_start
                          AND o.status <> 'REFUNDED'
                          AND o.period_start <= r.period_end AND o.period_end >= e.day) THEN 'OWN_PERIOD_OVERLAP'
           WHEN t.billing_hold THEN 'BILLING_HOLD'
           WHEN t.frozen_from IS NULL
                AND LEAST(COALESCE(t.planned_end_date, DATE '9999-12-31'), COALESCE(g.end_date, DATE '9999-12-31'))
                    BETWEEN r.period_start AND r.period_end - 1 THEN 'RECALC'
           ELSE 'OK'
       END                                                 AS izoh
FROM edges e
JOIN resolved r       ON r.target_id = e.target_id
JOIN student_groups t ON t.id = e.target_id
JOIN students s       ON s.id = t.student_id
LEFT JOIN groups g    ON g.id = t.group_id
LEFT JOIN student_groups sgs ON sgs.id = e.source_id
LEFT JOIN groups gs   ON gs.id = sgs.group_id
WHERE t.id NOT IN (SELECT id FROM src_exit)                             -- oraliq (o'zi ham ko'chgan) emas
  AND COALESCE(t.payment_type, 'MONTHLY') <> 'PER_LESSON'
  AND COALESCE(t.is_trial, FALSE) = FALSE
  AND NOT EXISTS (SELECT 1 FROM billing_periods c                        -- allaqachon tiklangan
                  WHERE c.student_group_id = t.id AND c.period_start = r.period_start)
)
SELECT a.*,
       CASE WHEN a.izoh IN ('OWN_PERIOD_OVERLAP', 'BILLING_HOLD') THEN a.hozirgi_balans
            ELSE a.hozirgi_balans + a.kutilgan_qaytarim END              AS yangi_balans,
       COUNT(*)               OVER (PARTITION BY a.holat, a.izoh)          AS jami_soni,
       SUM(a.kutilgan_qaytarim) OVER (PARTITION BY a.holat, a.izoh)        AS jami_qaytarim
FROM affected a
ORDER BY a.holat, a.kutilgan_qaytarim DESC, a.sg_id;

ROLLBACK;
