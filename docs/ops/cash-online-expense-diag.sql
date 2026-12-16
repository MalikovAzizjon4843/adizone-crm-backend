SET default_transaction_read_only = on;
-- =====================================================================================================
-- "Direktor kassasi" - Online chelak va 14.12.2026 dagi chiqimlar diagnostikasi. FAQAT O'QIYDI (SELECT).
--
--   PGCLIENTENCODING=UTF8 psql -X -v ON_ERROR_STOP=1 -f docs/ops/cash-online-expense-diag.sql
--
-- Hodisa: Kassa -> Chiqim formasida Online (CLICK/PAYME/UZUM) usuli yo'q edi; Online qoldig'ini (~53 270 001)
-- nolga tushirish uchun CARD tanlangan -> Karta chelagi -53,3 mln, Online +53,3 mln qoldi.
-- Tuzatish yo'li (V104 + yangi jar dan keyin): noto'g'ri CARD chiqimini SA bekor qiladi
--   POST /api/cash-registers/transactions/{id}/void  {"reason": "..."}
-- so'ng Online usuli (CLICK/PAYME/UZUM) bilan to'g'ri chiqim kiritiladi.
--
-- Sessiya READ ONLY (birinchi qator). V104 dan OLDIN ham ishlaydi: manual_entry ustuni bo'lmasa - NULL ko'rsatiladi.
-- Kassa: nomi 'Direktor kassasi'; topilmasa - kind = 'DIRECTOR' bo'lgan kassa(lar).
-- =====================================================================================================

-- 0) Kassa(lar) va saqlangan chelaklar (cash_balance = naqd, plastic_balance = Karta+Terminal+Online+Boshqa)
WITH reg AS (
    SELECT r.* FROM cash_registers r
     WHERE r.name = 'Direktor kassasi'
        OR (r.kind = 'DIRECTOR' AND NOT EXISTS (SELECT 1 FROM cash_registers x WHERE x.name = 'Direktor kassasi'))
)
SELECT reg.id, reg.name, reg.kind, reg.status, reg.accept_online_payment,
       reg.cash_balance, reg.plastic_balance, reg.balance
  FROM reg
 ORDER BY reg.id;

-- 1) Joriy qoldiq usul guruhlari bo'yicha (CASH / CARD / TERMINAL / ONLINE / OTHER) - CashChannelService bilan bir xil:
--    yo'nalish: INCOME +, EXPENSE -, TRANSFER kirim qatori (related_tx_id yoki "(kirim)") +, chiqim qatori -,
--    REVERSAL - asl yozuvga teskari (asl topilmasa: to'lov/imtihon teskarisi -, boshqasi +).
--    SPLIT (CASH_AND_CARD, CASH_AND_TERMINAL) qismlari bilan: naqd qism -> CASH, qolgani -> CARD / TERMINAL;
--    qismsiz eski SPLIT va usulsiz yozuv -> CASH. Eski nomlar: PLASTIC -> CARD, ONLINE -> OTHER, BANK* -> TERMINAL.
--    plastic_diff = plastic_balance - (CARD + TERMINAL + ONLINE + OTHER); 0 bo'lmasa - tranzaksiyasiz farq.
WITH reg AS (
    SELECT r.id FROM cash_registers r
     WHERE r.name = 'Direktor kassasi'
        OR (r.kind = 'DIRECTOR' AND NOT EXISTS (SELECT 1 FROM cash_registers x WHERE x.name = 'Direktor kassasi'))
),
txr AS (
    SELECT t.cash_register_id AS reg, t.payment_method AS method, t.amount, t.cash_part, t.card_part,
           CASE WHEN t.type = 'INCOME' THEN 1
                WHEN t.type = 'EXPENSE' THEN -1
                WHEN t.type = 'TRANSFER' THEN
                    CASE WHEN t.related_tx_id IS NOT NULL OR t.transaction_name LIKE '%(kirim)%' THEN 1 ELSE -1 END
                WHEN o.type = 'INCOME' THEN -1
                WHEN o.type = 'EXPENSE' THEN 1
                WHEN t.payment_id IS NOT NULL OR t.exam_registration_id IS NOT NULL THEN -1
                ELSE 1 END AS dir
      FROM cash_transactions t
      LEFT JOIN cash_transactions o ON o.id = t.related_tx_id AND t.type = 'REVERSAL'
     WHERE t.cash_register_id IN (SELECT id FROM reg)
),
parts AS (
    -- SPLIT qismlari bilan: naqd qism
    SELECT reg, 'CASH' AS channel, dir * cash_part AS v FROM txr
     WHERE method IN ('CASH_AND_CARD', 'CASH_AND_TERMINAL') AND cash_part IS NOT NULL AND card_part IS NOT NULL
    UNION ALL
    -- SPLIT qismlari bilan: naqdsiz qism
    SELECT reg, CASE WHEN method = 'CASH_AND_TERMINAL' THEN 'TERMINAL' ELSE 'CARD' END, dir * card_part FROM txr
     WHERE method IN ('CASH_AND_CARD', 'CASH_AND_TERMINAL') AND cash_part IS NOT NULL AND card_part IS NOT NULL
    UNION ALL
    -- Qolganlari to'liq summa bilan bitta guruhga
    SELECT reg,
           CASE WHEN method IS NULL OR method IN ('CASH', 'CASH_AND_CARD', 'CASH_AND_TERMINAL') THEN 'CASH'
                WHEN method IN ('CARD', 'PLASTIC') THEN 'CARD'
                WHEN method IN ('TERMINAL', 'BANK', 'BANK_TRANSFER') THEN 'TERMINAL'
                WHEN method IN ('CLICK', 'PAYME', 'UZUM') THEN 'ONLINE'
                ELSE 'OTHER' END,
           dir * amount
      FROM txr
     WHERE NOT (method IN ('CASH_AND_CARD', 'CASH_AND_TERMINAL') AND cash_part IS NOT NULL AND card_part IS NOT NULL)
),
net AS (
    SELECT reg,
           COALESCE(SUM(v) FILTER (WHERE channel = 'CASH'), 0)     AS cash_net,
           COALESCE(SUM(v) FILTER (WHERE channel = 'CARD'), 0)     AS card_net,
           COALESCE(SUM(v) FILTER (WHERE channel = 'TERMINAL'), 0) AS terminal_net,
           COALESCE(SUM(v) FILTER (WHERE channel = 'ONLINE'), 0)   AS online_net,
           COALESCE(SUM(v) FILTER (WHERE channel = 'OTHER'), 0)    AS other_net
      FROM parts
     GROUP BY reg
)
SELECT r.id AS register_id, r.name,
       n.cash_net, n.card_net, n.terminal_net, n.online_net, n.other_net,
       r.cash_balance,
       r.cash_balance - n.cash_net AS cash_diff,
       r.plastic_balance,
       r.plastic_balance - (n.card_net + n.terminal_net + n.online_net + n.other_net) AS plastic_diff
  FROM cash_registers r
  JOIN net n ON n.reg = r.id
 ORDER BY r.id;

-- 2) 14.12.2026 dagi chiqimlar (kutilgan: 3 ta). holat: COMPLETED / BEKOR QILINGAN (REVERSAL id) ;
--    manual_entry - V104 belgisi (TRUE bo'lsa SA void qila oladi; V104 dan oldin NULL).
--    kategoriya_nomi = transaction_name bo'lsa - qo'lda chiqim shakli (V104 eski yozuv qoidasi).
WITH reg AS (
    SELECT r.id FROM cash_registers r
     WHERE r.name = 'Direktor kassasi'
        OR (r.kind = 'DIRECTOR' AND NOT EXISTS (SELECT 1 FROM cash_registers x WHERE x.name = 'Direktor kassasi'))
)
SELECT t.id, t.cash_register_id AS register_id, t.transaction_date, t.created_at,
       t.type, t.payment_method AS usul, t.amount AS summa, t.cash_part, t.card_part,
       t.category, c.name AS kategoriya_nomi, c.scope AS kategoriya_guruhi, t.transaction_name, t.note AS izoh,
       TRIM(COALESCE(u.first_name, '') || ' ' || COALESCE(u.last_name, '')) AS kim,
       t.status,
       CASE WHEN rv.id IS NOT NULL THEN 'BEKOR QILINGAN (REVERSAL #' || rv.id || ', ' || rv.transaction_date || ')'
            ELSE t.status END AS holat,
       (to_jsonb(t) ->> 'manual_entry') AS manual_entry,
       t.payment_id, t.payroll_id, t.book_supplier_payment_id, t.related_tx_id, t.handover_id
  FROM cash_transactions t
  LEFT JOIN cash_categories c ON c.code = t.category
  LEFT JOIN users u ON u.id = t.created_by
  LEFT JOIN LATERAL (SELECT r.id, r.transaction_date FROM cash_transactions r
                      WHERE r.related_tx_id = t.id AND r.type = 'REVERSAL'
                      ORDER BY r.id LIMIT 1) rv ON TRUE
 WHERE t.cash_register_id IN (SELECT id FROM reg)
   AND t.type = 'EXPENSE'
   AND t.transaction_date = DATE '2026-12-14'
 ORDER BY t.created_at, t.id;

-- 3) Shu kundagi kassa yozuvlari usul guruhi bo'yicha qisqacha (chiqim / kirim / o'tkazma), tekshiruv uchun
WITH reg AS (
    SELECT r.id FROM cash_registers r
     WHERE r.name = 'Direktor kassasi'
        OR (r.kind = 'DIRECTOR' AND NOT EXISTS (SELECT 1 FROM cash_registers x WHERE x.name = 'Direktor kassasi'))
)
SELECT t.type, t.payment_method AS usul, count(*) AS soni, SUM(t.amount) AS summa
  FROM cash_transactions t
 WHERE t.cash_register_id IN (SELECT id FROM reg)
   AND t.transaction_date = DATE '2026-12-14'
 GROUP BY t.type, t.payment_method
 ORDER BY t.type, t.payment_method;
