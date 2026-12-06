-- "O'quvchi bo'lgan sana" (studentSince) — FAQAT O'QIYDI, hech narsa yozmaydi.
-- Qoida (service/StudentSince.java bilan AYNAN bir xil):
--   yozilma to'lovli bo'lgan kun = is_trial → hisobga kirmaydi; trial_converted_at bor → u; aks holda join_date;
--   studentSince = MIN(shu kunlar) (yopilgan yozilmalar ham); yo'q bo'lsa students.created_at::date.
-- Ustun/migratsiya YO'Q — qiymat har so'rovda hisoblanadi. Bu skript prodda ma'lumotni tekshirish uchun.
--
--   psql -X -v ON_ERROR_STOP=1 -f docs/ops/student-since-preview.sql

\echo '== 1. Taqsimot: studentSince qayerdan olindi'
WITH paid AS (
    SELECT sg.student_id,
           MIN(CASE WHEN sg.is_trial THEN NULL
                    WHEN sg.trial_converted_at IS NOT NULL THEN sg.trial_converted_at
                    ELSE sg.join_date END) AS first_paid
      FROM student_groups sg
     GROUP BY sg.student_id
)
SELECT CASE WHEN p.first_paid IS NOT NULL THEN 'yozilmadan'
            ELSE 'created_at (to''lovli yozilma yo''q)' END AS manba,
       s.status,
       COUNT(*) AS soni
  FROM students s
  LEFT JOIN paid p ON p.student_id = s.id
 GROUP BY 1, 2
 ORDER BY 1, 2;

\echo '== 2. created_at bilan farq katta (> 30 kun) bo''lganlar — 50 ta namuna'
WITH paid AS (
    SELECT sg.student_id,
           MIN(CASE WHEN sg.is_trial THEN NULL
                    WHEN sg.trial_converted_at IS NOT NULL THEN sg.trial_converted_at
                    ELSE sg.join_date END) AS first_paid
      FROM student_groups sg
     GROUP BY sg.student_id
)
SELECT s.id, s.first_name, s.last_name, s.status,
       s.created_at::date                              AS created,
       s.admission_date,
       COALESCE(p.first_paid, s.created_at::date)      AS student_since,
       COALESCE(p.first_paid, s.created_at::date) - s.created_at::date AS farq_kun
  FROM students s
  LEFT JOIN paid p ON p.student_id = s.id
 WHERE ABS(COALESCE(p.first_paid, s.created_at::date) - s.created_at::date) > 30
 ORDER BY ABS(COALESCE(p.first_paid, s.created_at::date) - s.created_at::date) DESC
 LIMIT 50;

\echo '== 3. Sinovdan o''tgan, lekin trial_converted_at bo''sh (V53 dan oldingi) — join_date olinadi'
SELECT COUNT(*) AS soni
  FROM student_groups sg
 WHERE sg.is_trial = FALSE
   AND sg.trial_converted_at IS NULL
   AND sg.trial_started_at IS NOT NULL;

\echo '== 4. Oylar bo''yicha: nechta o''quvchi shu oyda "o''quvchi bo''ldi"'
WITH paid AS (
    SELECT sg.student_id,
           MIN(CASE WHEN sg.is_trial THEN NULL
                    WHEN sg.trial_converted_at IS NOT NULL THEN sg.trial_converted_at
                    ELSE sg.join_date END) AS first_paid
      FROM student_groups sg
     GROUP BY sg.student_id
)
SELECT to_char(date_trunc('month', COALESCE(p.first_paid, s.created_at::date)), 'YYYY-MM') AS oy,
       COUNT(*) AS student_since_boyicha,
       COUNT(*) FILTER (WHERE date_trunc('month', s.created_at) = date_trunc('month', COALESCE(p.first_paid, s.created_at::date)))
           AS shu_oyda_yaratilgan
  FROM students s
  LEFT JOIN paid p ON p.student_id = s.id
 GROUP BY 1
 ORDER BY 1 DESC
 LIMIT 24;
