# Adizone CRM backend — API inventarizatsiyasi

> Bu hujjat yangi Vue 3 + TS admin frontend uchun **barcha REST endpointlarni** jamlaydi. Holat 2026-09-29 (`main` @ `876897a`), tahlil faqat kod o'qish orqali qilingan.
> Har bir yo'l `src/main/java/com/crm/` ga nisbatan beriladi. Jadvallarda qisqartma ishlatilgan: `controller/X.java` ichida faqat `:qator`.
> Koddan tasdiqlanmagan har bir da'vo **TAXMIN** deb belgilangan.
> Tushuntirishlar, biznes qoidalar va muammolar: [backend-audit.md](backend-audit.md). Qisqa xulosa: [backend-summary.md](backend-summary.md).
> Jadvallarda "Muammolar #T1" yoki "(Muammolar #A2)" ko'rinishidagi havolalar bor. Ular backend-audit.md dagi quyidagi bo'limlarga olib boradi:
> - 1-bo'lim → §9.7
> - 2-bo'lim → §9.8
> - 3-bo'lim → §9.9
> - 4-bo'lim → §9.10

## Yangilanishlar (2026-12-17): muzlatilgan qarzdorlar ro'yxatda yo'q (`includeFrozen`), tugatish sanasi va unfreeze langari

**Shikoyat (prod, 17.12.2026):** A) qarzi bor o'quvchi muzlatilsa qarzdorlar ro'yxatida qolardi; B) MONTHLY 700 000
(dars narxi 60 000) o'quvchi to'lov kuni "4 dars kelib ketaman" deb 240 000 to'ladi — qarzdorlarda turibdi; C) unfreeze'da
to'lov sanasiga qaysi kun qo'yiladi.

**Diagnoz.**
- **A.** Qarzdor ta'rifi bitta joyda — `billing/DebtorService` (ro'yxat, xulosa, `countDebtors` → dashboard, analitika,
  direktor dashboardi, Telegram eslatma, davomat/qo'ng'iroq belgilari). Default doira (`Scope.ACTIVE`) "ochiq" yozilmalar
  edi: `is_active OR frozen_from IS NOT NULL` — muzlatish yozilmani yopmaydi, shuning uchun muzlatilgan qarzli yozilma
  ro'yxatda va sonda qolardi. Alohida SQL: o'qituvchi KPI (`StudentGroupRepository.countActivePaymentStatsGroupedByTeacher`,
  muzlatilgan ham sanalardi) va guruh "to'xtatilganlari" (`GET /api/groups/{id}/suspended-students`, filtrsiz).
- **B.** Mexanizm bor va to'g'ri ishlaydi: davr (700 000) yozilgandan KEYIN `PATCH /api/students/{id}/groups/{sgId}/planned-end`
  (`date` = oxirgi dars kuni) — `LastPeriodRecalcService` davrni `darslar[davr boshi, date] × dars narxi` ga qayta hisoblaydi
  (4 × 60 000 = 240 000), farq 460 000 asl PERIOD_CHARGE ga bog'langan PERIOD_REFUND — balans 0, qarzdor emas; `date` kuni
  yozilma GRADUATED bilan yopiladi, keyingi davr yozilmaydi. Qo'lda summa (`manualAmount`, izoh majburiy) ham xuddi shunday.
  Kod xatosi yo'q (test bilan isbotlandi: `FrozenDebtorsTest.b_*`) — prod'da sana qo'yilmagan, faqat to'lov olingan.
  Dars narxi: yozilmaning `lessonPrice` i, bo'lmasa `oylik / lessons_per_month` (700 000 / 12 = 58 333 → 233 333) — aniq
  240 000 kerak bo'lsa `manualAmount`.
- **C.** `POST /api/students/{id}/unfreeze` `paymentStartDate` — **yangi to'lov langari: o'quvchi darsga qaytgan kun**
  (bo'sh — bugun). Shu kundan to'liq davr yoziladi, keyingi to'lov kunlari — har oyning shu sanasi. Muzlatish
  `frozen_from` dan keyingi kunlarni PERIOD_REFUND bilan qaytargan; ruxsat etilgan eng erta langar
  `max(muzlatilgan kun, yozilgan davrlar bilan ustma-ust emas)` (`resumeEarliestAnchor`, aks holda 409
  `billing.anchor.overlap`) — ikki marta hisob yo'q, muzlatilgan vaqt hisoblanmaydi. **Xavf:** kelajakdagi sana (masalan
  "+1 oy") taqiqlanmagan — qaytgan kun bilan tanlangan sana orasidagi kunlar TEKIN bo'ladi; o'tgan sana (qaytgan kundan
  oldin, muzlatilgan kundan keyin) — muzlatilgan kunlar ham hisoblanadi.

**Tuzatish (A), migratsiya yo'q.** Yagona doira: `DebtorService.inScope(sg, scope, includeFrozen)` va uning SQL ko'rinishi
`DebtorService.scopeSpec` (ekvivalentlik testi). Default `includeFrozen = false` — muzlatilgan yozilma
(`EnrollmentLifecycleService.isFrozen`: `frozen_from` bor yoki eski v1 — nofaol + `exit_reason = 'FROZEN'`) ro'yxat, son,
xulosa, dashboard, analitika, direktor dashboardi, Telegram eslatma, davomat/qo'ng'iroq belgilari, o'qituvchi KPI va guruh
"to'xtatilganlari"da yo'q. Balans, ledger, `payment_status` o'zgarmaydi. Unfreeze'dan keyin yana ko'rinadi.
Diagnoz: `docs/ops/frozen-debtors-diag.sql` (READ ONLY).

| Metod | Yo'l | Rollar | Izoh |
|---|---|---|---|
| GET | `/api/payments/debtors` | SA, A, ACC (avvalgidek) | Yangi query `includeFrozen:boolean` (default `false`). Javobda yangi: `includeFrozen`, `frozenDebtors` (muzlatilgan yozilmasi OVERDUE bo'lgan o'quvchilar soni, shu `scope` da), `frozenDebt`; `students[].frozen`, `students[].frozenFrom` (eng erta), `students[].groups[].frozen`, `groups[].frozenFrom`. `includeFrozen=true` — muzlatilganlar `totalDebtors`/`totalDebt` ichida |
| GET | `/api/payments/debtors/summary` | SA, A, ACC | Yangi query `includeFrozen` (default `false`). Javob: `{totalDebtors, overdue7Plus, totalDebt, closedDebt, frozenDebtors, frozenDebt, includeFrozen}`. `closedDebt` — yopilgan, muzlatilmagan yozilmalar qarzi (endi `scope` dan qat'i nazar hisoblanadi; ilgari faqat ACTIVE da, ALL da 0) |
| GET | `/api/dashboard/director/debtors` | SA | Yangi query `includeFrozen` (default `false`), javob — yuqoridagi kabi |
| GET | `/api/dashboard/director?…` | SA | `debtors.count/amount/overdue7Plus` — muzlatilganlarsiz. `clearedToday` — kechagi ro'yxatda bo'lib bugun muzlatilgani uchun chiqqan o'quvchi "to'lab chiqdi" sanalmaydi. `closedDebt` endi haqiqiy qiymat (ilgari doim 0) |
| GET | `/api/dashboard/stats`, `/api/analytics/*` (`debtors`, `debtorCount`) | (avvalgidek) | `countDebtors` — muzlatilganlarsiz (ro'yxat bilan bir xil son) |
| GET | `/api/groups/{id}/suspended-students` | (avvalgidek) | Muzlatilgan yozilmalar chiqarildi (yopilganlar — avvalgidek) |
| GET | `/api/analytics/staff` (o'qituvchi qarzdorlar soni) | (avvalgidek) | Muzlatilgan yozilma qarzdor sanalmaydi |

**Xodimlarga qoida (C):** "Muzlatishdan chiqarish"da to'lov sanasiga o'quvchi darsga **haqiqatda qaytgan kunni** qo'ying
(bugun qaytgan bo'lsa — bo'sh qoldiring); "+1 oy" yoki eski to'lov kunini qo'ymang.

## Yangilanishlar (2026-12-16): Online usuli bilan qo'lda chiqim / o'tkazma, qo'lda kassa yozuvini bekor qilish (V104)

**Hodisa (prod, 14.12.2026):** "Direktor kassasi" → Chiqim formasida Online (CLICK/PAYME/UZUM) usuli yo'q edi; Online
qoldig'ini (~53 270 001) nolga tushirish uchun CARD tanlangan → Karta guruhi −53,3 mln, Online +53,3 mln qoldi.

**Diagnoz:** backend `POST /{id}/expense` va `POST /transfer` da usul cheklovi **yo'q edi** (onlayn usul faqat KIRIMda
`acceptOnlinePayment` bilan cheklanadi, BANK — hamma joyda 400). Cheklov faqat admin frontendda edi
(`adizone-admin/src/modules/finance/components/CashOperationDialog.vue` — chiqim/o'tkazmada onlayn usullar filtrlangan) —
tuzatildi. Chelaklar: saqlangan `cash_balance` (naqd) va `plastic_balance` (Karta + Terminal + Online + Boshqa);
guruhlar (CASH / CARD / TERMINAL / ONLINE / OTHER) har safar `cash_transactions` dan hisoblanadi (`CashChannelService`,
"bekor qilinganlar ayirilgan" = REVERSAL qatorlari). Qo'lda yozuvni bekor qilish endpointi yo'q edi (faqat to'lov,
imtihon, oylik o'z modulida REVERSAL yozadi) — qo'shildi.

**Migratsiya** `V104__cash_manual_entry.sql` (V103 dan keyin, qo'lda, idempotent, ASCII):
`cash_transactions.manual_entry BOOLEAN NOT NULL DEFAULT FALSE`. Ilova yangi yozuvga o'zi qo'yadi: `/income`,
`/expense`, `/transfer` → TRUE; qolgan hammasi (to'lov, imtihon, oylik, xarajat moduli, kitob, qaytarish, topshirish,
cut-over, REVERSAL) → FALSE. Eski (NULL) yozuvlar ehtiyotkor qoida bilan belgilanadi (chiqim — nomi aynan kategoriya
nomi, SYSTEM emas, bog'lanishsiz, `expenses` da mos qator yo'q; kirim — bog'lanishsiz, SYSTEM emas, eski to'lov kirimi
emas); shubhali — FALSE. Diagnoz: `docs/ops/cash-online-expense-diag.sql` (READ ONLY). pgtest profili V104 ni ham bajaradi.

| Metod | Yo'l | Rollar | Izoh |
|---|---|---|---|
| POST | `/api/cash-registers/{id}/expense` | (avvalgidek) | **O'zgarmagan kod, endi hujjatlangan:** `paymentMethod` — CASH, CARD, CLICK, PAYME, UZUM, TERMINAL, CASH_AND_CARD, CASH_AND_TERMINAL, OTHER (BANK — 400). Onlayn usul kassaning `acceptOnlinePayment` siga bog'liq emas; ONLINE guruhi kamayadi, chelak manfiyga tushishi mumkin (avvalgidek). Javobda yangi `manualEntry = true`, `voidable = true` |
| POST | `/api/cash-registers/transfer` | SA (avvalgidek) | Onlayn usullar manba va qabul qiluvchida ONLINE guruhiga yoziladi; qabul qiluvchi `acceptOnlinePayment = false` bo'lsa ham. Manba chelagida pul yetmasa — 400 (avvalgidek, manfiy ruxsat yo'q). Ikkala qator `manualEntry = true`, `voidable = false` |
| POST | `/api/cash-registers/{id}/income` | (avvalgidek) | Onlayn usul — faqat `acceptOnlinePayment` kassada (o'zgarmagan). `manualEntry = true` |
| POST | `/api/cash-registers/transactions/{transactionId}/void` | **yangi** — faqat **SA** (boshqalar 403; servis ham: 403 `cash.void.superAdminOnly`) | Body `{"reason": "..."}` — majburiy (bo'sh — 400 `cash.void.reasonRequired`; > 500 belgi — 400 `cash.void.reasonTooLong`). Faqat `manualEntry = true` **kirim/chiqim**: asl yozuv o'chirilmaydi va o'zgarmaydi, teskari yozuv `REVERSAL` (bugungi sana, `relatedTxId` = asl, usul/qismlar/kategoriya — aslniki, izoh `Bekor qilindi (SA): <sabab>`) qo'shiladi, chelaklar ASL taqsimot bo'yicha qaytadi; hisobotlar (by-method, by-category, moliya) uni allaqachon ayiradi. Avtomatik yozuv (to'lov, imtihon, oylik, xarajat moduli, kitob, qaytarish, topshirish, REVERSAL, belgisiz eski yozuv) — 400 `cash.void.automatic`; o'tkazma — 400 `cash.void.transferNotSupported` (teskari o'tkazma qilinadi); qayta — 409 `cash.void.alreadyVoided`; topilmasa — 404. Javob 200 `{original: CashTransactionDto (reversedByTxId, voidable=false), reversal: CashTransactionDto, warnings: [] | ["cash.negativeBalance"]}` (kirim bekor qilinsa chelak manfiyga tushishi mumkin). Audit: amal `CASH_VOID`, obyekt `CashTransaction` (moliyaviy — abadiy saqlanadi), tafsilot: `voided`, `reason`, `reversalTxId` + asl yozuv maydonlari |
| GET | `/api/cash-registers/{id}/transactions` | (avvalgidek) | Har qatorda yangi: `manualEntry` (boolean), `voidable` (SA uchun "Bekor qilish" tugmasi: qo'lda, bekor qilinmagan kirim/chiqim), `reversedByTxId` (bekor qilingan bo'lsa — teskari yozuv id, aks holda null) |

**Frontend (admin):** Kassa → Chiqim / O'tkazma dialogida usullar ro'yxati — barcha usullar (onlayn ham); Kirim — avvalgidek
(onlayn faqat `acceptOnlinePayment`). "Xarajatlar" moduli (`/api/finance/expenses`) dialogi o'zgarmagan. "Bekor qilish"
tugmasi (SA, `voidable`) — hali qo'shilmagan.

**Prod tuzatish tartibi:** 1) `cash-online-expense-diag.sql` — 14.12 chiqimlari va noto'g'ri CARD yozuvining id si,
`manual_entry`; 2) V104 + yangi jar; 3) SA: `POST /api/cash-registers/transactions/{id}/void` (sabab bilan) — Karta
guruhi 0 ga qaytadi; 4) Chiqim, usul CLICK/PAYME/UZUM, 53 270 001 — Online guruhi 0; 5) diag qayta.

## Yangilanishlar (2026-12-14, 4-qism): bosqichni doskadan yashirish (`show_on_board`) va TARGETOLOG roli — faqat o'qish (V103)

**Migratsiya** `V103__stage_show_on_board_targetolog.sql` (V102 dan keyin, qo'lda, idempotent, ASCII):
- `lead_stages.show_on_board BOOLEAN NOT NULL DEFAULT TRUE`. Mavjud bosqichlar — `TRUE`. Hibernate ustunni oldin
  qo'shgan bo'lsa: NULL → TRUE, DEFAULT va NOT NULL qayta qo'yiladi;
- TARGETOLOG — `UserRole` enumida (alohida rollar jadvali va seed ma'lumoti yo'q). Himoya sifatida rollarni sanaydigan
  eski CHECK lar o'chiriladi: tarkibida `'SALES_HEAD'` bor, lekin `'TARGETOLOG'` yo'q bo'lganlari (masalan Hibernate
  yaratgan `users_role_check`). Boshqa constraintlarga tegilmaydi. pgtest profili V103 ni ham bajaradi.

### 1. Bosqichni doskadan yashirish

| Metod | Yo'l | Rollar | Izoh |
|---|---|---|---|
| POST / PUT | `/api/lead-stages[/{id}]` | SA, ADMIN (avvalgidek) | Yangi `showOnBoard` (boolean). Yaratishda null — `true`, tahrirda null — o'zgarmaydi. **Tizim bosqichlarida ham** ishlaydi (CONVERTED_*, REJECTED, HR_*): faqat ko'rinish o'zgaradi, `kind`/`category` emas. Audit: `showOnBoard` o'zgarishi |
| GET | `/api/lead-stages`, `/api/lead-pipelines` (`stages[]`) | (avvalgidek) | Javobda `showOnBoard` |
| GET | `/api/leads/kanban-stats` | (avvalgidek) | Ustunlar — faqat `showOnBoard = true` bosqichlar. Yashirin bosqich lidlari `unassigned` hisobiga ham kirmaydi. Bu bosqich `stages` filtri bilan so'ralsa ham ustun chiqmaydi. Noma'lum (o'chirilgan) eski kod — avvalgidek o'z ustunida |
| GET | `/api/leads`, `/{id}`, qidiruv, filtr (`stages`, `stageId`, `categories`), analitika, konversiya, bulk | (avvalgidek) | **O'zgarmaydi**: yashirin bosqichdagi lidlar shu yerlarda ko'rinadi. Lidni yashirin bosqichga o'tkazish (`PATCH /status`, `/convert`, `/bulk-status`) avvalgidek ishlaydi |

Frontend kanban ustunlarini `kanban-stats.columns` dan yoki `lead-stages` dagi `showOnBoard = true` bo'yicha quradi.
Lid kartasidagi bosqich tanlovi va filtrlarda **hamma** bosqich qoladi.

### 2. TARGETOLOG roli (**TG**) — faqat o'qish

Rol `UserRole.TARGETOLOG`. `GET /api/roles` dagi nomi — `role.TARGETOLOG`: "Targetolog" / "Таргетолог" /
"Targetologist (ads specialist)". `/api/roles` nomlari endi `role.*` xabarlaridan, joriy tilda; o'zbekcha nomlar
avvalgidek. Foydalanuvchilar sahifasidan yaratiladi: `POST /api/users` `role: TARGETOLOG` (SA, ADMIN).
Login — `SecurityConfig.LOGIN_ROLES`. TG `STAFF_ROLES` da **ataylab yo'q**. Shu sababli "har qanday xodim" yo'llari
(chat, WebSocket, qidiruv, e'lonlar, ta'til, fayl yuklash) unga yopiq.

**Rad etish — standart.** TG nomidan kelgan har bir so'rov `SecurityConfig` da bitta qoidaga tushadi:
`TargetologAccess.REQUESTS` → `TargetologAccess.ALLOWED`. Ro'yxatda bo'lsa — ruxsat, aks holda **403**. Qoida public
yo'llardan keyin, boshqa qoidalardan oldin turadi. Boshqa rollarga ta'sir yo'q. Yangi endpoint TG ga avtomatik yopiq.
Controllerlarning metod darajasidagi `@PreAuthorize` lari ham shu ro'yxat bilan bir xil (ikki qavatli himoya).

**Diagnoz — lidlar, voronkalar, bosqichlar, sabablar, Meta, UTM, analitika bo'yicha barcha GET lar** (qatorlar
V103 dan keyingi holat):

| Endpoint | Joy | TG | Izoh |
|---|---|---|---|
| `GET /api/leads` | `controller/LeadController.java:108` | ✅ | `LeadScope`: sotuv voronkalari (`counts_in_sales`), mas'ulidan qat'i nazar; `assignees` filtri ishlaydi |
| `GET /api/leads/export` | `LeadController.java:121` | ❌ 403 | Excel eksport |
| `GET /api/leads/stats` | `LeadController.java:134` | ❌ 403 | `LeadScope` siz agregat (`pipelineId=all` da HR ham sanaladi) |
| `GET /api/leads/stats/without-task` | `LeadController.java:146` | ❌ 403 | Vazifa nazorati — sotuv operatsiyasi |
| `GET /api/leads/ad-options` | `LeadController.java:171` | ✅ | Meta reklama/kampaniya filtri, doira bo'yicha |
| `GET /api/leads/utm-options` | `LeadController.java:181` | ✅ | `pipelineId=HR` — 404 |
| `GET /api/leads/kanban-stats` | `LeadController.java:188` | ✅ | `pipelineId=HR` — 404 |
| `GET /api/leads/operators` | `LeadController.java:194` | ✅ | Faqat filtr uchun (o'qish); TG ro'yxatda yo'q |
| `GET /api/leads/{id}` | `LeadController.java:201` | ✅ | Asosiy ma'lumot, reklama (`meta*`) va UTM bloklari. HR lid — 404 |
| `GET /api/leads/{id}/comments` | `LeadController.java:311` | ✅ | o'qish |
| `GET /api/leads/{id}/tasks` | `LeadController.java:321` | ✅ | o'qish |
| `GET /api/leads/{id}/timeline` | `LeadController.java:335` | ✅ | Lenta: TG uchun `CALL` hodisalari (qo'ng'iroq va yozuv) **yo'q** |
| `GET /api/leads/{leadId}/notes` | `LeadController.java:359` | ✅ | o'qish |
| `GET /api/leads/{id}/history` | `LeadController.java:383` | ✅ | bosqich tarixi |
| `GET /api/leads/{id}/calls` | `calls/CallCrmController.java:76` | ❌ 403 | qo'ng'iroqlar |
| `GET /api/leads/import/{importBatch}` | `controller/LeadImportController.java:50` | ❌ 403 | import |
| `GET /api/leads/reject-reasons` | `controller/LeadRejectReasonController.java:41` | ✅ | Faqat sotuv voronkalari sabablari va voronkasizlar; `pipelineId=HR` — 404; `all=true` — 403 (avvalgidek) |
| `GET /api/lead-pipelines` | `controller/LeadPipelineController.java:36` | ✅ | Faqat `counts_in_sales` voronkalar (HR yo'q) |
| `GET /api/lead-stages` | `controller/LeadStageController.java:31` | ✅ | Faqat sotuv voronkalari bosqichlari; `pipelineId=HR` — 404 |
| `GET /api/utm-links`, `/{id}` | `controller/UtmLinkController.java:35`, `:43` | ✅ | `leads` — faqat sotuv voronkalari lidlari, `leadsHr = 0` |
| `GET /api/analytics/overview` | `controller/AnalyticsController.java:43` | ✅ | Faqat `leads` bloki; `finance`, `students`, `groups` — `null` |
| `GET /api/analytics/sources` | `AnalyticsController.java:57` | ✅ | `revenue` — null (sozlama); `pipelineId=HR` — 404 |
| `GET /api/analytics/leads-by-ad` | `AnalyticsController.java:78` | ✅ | `revenue` — null; `pipelineId=HR` — 404 |
| `GET /api/analytics/leads-by-utm` | `AnalyticsController.java:91` | ✅ | `revenue` — null; `pipelineId=HR` — 404 |
| `GET /api/analytics/student-flow[/students]`, `/students-by-source`, `/staff[/**]`, `/dashboard`, `/revenue`, `/students`, `/marketing-sources` | `AnalyticsController.java:102-206` | ❌ 403 | o'quvchi / xodim / moliya |
| `GET /api/meta/**` (formalar, hodisalar, holat, obuna) | `controller/MetaAdminController.java:52-134` | ❌ 403 | Meta sozlamalari |
| `GET /api/admin/meta/permissions` | `controller/MetaAttributionController.java:40` | ❌ 403 | SA |
| `GET /api/tasks`, `/my`, `/stats`, `/{id}` | `controller/TaskController.java:43-78` | ❌ 403 | Vazifalar — faqat lid kartasi orqali (`/api/leads/{id}/tasks`) |
| `GET /api/search` | `controller/SearchController.java:47` | ❌ 403 | Global qidiruvda o'quvchilar ham bor |

Xizmat yo'llari (TG ga ochiq): `GET /api/auth/me`, `GET /api/enums/**`, `GET /api/notifications/me`,
`/me/unread-count` (har doim bo'sh). O'z hisobi: `/api/users/me` (GET/PUT), `/me/avatar`, `/me/password`,
`/me/onboarding/**`, `PUT /api/auth/change-password`. Bu yozuvlar lid ma'lumotiga tegmaydi.

**Taqiqlangan (403)**: barcha o'zgartiruvchi so'rovlar — lid (yaratish, bosqich, summa, konvert, o'chirish), mas'ul
(`/assign`, `/bulk-assign`), bulk (`/bulk-status`, `/bulk-delete`), izoh / eslatma, vazifa, bosqich / voronka /
sabab / UTM havola CRUD, import. Shuningdek: eksport, `/api/calls/**` (yozuvlar, `recordings/stream` ham),
o'quvchilar, to'lovlar, kassa, oylik, moliya, sozlamalar (`/api/settings/**`), audit, chat, foydalanuvchilar, dashboard.

**Ma'lumot qoidalari**
- `LeadScope` (`LeadAccessService.currentScope`): `all().hiding(...)`. Yashiriladi — TG ga ko'rinmaydigan voronkalar.
  `PipelineView.visibleTo(TARGETOLOG)` = `counts_in_sales`, `visible_roles` dan qat'i nazar (Vakansiya yo'q).
- `app.roles.targetolog.show-phone` (`APP_ROLES_TARGETOLOG_SHOW_PHONE`, standart `true`). `false` bo'lsa
  `LeadResponse.phone` / `parentPhone`, lenta `CREATED.payload.phone` va lenta `FIELD_CHANGED` telefon qiymatlari null.
- `app.roles.targetolog.show-revenue` (`APP_ROLES_TARGETOLOG_SHOW_REVENUE`, standart `false`). `/sources`,
  `/leads-by-ad`, `/leads-by-utm` dagi `revenue` (qatorlar va `total`) — null.
- Bildirishnomalar (`NotificationService.store` / `staffRecipients`): TG ga hech narsa yozilmaydi. Bu qo'ng'iroqcha,
  STOMP va xodim Telegram botiga tegishli: yangi lid, vazifa, e'lon ("hamma xodim" ham), rol bo'yicha ham, id bo'yicha
  ham. WebSocket handshake TG ni rad etadi (`STAFF_ROLES`).
- Mas'ul: `LeadAccessService.canBeOperator` — TG yo'q. `/api/leads/operators` da chiqmaydi, `/assign` → 400.
  Vazifa mas'uli, standart mas'ul va import ham shu qoida bilan.

**Testlar**: `security/LeadStageShowOnBoardTest` (3), `security/TargetologAccessTest` (8).

## Yangilanishlar (2026-12-14, 3-qism): HR rad etish sabablari, vazifalar voronka filtri, ko'chirilgan davr belgisi, UTM havola lidlari voronka bo'yicha, ilova sabablari voronka bo'yicha (V102)

**Migratsiya** `V102__hr_reject_reasons.sql` (V101 dan keyin, qo'lda, idempotent, ASCII; oldin
[docs/ops/v102-hr-reasons-diag.sql](../ops/v102-hr-reasons-diag.sql) — faqat o'qiydi). Yangi ustun yo'q:
- voronkasiz (`pipeline_id IS NULL` — "hamma voronka") sabablar → `SALES` (topilmasa — default voronka). Faqat
  birinchi bajarishda: HR da V102 sabablaridan biri bo'lsa qadam o'tkaziladi. Shuning uchun admin keyin ataylab
  voronkasiz qilgan sabab qayta bajarishda yana SALES ga bog'lanmaydi;
- nom noyobligi: global `ux_lead_reject_reasons_name` o'rniga voronka ichida `ux_lead_reject_reasons_pipeline_name`
  `(COALESCE(pipeline_id, 0), lower(btrim(name)))`. Takror bo'lsa indeks qo'yilmaydi (NOTICE), eskisi ham qoladi;
- HR sabablari (`HR` voronkasi, shu voronkada shu nom bo'lmasa): "Nomzod mos kelmadi", "Javob bermadi /
  bog'lanib bo'lmadi", "Boshqa ish topdi", "Maosh/shart to'g'ri kelmadi", "Boshqa" (`requiresComment = true`).
  `LeadRejectReasonSeeder` (bo'sh jadval: H2, yangi o'rnatish) ham shunday yozadi: sotuv sabablari SALES ga, HR
  sabablari HR ga.

| Metod | Yo'l | Rollar | Izoh |
|---|---|---|---|
| GET | `/api/students/{id}/balance-history` | (avvalgidek) | `billingPeriod` ga `carried` (boolean) va `carriedFromGroupName` qo'shildi. Ko'chirilgan davr (V100, `carried_from_period_id`) — `true` va zanjirdagi **eng birinchi** manba guruh nomi (A → B → C da C davri uchun A). Oddiy davr — `false` / `null`. Manba davr o'chirilgan bo'lsa (FK yo'q) — topilgan eng chuqur manba guruhi; birinchi bo'g'in ham bo'lmasa — `null`. Frontenddagi taxminiy qoida endi kerak emas (SG 551 kabi ikki marta ko'chirilgan davr ham belgilanadi) |
| GET | `/api/leads/reject-reasons?pipelineId=` | (avvalgidek) | Qoida o'zgarmagan (shu voronka + voronkasizlar). V102 dan keyin `pipelineId=HR` — faqat HR sabablari, `pipelineId=SALES` — faqat sotuv sabablari. **`pipelineId` siz — hammasi (HR sabablari ham)**: rad etish oynasi lid voronkasini yuborishi kerak |
| POST / PATCH | `/api/leads/reject-reasons[/{id}]` | SA, ADMIN | `leadRejectReason.name.duplicate` endi **voronka ichida**: bir xil nom boshqa voronkada bo'lishi mumkin; voronkasiz sabab har qaysi voronkadagi bir xil nom bilan takror. PATCH da voronka o'zgarsa (`pipelineId` / `clearPipeline`) nom ham qayta tekshiriladi |
| GET | `/api/tasks?pipelineId=` | (avvalgidek) | **Ixtiyoriy** `pipelineId` (id yoki kod, masalan `HR`): faqat shu voronkadagi lid vazifalari, lidsiz vazifalar chiqmaydi. Default voronka — `status NOT IN (boshqa voronkalar)` (bosqichi o'chirilgan eski lidlar ham). Noma'lum — 400 `leadPipeline.notFound`; rolga ko'rinmaydigan (`visible_roles`) — **404** `leadPipeline.notFound`. Berilmagan yoki `all` — ko'rinadigan voronkalar va lidsiz vazifalar (SA / ADMIN / SH uchun avvalgidek hammasi) |
| GET | `/api/tasks/my?filter=&pipelineId=` | (avvalgidek) | `today` / `overdue` / `week` / `all` + shu `pipelineId` qoidasi |
| GET | `/api/tasks/stats?pipelineId=` | (avvalgidek) | `overdue`, `today`, `upcoming`, `byUser` — shu voronka lid vazifalari; `noTask` — shu voronkadagi yopilmagan, ochiq vazifasiz lidlar. `pipelineId` siz — avvalgi so'rovlar |
| GET | `/api/calls/app/lead-reject-reasons?leadId=&pipelineId=` | qurilma (`X-Device-Token`) | Ixtiyoriy `leadId` (lid bosqichi voronkasi; yo'q lid — **404**) yoki `pipelineId` (id yoki kod, registrsiz; noma'lum — 400 `leadPipeline.notFound`); ikkalasi berilsa — `leadId`. **Parametrsiz (hozirgi ilova) — faqat default (SALES) voronka sabablari va voronkasizlar**, HR sabablari chiqmaydi (oldin — hamma faol sabablar). Shakl avvalgidek (`GET /api/leads/reject-reasons` bilan bir xil). `calls/CallAppController`, `LeadRejectReasonService.listForCallsApp` |
| — | `TaskResponse` (barcha `/api/tasks/**`, `/api/leads/{id}/tasks`, lid lentasi `openTasks`, `/complete` javobi) | — | Yangi `leadPipelineCode` (masalan `SALES`, `HR`): lid bosqichi voronkasi (noma'lum eski bosqich — default voronka); lidsiz vazifa — `null`. Bosqich keshidan olinadi, lid ro'yxat so'rovida `@EntityGraph` bilan keladi — qo'shimcha so'rov (N+1) yo'q |
| GET | `/api/utm-links`, `/api/utm-links/{id}` (POST / PATCH javobi ham) | (avvalgidek) | `leads` dan tashqari `leadsSales` va `leadsHr`: shu UTM to'plamli lidlardan bosqichi `SALES` / `HR` voronkasida bo'lganlari (noma'lum eski bosqich — default voronka). Boshqa (admin yaratgan) voronkalar lidlari faqat `leads` da |

**Xulq o'zgarishi (SALES_MANAGER).** HR standart holda SM ga ko'rinmaydi (`visible_roles`). Endi
`/api/tasks`, `/my`, `/stats` da uning HR lidlaridagi vazifalari ham chiqmaydi. Oldin vazifa ko'rinardi, lekin lid
kartasi 404 berardi. SA / ADMIN / SH uchun o'zgarish yo'q (ular uchun yashirin voronka yo'q).

**Diagnoz — HR lidlariga "Yangi lid: bog'lanish" (o'zgartirilmadi).** Vazifa `TaskService.createInitialTaskIfRequired`
da yaratiladi: lid tushgan **boshlang'ich bosqich** `requires_task = true` bo'lsa va lidda ochiq vazifa bo'lmasa.
Yaratiladigan joylar: ochiq forma, Meta, Excel import, kanbanda tez qo'shish. Voronka tekshirilmaydi. HR ning
boshlang'ich bosqichi odatda `VAKANSIYA`: seed'da `requires_task = false`, V101 bu bayroqqa tegmaydi. Demak prodda
`VAKANSIYA.requires_task` qanday bo'lsa, shunday bo'ladi. Tekshirish: diag SQL 5-6. Mas'ul — Meta uchun
`meta.task-assignee-user-id`, u bo'lmasa `leads.default_assignee_user_id`. Bu qoida sotuv bilan umumiy: HR lidi va
vazifasi sotuvchiga tushishi mumkin. Agar u SALES_MANAGER bo'lsa, HR unga ko'rinmaydi.

**Testlar**: `security/LeadPipelineV102Test` (7; 1 tasi faqat pgtest — V102 qayta bajarish va diag SQL;
`taskResponse_leadPipelineCode_fromLeadStage_noNPlusOne` — so'rovlar soni vazifalar soniga bog'liq emas),
`calls/CallAppRejectReasonsPipelineTest` (1),
`billing/TransferCarryTest#balanceHistory_carriedPeriodRef_pointsToFirstSourceGroup_sg551`.
pgtest profili endi V102 ni ham bajaradi.

## Yangilanishlar (2026-12-14, 2-qism): voronkalar (Sotuv / Vakansiya) va sayt UTM atributsiyasi (V101)

**Migratsiya** `V101__lead_pipelines_utm.sql` (V100 dan keyin, qo'lda, idempotent; oldin
[docs/ops/lead-pipelines-diag.sql](../ops/lead-pipelines-diag.sql) — faqat o'qiydi):
- yangi `lead_pipelines` (`code` UNIQUE, `name_uz/ru/en`, `sort_order`, `is_default` — bittadan ortiq emas,
  `active`, `counts_in_sales`, `visible_roles` — vergul bilan rollar). Seed: `SALES` ("Sotuv", default,
  `counts_in_sales = true`), `HR` ("Vakansiya", `counts_in_sales = false`, ko'rinadi: SA, ADMIN, SALES_HEAD).
- `lead_stages.pipeline_id` (NOT NULL, FK). OPEN `VAKANSIYA`, `SUHBAT` (va `VAKANS%` / `SUHBAT%`) → HR,
  toifasi `OTHER` → `ACTIVE`; qolganlari → default. HR ga yangi bosqichlar: `HR_HIRED` ("Ishga olindi", OPEN,
  toifa WON — yakuniy: vazifa talab qilinmaydi, ochiq vazifalar bekor), `HR_REJECTED` ("Rad etildi", REJECTED / LOST).
  Kodlar global unikal qoladi.
- `meta_lead_forms.pipeline_id` (null — default). `lead_type = 'HR'`, nomida vakans / ваканс, yoki lidlarining
  `meta_campaign_name` da vakans bo'lgan formalar → HR.
- `lead_reject_reasons.pipeline_id` (null — hamma voronka uchun).
- `leads`: `utm_source, utm_medium, utm_campaign, utm_content, utm_term, click_id, landing_url, referrer,
  first_seen_at` (+ indekslar); yangi `utm_links` jadvali (UTM to'plami registrsiz UNIQUE).

**Qoidalar.**
1. Lid voronkasi uning **bosqichidan** aniqlanadi (alohida ustun yo'q — izchillik muammosi ham yo'q). Bazada yo'q
   (eski) kod — default voronka. Boshqa voronkaga ko'chirish = boshqa voronka bosqichiga o'tkazish
   (`PATCH /status`, `POST /bulk-status`); audit: `status` + `pipeline` o'zgarishi va xulosa "Lid voronkasi: SALES → HR".
2. `pipelineId` (id yoki kod, registrsiz; `all` — hamma ko'rinadigan voronka) — ro'yxat, kanban, filtr, hisoblagichlar.
   Berilmasa — default (Sotuv) voronka. Rolga ko'rinmaydigan aniq voronka — 404 `leadPipeline.notFound`;
   noma'lum — 400.
3. Ko'rinish: `visible_roles` da yo'q rol uchun voronka bosqichlari **LeadScope** dan chiqariladi (ro'yxat, kanban,
   karta, qidiruv, lenta). SUPER_ADMIN hammasini ko'radi. SALES_MANAGER — faqat `visible_roles` ruxsat bersa, va faqat
   o'ziga biriktirilganlar (avvalgidek). Yashirin voronka bosqichiga o'tkazish / yaratish — 403 `lead.pipeline.forbidden`.
4. Sotuv hisobotlari faqat `counts_in_sales = true` voronkalar lidlarini sanaydi: `/api/analytics/overview` (voronka,
   konversiya), `/sources`, `/leads-by-ad`, `/leads-by-utm`, `/staff?role=SALES` (sotuv KPI), direktor dashboardi,
   eski `/api/dashboard` (`newOrders`), deprecated staff analitikasi. `/sources`, `/leads-by-ad`, `/leads-by-utm` —
   ixtiyoriy `pipelineId` (masalan HR hisobotini alohida ko'rish).
5. Sotuvga kirmaydigan voronka lidini o'quvchiga aylantirib bo'lmaydi — 400 `lead.pipeline.convertNotAllowed`.
6. Meta: forma voronkasi (`pipelineId`, standart — default). Yangi lid voronkaning birinchi bosqichiga tushadi
   (`defaultStageCode` shu voronkada bo'lsa — u; boshqa voronkada bo'lsa — saqlashda 400
   `meta.form.stagePipelineMismatch`, ingestda birinchi bosqich). `HR` turidagi forma endi lid yaratadi — HR voronkasiga
   (HR voronkasi yo'q bo'lsa avvalgidek o'tkazib yuboriladi). Telefon dublikati faqat shu voronkadagi ochiq lid bilan.
7. Rad etish sababi `pipelineId` bilan — faqat shu voronka uchun; boshqasida 400 `leadRejectReason.pipelineMismatch`.
   Vazifa qoidasi bosqich bo'yicha (`requires_task`) — HR bosqichlari uchun ham ishlaydi.
8. Sayt lidi (`POST /api/leads/public`) — UTM: aniq maydonlar (camelCase yoki snake_case), bo'lmasa `landingUrl`
   so'rov qatoridan; klik ID — `clickId` / `fbclid` / `gclid` yoki landing dagi `fbclid, gclid, yclid, ttclid, msclkid`.
   Chegaralar: UTM / klik ID 255, URL 2048 (`lead.utm.tooLong`); `landingUrl` faqat http(s) — 400
   `lead.utm.urlInvalid`; yaroqsiz `referrer` jimgina tashlanadi; `firstSeenAt` ISO-8601 (zonali yoki Toshkent),
   kelajak — hozirga. Logga faqat id, UTM, landing host va klik ID bor-yo'qligi yoziladi.

**Yangi va o'zgargan endpointlar**

| Metod | Yo'l | Rol | Izoh |
|---|---|---|---|
| GET | `/api/lead-pipelines?all=` | SA, ADMIN, SH, SM | `controller/LeadPipelineController.java`. Rolga ko'rinadigan faol voronkalar: `{id, code, name, nameUz, nameRu, nameEn, sortOrder, isDefault, active, countsInSales, visibleRoles[], leads, stages[] {id, code, name, color, sortOrder, kind, category, isActive, requiresTask, leads}}`. Sonlar — so'rovchi doirasida (SM — o'z lidlari). `all=true` — nofaollari bilan, faqat SA/ADMIN (aks holda 403 `leadPipeline.allForbidden`) |
| POST | `/api/lead-pipelines` | SA, ADMIN | `{code, nameUz, nameRu, nameEn, sortOrder, isDefault, active, countsInSales, visibleRoles[]}`; kod `[A-Z][A-Z0-9_]{1,49}`; rollar SA/ADMIN/SH/SM (SA doim qo'shiladi). Audit |
| PUT | `/api/lead-pipelines/{id}` | SA, ADMIN | Qisman (null — tegilmaydi); kod o'zgarmaydi. Default voronkani o'chirish / default belgisini olib tashlash — 400. Audit |
| GET | `/api/lead-stages?pipelineId=` | (avvalgidek) | Voronka bosqichlari; javobga `pipelineId, pipelineCode`. POST/PUT `pipelineId` (yaratishda standart — default); mavjud bosqich voronkasi faqat lidi yo'q, tizimiy bo'lmagan bosqichda o'zgaradi |
| GET | `/api/leads?pipelineId=&utmSource=&utmCampaign=&utmContent=` | (avvalgidek) | `LeadFilter` ga; UTM — vergul yoki takroriy parametr, `none` — UTM siz |
| GET | `/api/leads/kanban-stats?pipelineId=` | (avvalgidek) | Ustunlar — shu voronka bosqichlari; javobga `pipelineId` |
| GET | `/api/leads/stats?pipelineId=`, `/api/leads/stats/without-task?pipelineId=` | (avvalgidek) | Hisoblagichlar voronka bo'yicha |
| POST | `/api/leads` | (avvalgidek) | `LeadCreateRequest.pipelineId` — shu voronkaning birinchi bosqichi (yoki berilgan `status` shu voronkadan, aks holda 400 `lead.pipeline.stageMismatch`) |
| POST | `/api/leads/public` | ochiq | Yangi maydonlar: `utmSource, utmMedium, utmCampaign, utmContent, utmTerm, clickId, fbclid, gclid, landingUrl, referrer, firstSeenAt` (snake_case ham: `utm_source`, `landing_url`, `referer` ...) |
| GET | `/api/leads`, `/api/leads/{id}` (javob) | — | `LeadResponse` ga: `pipelineId, pipelineCode, utmSource, utmMedium, utmCampaign, utmContent, utmTerm, clickId, landingUrl, referrer, firstSeenAt` |
| GET | `/api/leads/utm-options?pipelineId=` | lid rollari | `{sources[], mediums[], campaigns[], contents[] {value, leads}, withoutUtm}` — lid soni bo'yicha kamayish; doira va voronka ro'yxat bilan bir xil |
| GET | `/api/leads/reject-reasons?pipelineId=` | (avvalgidek) | Shu voronka va umumiy (voronkasiz) sabablar. POST/PATCH: `pipelineId`, `clearPipeline` |
| GET | `/api/utm-links?archived=` | SA, ADMIN, SH | `controller/UtmLinkController.java`. `[{id, name, baseUrl, utmSource, utmMedium, utmCampaign, utmContent, utmTerm, url, leads, archived, createdById, createdByName, createdAt, updatedAt}]`. `url` — tayyor havola (RFC 3986 encoding, bazadagi boshqa parametrlar va `#fragment` saqlanadi, eski `utm_*` almashtiriladi). `leads` — shu UTM to'plami (registrsiz) bilan kelgan lidlar (barcha voronkalar) |
| GET | `/api/utm-links/{id}` | SA, ADMIN, SH | Bitta havola |
| POST | `/api/utm-links` | SA, ADMIN, SH | `{name, baseUrl, utmSource, utmMedium, utmCampaign, utmContent?, utmTerm?, archived?}`; `utmContent` — kreativ nomi. Xatolar: `utmLink.duplicate`, `utmLink.baseUrl.invalid`, `utmLink.value.required/tooLong`, `utmLink.name.required/tooLong`. Audit |
| PATCH | `/api/utm-links/{id}` | SA, ADMIN, SH | Qisman; bo'sh `utmContent/utmTerm` — tozalash; `archived` — arxivlash (o'chirish yo'q). Audit (`url` o'zgarishi) |
| GET | `/api/analytics/leads-by-utm?from=&to=&groupBy=campaign\|content\|source&pipelineId=` | SA, ADMIN, SH | `controller/AnalyticsController.java` → `SourceAnalyticsService.leadsByUtm`. Kogorta: davrda yaratilgan, Meta bo'lmagan, importsiz lidlar — UTM bor yoki manba WEBSITE. `{from, to, groupBy, pipelineId, total, rows[] {key, source, campaign, leads, converted, paid, revenue, conversionPercent, paidPercent}}`; guruh qiymati registrsiz, UTM siz — `NONE` oxirida. Davr qoidasi `/sources` bilan bir xil; noto'g'ri `groupBy` — 400 `analytics.utm.groupBy.invalid` |
| GET | `/api/analytics/sources?pipelineId=`, `/api/analytics/leads-by-ad?pipelineId=` | (avvalgidek) | Standart — faqat sotuv voronkalari; `pipelineId` — aniq voronka |
| PUT | `/api/meta/forms/{formId}` | SA, ADMIN | `MetaFormSettingsRequest.pipelineId`, `clearPipeline`; `MetaFormDto` ga `pipelineId` (sozlanmagan bo'lsa default id), `pipelineCode`, `pipelineDefault` |

**Testlar**: `security/LeadPipelineTest` (10), `security/LeadUtmAttributionTest` (5),
`security/MigrationV101Test` (1, faqat pgtest).

## Yangilanishlar (2026-12-14): ko'chirilgan davr (V100), o'tgan sana bilan muzlatish, muzlatish sanasini o'zgartirish, ko'chirilgan davr ta'miri

**Xato.** Guruhga ko'chirishda (transfer) joriy davr yangi SG ga yozilmasdi. Qarz `TRANSFER_IN` bo'lib o'tardi,
langar esa davom ettirilardi (`continuedAnchor`), lekin yangi SG da `billing_periods` = 0 bo'lardi. Natijada:
- muzlatish qaytarim yozmasdi (prod: SG 551 — 541 935, SG 483 — 186 667 yo'qolgan);
- planned-end oxirgi davrni topmasdi (`NO_PERIOD`);
- langarni davr ichiga surib, davrni ikkinchi marta hisoblash mumkin edi (`earliestAnchor` = MIN).

**Ko'chirilgan davr (V100, `billing_periods.carried_from_period_id`, `carried_tx_id`).**
- Transferda (va `REPAIR_MANUAL_TRANSFER` ning REANCHOR rejimida) manba SG ning ko'chirish kunidagi davri
  (CHARGED / PARTIALLY_REFUNDED, qaytarilmagan qismi bor) yangi SG ga **yangi qator** bo'lib yoziladi.
  Qatorda o'sha chegaralar, summa va `refunded_amount` bo'ladi; manba davrga havola va `TRANSFER_IN` ga havola yoziladi.
- Ledger o'zgarmaydi: `charge_tx_id = NULL`, charge — mavjud `TRANSFER_IN`. Shuning uchun oylik, KPI, collections,
  retention va qoplash hisobotlari (`charge_tx_id IS NOT NULL` filtri) ko'chirilgan qatorni ikki marta sanamaydi.
- Ikki marta ko'chirilganda zanjir saqlanadi: C ning qatori → B ning ko'chirilgan qatori → A ning davri.
- Qator yozilmaydigan holatlar:
  - yangi SG da shu boshli davr bor (UNIQUE);
  - yangi SG ning o'z (qaytarilmagan) davri shu kunlarni qoplaydi.
- Ta'siri:
  - **muzlatish** ko'chirilgan qatordan proporsional qaytaradi. `PERIOD_REFUND.related_tx_id` faqat `TRANSFER_IN`
    manfiy (qarz) bo'lsa unga bog'lanadi, aks holda `NULL`;
  - **planned-end** — yozilgan oxirgi davr ko'chirilgan qator bo'lishi mumkin; faqat qaytarim (qo'shimcha charge
    yo'q);
  - **langar** — davr ichiga surish `409 billing.anchor.overlap`;
  - **guruhdan chiqish** — o'zgarmagan, qaytarim yo'q (§13 #3).

**`POST /api/students/{id}/freeze` va `/freeze/preview`** — body'ga ixtiyoriy `frozenFrom` (LocalDate) qo'shildi.
- Qaytarim shu sanadan hisoblanadi.
- Faqat SUPER_ADMIN / ADMIN (`403 freeze.frozenFrom.forbidden`), `note` majburiy (`400 freeze.frozenFrom.noteRequired`).
- Sana ≤ bugun, bugundan ko'pi bilan **31** kun oldin (`freeze.date.tooOld`), `join_date` dan oldin emas
  (`freeze.date.beforeJoin`), oxirgi billable davomatdan oldin emas (`freeze.date.beforeAttendance`).
- `freezeDate` ham berilsa, ikkalasi teng bo'lishi shart (`400 freeze.date.conflict`).
- Eski `freezeDate` (30 kun, izohsiz) o'zgarmadi.

**`POST /api/students/{id}/freeze-date/preview`, `PATCH /api/students/{id}/freeze-date`** (yangi; SUPER_ADMIN / ADMIN).
- Body (`FreezeDateChangeRequest`): `{studentGroupId | groupId, frozenFrom, note}`.
- Allaqachon muzlatilgan yozilmaning muzlatish sanasini o'zgartiradi: eski muzlatish qaytarimlari `REVERSAL` bilan
  bekor qilinadi, yangi sanadan `PERIOD_REFUND` yoziladi. Davr holati va `frozen_from` / `exit_date` / `leave_date`
  yangilanadi, tarix sababi `FREEZE_DATE_CHANGED`.
- Javob (`FreezeDateDtos.Result`):
  - `applied`, `oldFrozenFrom`, `newFrozenFrom`;
  - `periods[]` — `{periodId, start, end, amount, carried, oldRefund, newRefund, diff}`;
  - `oldRefundTotal`, `newRefundTotal`, `refundDiff`;
  - `balanceBefore`, `balanceAfter`, `debtAfter`, `statusAfter`.
- Preview = apply (hech narsa yozilmaydi).
- Xatolar:
  - `409 freeze.dateChange.notFrozen`;
  - `400 freeze.dateChange.dateRequired`;
  - `400 freeze.dateChange.same`;
  - sana qoidalari `frozenFrom` bilan bir xil;
  - `409 freeze.dateChange.unbilled` — sana kechroqqa surilsa va oraliqdagi kunlar hisoblanmagan bo'lsa.
- Audit: `UPDATE Student`, `changes`: `frozenFrom`, `refundAmount`, izoh, balans, qarz.

**`GET /api/admin/repair/transfer-carried-periods`** (dryRun) **va `POST ...?dryRun=true|false`** (SUPER_ADMIN; body
ixtiyoriy `{studentGroupIds: [...]}`) — V100 dan oldingi yozilmalar ta'miri.
- Qirralar:
  - `LEDGER` — `TRANSFER_IN` → `TRANSFER_OUT`, manba TRANSFERRED bilan chiqqan;
  - `LINK` — `enrollment_transfer_links`;
  - `SIGNATURE` — bo'sh link: o'sha o'quvchi, ≤ 7 kun, langar = manba davr oxiri + 1.
- Zanjir 5 qadamgacha kuzatiladi.
- Har qatorda:
  - manba SG / davr (`sourcePeriodId`, `periodStart`, `periodEnd`, `periodAmount`, `periodRefunded`, `chainDepth`);
  - `TRANSFER_IN` (id, summa, sana);
  - holat (`ACTIVE` / `FROZEN` / `CLOSED`), `frozenFrom`, `leaveDate`;
  - `action`:
    - `CARRY` — faqat qator yoziladi;
    - `CARRY_FREEZE_REFUND` — muzlatilgan: `PERIOD_REFUND` `frozen_from` sanasida;
    - `CARRY_RECALC` — faol, planned-end / guruh tugashi davr ichida;
  - `expectedRefund`, `balanceBefore` / `balanceAfter`;
  - `status` (`APPLIED` / `SKIPPED` / `FAILED`), `reasonCode`: `REPAIRED`, `NOT_AFFECTED`, `OWN_PERIOD_OVERLAP`,
    `BILLING_HOLD`, `START_TAKEN`, `NO_TRANSFER`, `NOT_FOUND`;
  - `carriedPeriodId`.
- dryRun aynan apply kodi + ROLLBACK. Apply har yozilma uchun alohida tranzaksiyada va idempotent (qayta — `REPAIRED`).
- Kassa / to'lovlarga tegilmaydi.
- Audit: `REPAIR_TRANSFER_CARRY` (`applied`, `totalRefund`, yozilmalar ro'yxati).
- Prod uchun faqat o'qiydigan SQL: `docs/ops/transfer-carried-periods.sql`. Ustunlar: raqam, ism, guruh, `TRANSFER_IN`,
  langar, `frozen_from` / `leave_date`, kutilgan qaytarim, hozirgi / yangi balans, izoh.

## Yangilanishlar (2026-12-13, 4-qism): deyarli har bir API audit qilinadi — umumiy HTTP audit qatlami, `/api/audit` filtrlari, facets, eksport (V99)

**Qamrov (diagnoz, o'zgarishdan oldin).** 577 endpoint, ulardan 277 tasi o'zgartiruvchi (POST/PUT/PATCH/DELETE).
`@Audited` bilan faqat 102 tasi (≈ 37 %) qamralgan edi, `changes` (eski → yangi) esa 28 metodda yozilardi.
Butunlay auditsiz qolgan modullar: calls (15), admin/billing (9), teachers (8), meta (7), homework (6), parents (6),
bonus-penalties (5), chat (4), akademik ma'lumotnomalar (classes / sections / subjects / timetable / classrooms /
courses / study-levels / holidays / salary-rules / promotions), cash-categories, expenses (2 yo'l).
To'lov (`POST /api/payments`) yozuvida summa / usul / chek tafsiloti yo'q edi.
Eksport / yuklab olish GET'lari (15 ta) umuman audit qilinmasdi: o'quvchi, o'qituvchi, lid eksporti, kassa
eksporti, shartnoma PDF / print, import shablonlari, billing migratsiya xlsx.

**Hozir:**
- O'zgartiruvchi so'rovlarning 254 / 277 tasi (≈ 92 %) avtomatik yoziladi. Qolgan 23 tasi ataylab istisno
  qilingan (pastda).
- Barcha eksport GET'lari `action = EXPORT` bilan yoziladi.
- `changes` quyidagi amallarda yoziladi:
  - to'lov qabul / bekor / qaytarish;
  - kassa kirim / chiqim / o'tkazma / topshirish (topshirish, qabul, rad);
  - xarajat;
  - oylik tasdiq / to'lov, bonus / jarima;
  - guruh yaratish / tahrirlash (jadval va tugash sanasi bilan) / o'chirish;
  - o'quvchi yaratish / tahrirlash / o'chirish;
  - davomat (har o'quvchi bo'yicha eski → yangi holat);
  - foydalanuvchi yaratish / tahrirlash / rol / faollik;
  - sozlamalar;
  - lid bosqichlari (yaratish / tahrir / o'chirish) va rad etish sabablari;
  - kitob sotuvi (chek, xaridor, savat, to'lov qismlari).

**Mexanizm** (`audit/`):
- `HttpAuditFilter` uchala xavfsizlik zanjirining (admin, `/api/app/**`, qo'ng'iroq qurilmasi) ichida turadi,
  autentifikatsiyadan keyin. Shuning uchun foydalanuvchi ma'lum bo'ladi, URL qoidasi rad etgan 403 ham yoziladi.
- So'rov davomida `@Audited` yozuvlari `HttpAuditScope` ga yig'iladi. Bunday yozuv bo'lsa, HTTP maydonlari
  o'shanga qo'shiladi va alohida HTTP yozuvi yaratilmaydi (dublikat yo'q).
- `@Audited` yozuvi bo'lmasa, `source = HTTP` yozuvi yaratiladi:
  - modul va amal metod hamda yo'ldan aniqlanadi (`HttpAuditClassifier`);
  - obyekt (`entityType` / `entityId`) yo'ldagi oxirgi raqamli o'zgaruvchidan olinadi;
  - `summary` = `"POST /api/x/{id} — 201"`.
- Muvaffaqiyatsiz so'rovlar (4xx / 5xx) `success = false` bilan yoziladi. Xato kodi va xabari `request_summary.error`
  ga tushadi; `@Valid` xatosida kod `validation` bo'ladi va maydon nomlari keltiriladi.
- **401 yozilmaydi** (muddati o'tgan token, anonim skanerlar).
- Yozuv **asinxron, alohida tranzaksiyada** saqlanadi (`AuditRecorder`, `@Async` + `REQUIRES_NEW`).
  Tayyorlashdagi har qanday xato yutiladi va faqat metod, yo'l va xato turi bilan log qilinadi. So'rov buzilmaydi.

**`request_summary`** (JSON, ≤ `app.audit.summary-max-bytes` = 2048 bayt) tarkibi:
- `{params, body, files, error}`. Sig'masa, qiymatlar qisqartiriladi, oxirida faqat kalitlar qoladi.
- Maskalanadi (`***`):
  - `password`, `token`, `secret`, `otp`, `passport`, `authorization`, `apiKey`, `cardNumber`, `cvv`, `pinfl`,
    `initData`, `signature`, `cookie`, `session`, `credential`;
  - aniq nomlar: `pin`, `code`, `card`, `pan`, `hash`, `key`;
  - `…Pin` / `…SmsCode` bilan tugaydigan nomlar;
  - JWT (`eyJ…`) yoki `Bearer …` ko'rinishidagi istalgan qiymat.
- Domen kodlari (`stageCode`, `categoryCode`) ochiq qoladi.
- Fayl yuklashda faqat maydon, fayl nomi va hajmi yoziladi; mazmuni o'qilmaydi.

**Istisnolar** (`app.audit.exclude-paths`; `"GET /yo'l"` ko'rinishida metod bilan ham berish mumkin):

| Yo'l | Sabab |
|---|---|
| `/api/calls/app/sync`, `/heartbeat`, `/requests/*/ack`, `/calls/*/recording` | Qo'ng'iroq qurilmasi har bir necha daqiqada chaqiradi. Natija o'z jadvallarida (`call_sync_runs`, `calls`) |
| `/api/meta/webhook`, `/api/telegram/webhook` | Tashqi tizim chaqiradi, foydalanuvchi yo'q. Lid / xabar o'z jadvalida |
| `/api/auth/refresh`, `/api/app/auth` | Har sahifa ochilganda yoki token yangilanganda. Muvaffaqiyatsiz login esa `LOGIN_FAILED` sifatida yoziladi |
| `/api/notices/*/read`, `/read-all`, `/api/notifications/*/read`, `/read-all`, `/api/app/notices/*/read`, `/api/app/chats/*/read` | "O'qildi" belgisi — ko'p va ahamiyatsiz |
| `/api/users/me/onboarding/**` | UI yo'riqnomasi holati |
| `/api/payments/preview`, `/students/*/freeze/preview`, `/groups/*/promote/preview`, `/leads/import/preview`, `/students/import/validate`, `/exams/*/calculate-payment`, `/admin/billing/held/*/preview` | Faqat hisob-kitob, hech narsa o'zgarmaydi (POST — body uchun) |
| `GET /api/files/**`, `GET /api/calls/download/**`, `GET /api/calls/version` | Rasm / APK statikasi |

Eksport sifatida yoziladigan GET'lar (`app.audit.export-paths`): `/api/**/export`, `/api/**/export/**`,
`/api/**/*.xlsx|*.csv|*.pdf`, `/api/**/pdf`, `/print`, `/excel`, `/download`, `/api/import/template/**`,
`/api/students/import/template`.

**Migratsiya** `V99__audit_http_layer.sql` (V98 dan keyin, qo'lda, idempotent, `BEGIN/COMMIT`):
- `audit_logs` ga `source VARCHAR(20)`, `module VARCHAR(40)`, `http_method VARCHAR(10)`, `path VARCHAR(255)`,
  `status_code INT`, `success BOOLEAN`, `duration_ms BIGINT`, `request_summary TEXT` qo'shiladi (`IF NOT EXISTS`).
- Indekslar: `created_at`, `user_id`, `(entity_type, entity_id)`, `action`, `module`, `success`, `source`, hamda
  qisman `(created_at) WHERE source = 'HTTP'` (retention uchun).
- Eski yozuvlar o'zgarmaydi: `source / module / success = NULL`. API ularni mos ravishda `ANNOTATION`,
  `entityType` dan olingan modul va `true` deb ko'rsatadi.

**Saqlash muddati** (`AuditRetentionJob`, har kuni 03:30):
- `source = HTTP` yozuvlari `app.audit.http-retention-days` (standart 365, `0` — o'chmaydi) dan eski bo'lsa o'chiriladi.
- ANNOTATION yozuvlari (2026-12-13 dan; avval Q14: 180 / 365):
  - oddiylari `app.audit.retention-days` = **365** (`APP_AUDIT_RETENTION_DAYS`);
  - moliyaviylari `app.audit.financial-retention-days` = **0 — abadiy** (`APP_AUDIT_FINANCIAL_RETENTION_DAYS`).
    Moliyaviy deganda amal `PAYMENT / PAYMENT_CANCEL / REFUND` yoki obyekt `Payment, Payroll, CashRegister,
    CashTransaction, CashHandover, Balance, BonusPenalty, SalaryRule, Expense, Income, ExamRegistration,
    BookSale, BookReceipt` tushuniladi.
- HTTP yozuvlariga oddiy / moliyaviy qoidalar tegmaydi, ular faqat `http-retention-days` bo'yicha o'chadi.

**Endpointlar** (`controller/AuditLogController.java`; `/api/audit` = `/api/audit-logs`, eski yo'l saqlangan)

| Metod | Yo'l | Rol | Izoh |
|---|---|---|---|
| GET | `/api/audit` | SA | Filtrlar (hammasi ixtiyoriy). Ro'yxatlar ko'p qiymatli (`module=a&module=b`): ichida OR, o'zaro AND. Filtrlar: `module[]`, `action[]`, `userId[]`, `role[]`, `source` (ANNOTATION — eski NULL ham; HTTP), `httpMethod[]`, `success` (true — eski NULL ham), `statusCode`, `entityType`, `entityId`, `from` / `to` (`yyyy-MM-dd`), `q` (summary, obyekt nomi, login, yo'l). `page`, `size ≤ 200`. Yangidan eskiga |
| GET | `/api/audit/facets?from=&to=` | SA | Standart — oxirgi 30 kun; `from > to` → 400. `{from, to, modules[], actions[], users[], roles[], sources[], httpMethods[], success[]}`, har element `{value, label, count}`, soni bo'yicha kamayish. Modul eski yozuvlarda `entityType` dan olinadi |
| GET | `/api/audit/export?format=csv\|xlsx&<filtrlar>` | SA | CSV: UTF-8 BOM, `;` emas `,`, formula-injection himoyasi. XLSX — oqimli. Ko'pi bilan `app.audit.export-max-rows` (50 000) qator. O'zi ham `EXPORT` sifatida yoziladi |
| GET | `/api/audit/entity/{entityType}/{entityId}` | SA, ADMIN | Obyekt tarixi. Endi rad etilgan urinishlar (`success = false`) ko'rsatilmaydi |
| GET | `/api/audit/filters` | SA | Eski dropdown (actions, entityTypes) |

`AuditLogResponse` ga yangi maydonlar qo'shildi: `source`, `module`, `httpMethod`, `path`, `statusCode`,
`success`, `durationMs`, `request` (parse qilingan `request_summary`), `userAgent`.

**Xavf va kuzatuv:**
- **Hajm.** Kuniga ~2–5 ming o'zgartiruvchi so'rov bo'lsa: ~0.7–1.8 mln qator / yil, `request_summary` bilan
  ~1–2 KB / qator, ya'ni ~1–3 GB / yil. 365 kunlik retention buni chegaralaydi.
- **Asinxron navbat** (2026-12-13 dan chegaralangan). `AuditRecorder` o'z hovuzida ishlaydi:
  - `app.audit.async-core-threads` = 2, `async-max-threads` = 4, `async-queue-capacity` = 10000;
  - navbat to'lsa yozuv **tashlanadi** — so'rov kutmaydi va buzilmaydi;
  - tashlangan yozuvlar `crm.audit.records.dropped` (actuator metrikasi) da sanaladi, WARN log ≤ 1 marta / 10 s
    (sirsiz, faqat sonlar);
  - navbat hajmi — `crm.audit.queue.size`.
  Spring `Executor` bean'i emas: Boot'ning umumiy `applicationTaskExecutor` i o'zgarmaydi.
- **Indekslar.** Katta prod jadvalda indekslarni `CREATE INDEX CONCURRENTLY` bilan (tranzaksiyasiz) yaratish
  mumkin. Variant V99 izohlarida berilgan.

**Muzlatilganlarda "Muddati o'tgan" (diagnoz, kod o'zgarmagan).**
- Qaysi holat chiqishi `BillingStatusService.displayStatus` da hal bo'ladi: qarz har doim FROZEN dan ustun turadi.
- Muzlatishdan keyingi davrlar hisoblanmaydi:
  - `AccrualCalculator.isAccruable` — `frozenFrom != null` bo'lsa `false`;
  - muzlatishda keyingi davrlar `PERIOD_REFUND` bilan qaytariladi.
- Demak OVERDUE — muzlatishdan oldingi haqiqiy qarz yoki boshqa (yopilgan) guruhdagi qarz.
- Prod uchun faqat o'qiydigan tekshiruv: [docs/ops/frozen-overdue-diag.sql](../ops/frozen-overdue-diag.sql).
  3- va 5-so'rovlar "xato signali" bo'lib, bo'sh chiqishi kerak.

## Yangilanishlar (2026-12-13, 3-qism): Meta lidlari — qaysi reklama (video) orqali kelgani (V98)

**Migratsiya** `V98__meta_ad_attribution.sql` (V97 dan keyin, qo'lda, idempotent):
`leads.meta_ad_id / meta_ad_name / meta_adset_id / meta_adset_name / meta_campaign_id / meta_campaign_name /
meta_platform / meta_is_organic / meta_attribution_status / meta_attributed_at` (+ `ad_id`, `campaign_id` indekslari);
yangi `meta_ads` jadvali — reklama nomlari keshi (`ad_id` PK, nomlar, `thumbnail_url`, `names_status`,
`thumbnail_status`, `*_checked_at`, `updated_at`). Mavjud lidlar o'zgarmaydi — to'ldirish backfill bilan.
Ruxsatlar bo'yicha yo'riqnoma: [docs/ops/meta-permissions.md](../ops/meta-permissions.md).

**Qoidalar** (`service/MetaAdAttributionService.java`):
1. Yangi lid (webhook → `MetaLeadProcessingService.processOne`): lid saqlangach `GET /{leadgen_id}?fields=ad_id,ad_name,
   adset_id,adset_name,campaign_id,campaign_name,form_id,platform,is_organic`. `ad_id` va `platform` ingest'da darhol yoziladi.
   Atributsiya xatosi lidga va event holatiga ta'sir qilmaydi.
2. Nomlar `ads_read` talab qiladi. Ruxsat xatosi (10 / 200–299) → avval System User tokeni bilan qayta; baribir
   bo'lmasa — faqat ID lar (`meta_attribution_status = IDS_ONLY`), nomlar keyin backfill bilan.
3. Kesh `meta_ads`: nomi ma'lum reklama uchun Graph'ga borilmaydi; "ruxsat yo'q" natijasi 24 soat eslab qolinadi
   (`meta.attribution-negative-cache-hours`). Creative rasmi (`creative{thumbnail_url}`) — reklama bo'yicha bir marta.
4. Status: `FULL` (nomlar bilan), `IDS_ONLY`, `NOT_FOUND` (Graph'da lid yo'q: 100/33, 803), `ERROR`; `null` — urinilmagan.
5. Chegara (4/17/32/613/80000–80014): `backoff × 2ⁿ` kutib `max-retries` marta qayta; tugamasa backfill to'xtaydi.
6. Token / sir logga, javobga, bazaga yozilmaydi (token faqat `Authorization` sarlavhasida).

**Yangi va o'zgargan endpointlar**

| Metod | Yo'l | Rol | Izoh |
|---|---|---|---|
| POST | `/api/admin/meta/backfill-ad-attribution?dryRun=true&onlyMissing=true&limit=` | SA | `controller/MetaAttributionController.java`. `limit` standart 200. `remaining` (2026-12-13 tuzatildi; avval limit tugasa doim 0 edi) — `onlyMissing` shartiga mos va hali urinilmagan (`meta_attributed_at IS NULL`) lidlar soni: apply'da yozilgandan keyin bazadan, dryRun'da — shu partiyadan keyin qoladiganlar. Partiya: avval urinilmaganlar, keyin eng eski urinish. `dryRun` (standart) — Graph o'qiladi, bazaga yozilmaydi. Javob `BackfillReport {dryRun, onlyMissing, candidates, processed, updated, noPermission, notFound, errors, graphCalls, cacheHits, stoppedByRateLimit, remaining, rows[≤100] {leadId, leadgenId, outcome: UPDATED/IDS_ONLY/NOT_FOUND/ERROR, adId, adName, campaignName, message}}` |
| GET | `/api/admin/meta/permissions` | SA | System User tokeni ruxsatlari (`/me/permissions`): `{checked, error, permissions[] {permission, status: granted/declined/missing, required, purpose}, canReadLeads, canReadAdNames}` |
| GET | `/api/leads/ad-options` | SA, ADMIN, SALES_HEAD, SALES_MANAGER | `controller/LeadController.java`. `{ads[] {adId, adName, adsetId, adsetName, campaignId, campaignName, thumbnailUrl, leads}, campaigns[] {campaignId, campaignName, leads}, withoutAd}` — lid soni bo'yicha kamayish; doira ro'yxat bilan bir xil (SALES_MANAGER — o'z lidlari); nom lid ustunidan, bo'lmasa keshdan |
| GET | `/api/leads?ads=&campaigns=` | (avvalgidek) | `LeadFilter.ads[]`, `campaigns[]` — vergul yoki takroriy parametr; `none` — reklamasiz / kampaniyasiz (organik va qo'lda yaratilgan lidlar ham). Boshqa filtrlar bilan AND |
| GET | `/api/leads`, `/api/leads/{id}` (javob) | — | `LeadResponse` ga: `metaAdId, metaAdName, metaAdsetId, metaAdsetName, metaCampaignId, metaCampaignName, metaPlatform, metaIsOrganic, metaAttributionStatus` (Meta bo'lmagan lidda `null`) |
| GET | `/api/analytics/leads-by-ad?from=&to=` | SA, ADMIN | `controller/AnalyticsController.java` → `SourceAnalyticsService.leadsByAd`. Davrda yaratilgan Meta lidlari (`meta_leadgen_id` bor) `ad_id` bo'yicha: `{from, to, total, rows[] {key (ad_id yoki NONE), adName, adsetName, campaignId, campaignName, thumbnailUrl, leads, converted, paid, revenue, conversionPercent, paidPercent}}`. `converted` — o'quvchiga aylangan; `paid` — kamida bitta PAID (cash > 0) to'lov; davr va 400 qoidasi `/sources` bilan bir xil; `NONE` oxirida |

**Sozlamalar** (`meta.*`, ixtiyoriy): `attribution-negative-cache-hours` (24), `attribution-max-retries` (3),
`attribution-backoff-ms` (2000), `attribution-request-delay-ms` (200), `attribution-backfill-limit` (200 — 2026-12-13 dan; avval 500, bitta so'rov nginx 60 s dan oshardi).

**Testlar**: `service/MetaAdAttributionTest` (6) — Graph `@MockBean`.

## Yangilanishlar (2026-12-13, 2-qism): o'qishni guruh tugashidan oldin tugatish (V97)

O'quvchi guruh tugashidan oldin ketadi. Misol: to'lov kuni har oyning 5-i, o'quvchi 15.01 da tugatadi.
Ilgari 05.01 da to'liq oylik yozilardi. Endi 05.01–15.01 darslari × dars narxi yoziladi, yoki qo'lda belgilangan summa.
Shu formula guruh `end_date` (V81) uchun ham ishlaydi: ikkalasi bitta funksiyada (`billing/AccrualCalculator.java:216 periodCharge`).

**Migratsiya V97** (`db/migration/V97__student_group_planned_end.sql`, qo'lda, V96 dan keyin, idempotent):

- `student_groups.planned_end_date` — oxirgi o'qish kuni.
- `student_groups.planned_end_amount` — oxirgi davr summasi qo'lda.
- `student_groups.planned_end_comment` — izoh.
- `billing_periods.manual_amount` — `BOOLEAN NOT NULL DEFAULT FALSE`.
- CHECK `ck_student_groups_planned_end_amount`: summa ≥ 0 va faqat sana bilan.
- Partial indeks `idx_student_groups_planned_end`.
- Mavjud yozuvlar o'zgarmaydi.

**Qoidalar**

| # | Qoida |
|---|---|
| 1 | Samarali tugash `E = min(planned_end_date, groups.end_date)`. `E` kuni yoki keyin boshlanadigan davr ochilmaydi (R3 bilan bir xil). |
| 2 | `period_start ≤ E < period_end` bo'lsa, oxirgi davr summasi = `min(c, darsNarxi × darslar[period_start, E])`. Langar panjarasidagi `period_end` o'zgarmaydi (zanjir, muzlatish, re-anchor uchun). Hisoblangan oraliq preview'da `billedUntil`. |
| 3 | Darslar guruh jadvali bo'yicha (`GroupScheduleService.isLessonDay`). Bayramlar, CANCELLED va MOVED (asl kun) chiqariladi; EXTRA va MOVED (yangi kun) qo'shiladi. Jadvalsiz guruhda oxirgi davr to'liq `c` bo'ladi. |
| 4 | Dars narxi: `student_groups.lesson_price > 0` bo'lsa `uzs(lesson_price × (100 − d) / 100)`, aks holda `uzs(c / billing.lessons_per_month)` (standart 12). `c` — chegirmali oylik. Yaxlitlash: butun so'm, HALF_UP. |
| 5 | Qo'lda summa (SA/ADMIN, izoh majburiy, `0 ≤ summa ≤ c`) darslar hisobining o'rniga yoziladi. `billing_periods.manual_amount = true`. |
| 6 | Davr allaqachon yozilgan bo'lsa, farq asl PERIOD_CHARGE ga bog'lanadi (`related_tx_id`, effective = davr boshi): kamaysa PERIOD_REFUND, oshsa PERIOD_CHARGE. Davr `amount` yangilanadi, holati CHARGED qoladi (V81 qayta hisobi bilan bir xil). To'lovlar va kassaga tegilmaydi. |
| 7 | `planned_end_date` kuni yozilma yopiladi: `is_active = false`, `leave_date = exit_date = sana`, `exit_reason_code = GRADUATED` ("Bitirdi"), `exit_notes = izoh`, status tarixiga yozuv qo'shiladi. Sana bugun yoki o'tgan bo'lsa PATCH ichida yopiladi, aks holda kunlik billing job'da (`BillingJobService`, accrual'dan keyin). Ortiqcha to'lov balansda qoladi. |
| 8 | Bekor qilish (`date: null`): maydonlar tozalanadi, yozilgan oxirgi davr to'liq `c` ga qaytariladi (PERIOD_CHARGE farq). |
| 9 | Cheklovlar: faqat faol va muzlatilmagan yozilma (aks holda 409 `plannedEnd.notActive`). `sana ≥ join_date`, `sana ≤ groups.end_date`, `sana ≥` oxirgi yozilgan davr boshi (400). Muzlatilgan yozilmani job yopmaydi. |
| 10 | Guruh tugash sanasida yozilmalar avtomatik yopilmaydi (avvalgi qoida). Faqat summa shu qoida bo'yicha hisoblanadi. |

**Endpointlar** (`controller/StudentController.java`, SA/ADMIN)

| Metod | Yo'l | Tavsif |
|---|---|---|
| GET | `/api/students/{id}/groups/{enrollmentId}/planned-end/preview?date=&manualAmount=` | Dry-run, hech narsa yozmaydi. Javob: `lastPeriod`, `recalculated` (yozilgan davrlar farqi), `plannedPeriods` (bugungacha yoziladigan davrlar), `balanceBefore/After`, `closesNow`, `warnings`. `lastPeriod` maydonlari: `start`, `end`, `billedUntil`, `lessonDays[]`, `lessons`, `lessonPrice`, `lessonPriceSource`, `fullAmount`, `byLessons`, `manualAmount`, `newAmount`, `currentAmount`, `diff`, `action` (REFUND / CHARGE / NONE / PLANNED). `warnings`: PER_LESSON, TRIAL, NO_SCHEDULE, GROUP_ENDS_EARLIER, NO_PERIOD. `date` berilmasa — bekor qilish preview'i. |
| PATCH | `/api/students/{id}/groups/{enrollmentId}/planned-end` | Tana `{date, manualAmount?, comment}`, `date: null` — bekor qilish. Javob: `recalculated`, `periods`, `closed`, `closedOn`, `balance`. Audit: UPDATE StudentGroup, `entityId` = o'quvchi, `entityLabel` = "F.I.Sh. — guruh". Changes: `plannedEndDate`, `manualAmount`, `comment`, `lastPeriod`, `lastPeriodAmount`, `lessons`, `lessonPrice`, `refundAmount`/`chargeAmount`, `exitDate`, `exitReasonCode`. |

Boshqa o'zgarishlar:

- `GET /api/students/{id}` va `GET /api/students/{id}/groups`: `GroupSummary` ga `plannedEndDate`, `plannedEndAmount`, `plannedEndComment` qo'shildi.
- `GET /api/groups/{id}/end-date-impact`: `ImpactRow` ga `plannedEndDate` va `effectiveEndDate` qo'shildi. `Recalc` ga `manual` va `endDate` qo'shildi.
- Keyingi to'lov sanasi va summasi, qarzdorlar, kutilayotgan to'lovlar va to'lov preview'i samarali tugashni hisobga oladi.

Xato kodlari: `plannedEnd.notActive` (409), `plannedEnd.beforeJoin`, `plannedEnd.afterGroupEnd`, `plannedEnd.beforeCurrentPeriod`,
`plannedEnd.comment.required`, `plannedEnd.manualAmount.negative|noDate|notMonthly|noPeriod|tooLarge` (400).

## Yangilanishlar (2026-12-13): chiqqan / muzlatilgan o'quvchilar sana bo'yicha, yozilma amallari audit tafsiloti

Migratsiya **yo'q** (sanalar hisoblanadi, saqlanmaydi; eski audit yozuvlari o'zgarmaydi, backfill yo'q). Testlar:
`billing/StudentExitDatesTest`, `billing/EnrollmentAuditTest`.

**Chiqish / muzlatish sanasi** (`service/StudentExitDates.java`, yagona qoida — `StudentSince` kabi; Java va Criteria
ko'rinishi bir joyda). Yozilma: **muzlatilgan** — `EnrollmentLifecycleService.isFrozen` (`frozen_from` bor yoki nofaol va
`exit_reason = 'FROZEN'`); **ochiq** — `is_active = true` yoki muzlatilgan; **chiqilgan** — qolganlari (ko'chirish,
sabab bilan chiqarish, muzlatilgandan keyin yakunlash — `closeFrozen`).

- **`leftAt`** — ochiq yozilmasi QOLMAGAN o'quvchida chiqilgan yozilmalarning oxirgisi (`leave_date ?? exit_date`, bir
  kunda — katta id). Aynan `StudentStatusService.derive` LEFT/GRADUATED/SUSPENDED ni chiqaradigan yozilma. Muzlatish
  sanasi **kirmaydi**; ochiq yozilma bor (faol yoki muzlatilgan) — `null`.
- **`frozenAt`** — hozir muzlatilgan yozilmalarning ENG KECHGI kuni (`frozen_from ?? leave_date ?? exit_date`) — o'quvchi
  FROZEN ga o'tgan kun. Boshqa guruhi faol bo'lsa ham to'ldiriladi ("Muzlatilganlar" sahifasi kabi); yo'q — `null`.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/students` | o'zgarmagan | Javobda yangi **`leftReason`** `{code, label}`, **`leftGroupName`**, **`frozenAt`**, **`frozenGroupName`**; **`leftAt`** endi yuqoridagi qoida (avval joriy guruhi yo'q o'quvchida oxirgi yopilgan yozilma — muzlatilgani ham; muzlatilgan o'quvchida muzlatish sanasi chiqardi). `lastGroup`, `exitReasonCode`, `exitReasonLabel` — avvalgidek (muzlatilgan ham). Yangi query **`leftFrom`**, **`leftTo`**, **`frozenFrom`**, **`frozenTo`** (`yyyy-MM-dd`, ikkala chegara KIRADI, boshqa filtrlar bilan VA); teskari oraliq — **400**. Saralash: **`status=LEFT` — `leftAt DESC`**, **`status=FROZEN` — `frozenAt DESC`** (sanasizlar oxirida, keyin `createdAt DESC, id DESC`); qolganlari — `createdAt DESC` |
| `GET /api/students/stats` | SA, A | Yangi query `leftFrom`, `leftTo`, `frozenFrom`, `frozenTo` (+ `sinceFrom/sinceTo`) — barcha kartalar shu o'quvchilar bo'yicha (ro'yxat filtri bilan bir xil); teskari oraliq — 400 |
| `GET /api/students/left` | o'zgarmagan | Yangi query `leftFrom`, `leftTo` — `leaveDate` bo'yicha (chegaralar kiradi, teskari — 400). Qator yozilmasi endi `StudentExitDates.lastLeft` (`leaveDate` = ro'yxatdagi `leftAt`); u yo'q bo'lsa (eski / nomuvofiq ma'lumot) — avvalgidek oxirgi yopilgan |
| `GET /api/students/frozen` | SA, A, ACC | Yangi query `frozenFrom`, `frozenTo` — o'quvchi qatoridagi `frozenDate` bo'yicha (= ro'yxatdagi `frozenAt`; muzlatilgan yozilmasiz eski qatorda — avvalgi zaxira sana). Chegaralar kiradi, teskari — 400 |

> Diagnoz: o'quvchi holati — `billing/StudentStatusService.derive` (faol yozilma → ACTIVE; faol yo'q, muzlatilgan bor →
> FROZEN; ochiq yo'q → oxirgi yopilgan (muzlatilmagan) yozilma sababi bo'yicha LEFT/GRADUATED/SUSPENDED). Sanalar
> `student_groups` da: `leave_date`/`exit_date` (chiqish, muzlatishda ham to'ldiriladi), `exit_reason_code`/`exit_reason`,
> `frozen_from` (muzlatish; qaytarilganda null). Ro'yxatdagi eski `leftAt` (`StudentRosterService.lastClosedEnrollments`)
> muzlatilgan yozilmani ham "oxirgi yopilgan" deb olardi; sana filtri va LEFT/FROZEN saralashi yo'q edi.

**Audit tafsiloti** (`service/EnrollmentAudit.java`, `@Audited` metod ichidan `AuditContext` ga). Har yozuvda
`details_json.changes[]` (`{field, old, new}`; ma'lumot maydoni — `old = null`), **`entityLabel` = "F.I.Sh. — guruh"**
(ko'chirishda "F.I.Sh. — A → B"), **`entityId` = o'quvchi id** (avval `StudentGroup` yozuvlarida guruh id — "Guruhdagi
o'quvchi #3" shundan), dinamik `summary`. `studentStatus` — holat o'zgargan bo'lsa.

| Amal | Audit | `changes` maydonlari |
|---|---|---|
| `POST /api/students/{id}/freeze` | `UPDATE` Student | `studentGroupId`, `group`, `freezeDate`, `reason`, `note`, `refundAmount` (qaytarilgan), `balance` (oldin → keyin), `debt` (qarz qolsa), `studentStatus` |
| `POST /api/students/{id}/unfreeze` | `UPDATE` Student | `studentGroupId`, `group`, `frozenFrom` (→ null), `freezeReason` (→ null), `note` (→ null), `paymentStartDate` (eski → yangi), `balance`, `studentStatus` |
| `POST /api/groups/{g}/remove-student`, `DELETE /api/groups/{g}/students/{s}` | `DELETE` StudentGroup | `studentGroupId`, `group`, `exitDate`, `exitReasonCode`, `exitReasonLabel`, `reason` (matn kodga teng bo'lmasa), `notes`, `balance` (yozilmada qolgan, ledger), `studentStatus` |
| `POST /api/groups/students` | `CREATE` StudentGroup | `studentGroupId`, `group` (null → nomi), `joinDate`, `paymentStartDate`, `isTrial`, `paymentType`, `studentStatus` |
| `POST /api/groups/{id}/students/create-and-add` (yangi o'quvchi + guruh) | `CREATE` Student | yuqoridagi bilan bir xil |
| `POST /api/students/{id}/transfer-group` | `UPDATE` Student | `fromStudentGroupId`, `studentGroupId`, `group` (A → B), `paymentStartDate` (A → B), `joinDate`, `exitDate`, `movedBalance`, `reason`, `note`, `studentStatus`. `fromGroupId` siz — `group` null → B |
| `PATCH /api/students/{id}/payment-start-date` | **YANGI** `UPDATE` StudentGroup (avval audit yo'q edi) | `studentGroupId`, `group`, `paymentStartDate` (eski → yangi), `isTrial` (o'zgargan bo'lsa) |

> Diagnoz — `@Audited` bo'lib `changes` YOZMAYDIGAN amallar (admin panel "O'zgarishlar tafsiloti saqlanmaydi"): Student —
> `createStudent`, `updateStudent`, `deleteStudent`, `ImportService.importStudents`, `LeadService.convertToStudent`,
> `BookGiftService.give`, `RefundPayoutService.payout`; StudentGroup/Student — yuqoridagi jadvaldagilar (endi bor);
> Group — `createGroup`, `updateStatus`, `deleteGroup`, `GroupPromotionService.promote`; Balance — `manualAdjust`,
> `transferBetweenGroups`; Payment — `createPayment`; Lead — `createLead*`, `createFromCall`, `addComment`,
> `LeadImportService.execute/deleteBatch`; User — `createUser`, `createForTeacher`, `resetPassword`, `setPassword`,
> `updateAvatar`, `login`; Task — `create`; Payroll — `generate`, `recalculate`, `delete`, `approve`, `markAsPaid`;
> kassa (`CashRegisterService`, `CashHandoverService`), kitoblar (`BookReceipt/Sale/Catalog`), `ContractService`
> (`generateForStudent`, `deleteContract`, shablonlar), `ExamService.register`, `AttendanceService.markAttendance`,
> `NoticeService.deleteNotice`, `LeadStageService.create/reorder`, `LeadRejectReasonService.create`,
> `LessonSubstitutionService.create/bulk`, `MiniAppLinkRequestService.approve/reject`, `TelegramAdminController.setWebhook`.
> Bu safar faqat o'quvchi yozilmasi amallari tuzatildi; qolganlari — alohida.

## Yangilanishlar (2026-12-07, 3-qism): "Naqd + terminal" — bitta to'lov ikki usulda (V96)

Misol: 700 000 = 400 000 naqd + 300 000 terminal. Migratsiya: `db/migration/V96__payment_cash_terminal_split.sql` (qo'lda, idempotent).

- **Yangi usul** `PaymentMethod.CASH_AND_TERMINAL`, UI nomi **"Naqd + terminal"**, icon `💵🖥️`, kassa chelagi `SPLIT` (`entity/enums/PaymentMethod.java:31`). `GET /api/enums/payment-methods` ro'yxatida avtomatik chiqadi. Mavjud usullar (CASH_AND_CARD ham) va eski yozuvlar o'zgarmaydi.
- **`POST /api/payments`** (`PaymentRequest`): `paymentMethod: "CASH_AND_TERMINAL"`, `cashPart` (naqd) + **`terminalPart`** (yangi maydon; yuborilmasa `cardPart` terminal qismi sifatida olinadi). Qoidalar (`billing/PaymentPlanner.java:246`):
  - ikkala qism ham **> 0**, aks holda 400 `payment.split.partPositive` (0 yoki manfiy qism, qism yuborilmagan). Bitta usulga to'liq to'lansa — oddiy `CASH` yoki `TERMINAL` tanlanadi;
  - `cashPart + terminalPart` = kassaga tushadigan summa (`amount − discountAmount`), aks holda 400 `payment.split.terminalMismatch` (args: naqd, terminal, summa);
  - butun so'm (`money.wholeSumRequired`). Idempotency barmoq izida `terminalPart` faqat yuborilganda hisobga olinadi (eski kalitlar buzilmaydi).
- **Saqlash:** `payments.split_cash_part`, `payments.split_terminal_part` (faqat shu usulda; `ck_payments_split_parts`: ikkalasi NULL yoki ikkalasi > 0 va yig'indisi = `cash_amount`). Kassa yozuvi — mavjud `cash_transactions.cash_part` + `card_part`: SPLIT usulda `card_part` = naqdsiz qism (CASH_AND_CARD da karta, CASH_AND_TERMINAL da terminal). `ck_cash_transactions_cash_terminal`: bu usulda ikkala qism > 0 va yig'indisi = `amount`.
- **`PaymentResponse`** (create, cancel, `GET /api/payments`, `/api/payments/student/{id}`) — yangi maydonlar: `paymentMethodLabel`, `splitCashPart`, `splitTerminalPart`, **`parts: [{method, label, amount}]`** — chek (80/58 mm) uchun: bo'lingan to'lovda `[{CASH,"Naqd",400000},{TERMINAL,"Terminal",300000}]`, jami = `cashAmount`; bo'linmagan to'lovda `[]` (`service/PaymentService.java:398`). Frontend chekda har qismni alohida qatorda, keyin jamini chiqaradi.
- **Kassa:** naqd qism — `cash_balance` (naqd chelak), terminal qism — `plastic_balance` (`CashRegisterService.bucketAmounts`, mavjud SPLIT qoidasi). Kanallar (`PaymentChannel.split`): naqd → `CASH`, terminal → `TERMINAL` (`entity/enums/PaymentChannel.java:78`). `GET /api/cash-registers/{id}/balance` / `by-method` / `transactions?channel=` — yozuv CASH va TERMINAL filtrlarida ko'rinadi, CARD da emas. `CashTransactionDto` — yangi `terminalPart` (CASH_AND_TERMINAL da `cardPart = null`), `channelAmounts = {CASH, TERMINAL}`. `TERMINAL` kanali `methods` ro'yxatida endi `CASH_AND_TERMINAL` ham bor.
- **Kassaga qo'lda kirim / chiqim / o'tkazma** (`IncomeCreateDto`, `ExpenseCreateDto`, `TransferDto` va h.k.): usul qabul qilinadi, terminal qismi **`cardPart`** maydonida; 0 qism — 400 (`IllegalArgumentException`, "noldan katta").
- **Kunlik topshirish** (`CashHandoverService.methodParts`, `:371`): qatorlar aniq usul bo'yicha — `CASH` (naqd qism) va `TERMINAL` (terminal qism); `CASH_AND_TERMINAL` qatori yo'q, `actuals` da bu usul — 400 `cash.handover.actualMethodInvalid`.
- **Moliya hisoboti** (`GET /api/finance/report` → `incomeByMethod` / `cashFlowByMethod`): qismlar CASH va TERMINAL ga. Analitika (`incomeByMethod`, `AnalyticsOverviewService`): to'lov qismlari `CASH` va `TERMINAL` kalitlariga.
- **Bekor qilish** (`POST /api/payments/{id}/cancel`, faqat SA): bitta REVERSAL kassa yozuvi ikkala qismni birga teskari yozadi (naqd va plastik chelak, CASH va TERMINAL kanali, topshirishda `expectedOut`). To'lov qismlari (`parts`) bekor qilingan chekda ham qoladi.
- **Tahrirlash:** to'lovni tahrirlash endpointi hali ham yo'q (`PUT/PATCH /api/payments/**` — 403 `payment.edit.superAdminOnly`). Tuzatish = SA bekor qilish + qismlar bilan yangi to'lov.

## Yangilanishlar (2026-12-07, 2-qism): bosqich toifasi, rad etish sabablari, kengaytirilgan lid filtri (V95)

Migratsiya: **`V95__lead_stage_category_reject_reasons.sql`** (V94 dan keyin, jar dan oldin, qo'lda; idempotent).
`lead_stages.category`, `lead_reject_reasons` (+6 boshlang'ich sabab — faqat bo'sh jadvalga), `leads.reject_reason_id`,
`leads.reject_comment`, `lead_status_history.reject_reason_id / reject_comment`, indekslar `idx_leads_reject_reason`
(qisman), `idx_leads_created_by`. `leads.rejected_at` V53 dan bor va **o'zgarmagan** (birinchi rad etilish, write-once —
direktor dashboardi). Yangi sozlama: `app.lead-reject-reasons.seed` (standart `true`, faqat bo'sh jadvalni to'ldiradi).
Testlar: `security/LeadRejectReasonTest`, `security/LeadExtendedFilterTest`, `calls/CallResultRejectReasonTest`.

**Bosqich toifasi** (`entity/enums/StageCategory.java`): `ACTIVE | WON | LOST | OTHER`. `kind = CONVERTED` → doim `WON`,
`kind = REJECTED` → doim `LOST`, `LOST` faqat REJECTED da (servis + `ck_lead_stages_category_kind`). Boshlang'ich tasnif:
`ONLINE_PAID`, `OFFLINE_PAID` (va `requires_amount` bosqichlar), `CONVERTED_ONLINE/OFFLINE` — WON; `REJECTED` — LOST;
"Vakansiya" (kod `VACANCY`/`VAKANS*` yoki nomida) — OTHER; qolganlari — ACTIVE.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/enums/lead-stage-categories` | barcha xodimlar | **YANGI.** `[{value, label, color, sortOrder}]` — label joriy tilda (`Accept-Language`), color — `LEAD_STATUS_COLOR` palitrasi (ACTIVE `info`, WON `success`, LOST `danger`, OTHER `secondary`) |
| `GET /api/lead-stages`, `GET /api/calls/app/lead-stages` | — | Javobda yangi **`category`** |
| `POST /api/lead-stages`, `PUT /api/lead-stages/{id}` | SA, A | Tanada ixtiyoriy **`category`** (null — yaratishda ACTIVE, tahrirda o'zgarmaydi). Turga mos kelmasa — **400** `leadStage.category.invalid` |
| `GET /api/leads/reject-reasons` | SA, A, SH, SM | **YANGI.** Faol sabablar `[{id, name, requiresComment, sortOrder, isActive, createdAt}]` (`sortOrder, id` tartibida). `?all=true` — nofaollari bilan, faqat SA/A (boshqa rol — **403** `leadRejectReason.allForbidden`) |
| `POST /api/leads/reject-reasons` | SA, A | **YANGI.** `{name, requiresComment?, sortOrder?, isActive?}` → 201. `name` 1–150, registrsiz noyob (**400** `leadRejectReason.name.required` / `.tooLong` / `.duplicate`); `sortOrder` ≥ 0 (`leadRejectReason.sortOrder.invalid`), berilmasa — oxiriga |
| `PATCH /api/leads/reject-reasons/{id}` | SA, A | **YANGI.** Qisman (berilmagan maydon o'zgarmaydi). `isActive: false` — "o'chirish". **Haqiqiy DELETE yo'q** (sabab tarixda FK bilan qoladi) |
| `PATCH /api/leads/{id}/status` (karta, kanban drag) | SA, A, SH, SM | Tanada yangi **`rejectReasonId`, `rejectComment`**. Yangi bosqich `kind = REJECTED` va lid unga **kirayotgan** bo'lsa: sabab majburiy (**400** `lead.rejectReason.required`); noma'lum — **400** `leadRejectReason.notFound`; nofaol — **400** `leadRejectReason.inactive`; sabab `requiresComment` va izoh bo'sh — **400** `lead.rejectComment.required`; izoh > 2000 — **400** `lead.rejectComment.tooLong`. Xatoda lid tegilmaydi. Lid allaqachon REJECTED da — sabab talab qilinmaydi, berilsa tuzatiladi (tarix qatorisiz). REJECTED dan chiqarilganda lidning sababi/izohi tozalanadi — `lead_status_history` da qoladi |
| `POST /api/leads` (kanban tez qo'shish) | SA, A, SH, SM | Yangi `rejectReasonId`, `rejectComment`: `status` rad etish bosqichi bo'lsa — yuqoridagi qoidalar |
| `POST /api/leads/bulk-status` | SA, A, SH, SM | **YANGI.** `{leadIds: [1–200], status, amount?, rejectReasonId?, rejectComment?}`. So'rov darajasida 400 (hech bir lid tegilmaydi): hajm (`lead.bulkStatus.size`), noma'lum/nofaol bosqich, konvert bosqichi (`lead.status.convertedManually` matni), rad etish sababi qoidalari. Har lid **alohida tranzaksiyada** aynan `PATCH /status` mantig'i bilan (summa, vazifa majburiyligi, yopilganda vazifalar bekor, tarix, STATUS_CHANGE audit). Allaqachon shu bosqichda — `skipped`. SM — faqat o'z lidlari, begonasi `failed: lead.notFound`. Javob: `{requested, updated, skipped, failed: [{leadId, reason}]}` |
| `PATCH /api/calls/app/calls/{id}/result` | qurilma | Tanada yangi **ixtiyoriy** `rejectReasonId`, `rejectComment` — eski ilova versiyalari sababsiz rad etadi (sabab `null`). Berilsa: nofaol — 400 `leadRejectReason.inactive`; `requiresComment` — `rejectComment`, bo'lmasa qo'ng'iroq `note` i izoh bo'ladi, ikkalasi ham bo'sh — 400 `lead.rejectComment.required` |
| `GET /api/calls/app/lead-reject-reasons` | qurilma | **YANGI.** Faol sabablar (`GET /api/leads/reject-reasons` shakli). V102: `?leadId=` / `?pipelineId=`, parametrsiz — default voronka (yuqoridagi 2026-12-14, 3-qism) |
| `LeadResponse` (ro'yxat, karta, status/yaratish javoblari) | — | Yangi: `stageCategory`, `rejectReasonId`, `rejectReasonName`, `rejectComment`, `rejectedAt` (birinchi rad etilish) |
| `GET /api/leads/{id}/history` | — | Har yozuvda yangi `rejectReasonId`, `rejectReasonName`, `rejectComment` (REJECTED ga o'tishda; nofaol sabab ham nomi bilan) |
| `GET /api/leads/{id}/timeline` | — | `STAGE_CHANGED` payload'ida yangi `rejectReasonId`, `rejectReasonName`, `rejectComment` |
| `GET /api/leads/kanban-stats` | — | Ustunda yangi `category` |
| `GET /api/leads/export` | — | Yangi oxirgi ustun **"Rad etish sababi"** (`sabab — izoh`) |

**Kengaytirilgan filtr** — `GET /api/leads`, `GET /api/leads/kanban-stats`, `GET /api/leads/export` uchun **bir xil**
obyekt (`dto/request/LeadFilter.java` → `service/LeadFilterSpecBuilder.java`), doira (`LeadScope`) har doim ustidan.
Ko'p qiymatlilar takrorlanuvchi parametr (`?stages=NEW&stages=CONTACTED`), vergul ham bo'ladi. Bitta parametr ichida — YOKI,
turli parametrlar — VA. Noto'g'ri qiymat — **400** `lead.filter.invalid` (`{0}` — parametr, `{1}` — qiymat); sana formati
xatosi — avvalgi xabar.

| Parametr | Ma'nosi |
|---|---|
| `stages[]` | Bosqich kodlari (registrsiz). **Kanbanda faqat shu ustunlar** qaytadi (voronka tartibida) |
| `categories[]` | `ACTIVE / WON / LOST / OTHER`. Kanbanda ham ustunlarni toraytiradi. `stages`/`stageId` bilan — kesishma |
| `sources[]` | Manba kodlari (registrsiz) |
| `assignees[]` | Mas'ul id lari va/yoki `unassigned`. Doira bilan **kesishadi** (SM begona xodimni tanlasa — bo'sh) |
| `createdBy[]` | Yaratgan xodim id lari |
| `createdFrom`, `createdTo` | `yyyy-MM-dd`, ikkala chet kiradi |
| `tasks` | Faqat **OCHIQ** vazifalar: `ANY` (bor), `NONE` (yo'q), `OVERDUE` (muddati o'tgan), `TODAY` (hozirdan bugun oxirigacha, o'tganlar kirmaydi), `TOMORROW`, `THIS_WEEK` (hozirdan joriy hafta Du–Ya oxirigacha). Lidda shartga mos kamida bitta ochiq vazifa bo'lsa — mos |
| `amountMin`, `amountMax` | Summa (ikkala chet kiradi); berilsa summasiz lidlar chiqmaydi |
| `phone` | Qism; faqat raqamlar solishtiriladi (`+998 90 111-22-33` ham topiladi), lid yoki ota-ona telefoni |
| `name` | Ism qismi, registrsiz (`%`/`_` qochiriladi) |
| `format[]` | `ONLINE / OFFLINE …` va/yoki `none` (aniqlanmagan, `null`) |
| `rejectReasons[]` | Sabab id lari va/yoki `none` (sababsiz). Faqat rad etish bosqichidagi lidlar |
| eski: `status`, `search`, `assignedUserId`, `unassigned`, `fromDate`, `toDate`, `source`, `stageId`, eksportda `operatorId` | **O'zgarishsiz** ishlaydi (SM da `assignedUserId`/`operatorId` tashlanadi, `unassigned` faqat sozlama bilan). Yangilari bilan — VA. `kanban-stats` va `export` endi barcha parametrlarni qabul qiladi |

## Yangilanishlar (2026-12-07): sotuvchi faqat o'z lidlarini ko'radi, kursorli lid "Lenta"si, o'quvchi bo'lgan sana

Migratsiya **yo'q** (`studentSince` hisoblanadi, saqlanmaydi). Yangi sozlama: **`app.leads.sales-see-unassigned`**
(standart `false`; env orqali `APP_LEADS_SALES_SEE_UNASSIGNED=true`) — `true` bo'lsa SALES_MANAGER biriktirilmagan
lidlarni ham ko'radi (ro'yxat, kanban "Biriktirilmagan" ustuni, karta, qidiruv, eksport).

**Lid ko'rinish qoidasi — bitta joyda:** `service/LeadScope.java` (`LeadAccessService.currentScope()`): SA, A, SH —
hammasi; SM — `assigned_user_id = o'zi` (+ biriktirilmaganlar, sozlama bo'lsa); boshqa rollar — 403 (o'zgarmagan).
Ro'yxat so'rovlari `LeadScope.toSpec()` ni qo'shadi, bitta lidga murojaat `assertCanAccessLead` / `requireVisibleLead`
dan o'tadi. **Ko'rinmaydigan lid — endi 404** (avval 403 `Bu lid sizga biriktirilmagan`). Testlar:
`security/LeadVisibilityTest`, `security/LeadFeedTest`, `billing/StudentSinceTest`.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/leads`, `GET /api/leads/kanban-stats`, `GET /api/leads/stats/without-task` | SA, A, SH, SM | Doira `LeadScope` dan. SM: so'rovdagi `assignedUserId` e'tiborga olinmaydi; `unassigned=true` — faqat sozlama yoqilganda (doira ichida toraytiradi), aks holda e'tiborsiz (o'z lidlari). Ustun sonlari va `totalAmount` doira bo'yicha |
| `GET /api/leads/{id}` va lidga bog'liq hammasi: `/timeline`, `/tasks`, `/history`, `/notes`, `/comments`, `/calls`, `PATCH /status`, `/amount`, `POST /comments`, `/notes`, `/convert`, `POST /api/tasks {leadId}`, `POST /api/calls/requests {leadId}` | SA, A, SH, SM | Begona / biriktirilmagan lid (SM) — **404** (avval 403). `PATCH /api/calls/app/calls/{id}/result` dagi `calls.result.leadForbidden` (403) o'zgarmagan |
| `GET /api/leads/export` | SA, A → **SA, A, SH, SM** | SH — hammasi; SM — faqat o'z lidlari (`operatorId` e'tiborga olinmaydi). Avval SH/SM — 403 |
| `GET /api/search?q=` | barcha xodimlar | Yangi **`leads`** kaliti (max 5, yangi birinchi): `{id, type: "lead", name, subtitle: phone, url: "/leads/{id}", status}` — faqat SA, A, SH, SM da va doira bilan (SM — o'z lidlari; ism yoki telefon bo'yicha). Boshqa rollarda kalit yo'q. `total` ga qo'shiladi |
| `GET /api/tasks/{id}`, `PATCH /api/tasks/{id}/**` | SA, A, SH, SM | SM uchun begona vazifa — **404** (avval 403). Ro'yxat qoidasi o'zgarmagan: SM — faqat o'ziga biriktirilgan vazifalar |
| `GET /api/leads/stats`, `/operators`, `PATCH /{id}/assign`, `/bulk-assign`, `DELETE`, `/bulk-delete` | — | O'zgarmagan (SM — 403) |

**Lid "Lenta"si — `GET /api/leads/{id}/timeline?before=&limit=`** (`service/LeadFeedService.java`). Ruxsat — TASK 1
qoidasi (begona — 404). Javob `ApiResponse<{items, nextBefore, hasMore, openTasks}>`:

- `items[]` — `{id, type, at, actor: {id, name} | null, payload}`, tartib **`at DESC, id DESC`** (eng yangisi tepada).
  `id` barqaror satr kalit: `lead:{id}:created`, `lead:{id}:converted`, `status:{id}`, `comment:{id}`, `note:{id}`,
  `task:{id}:created|done|cancelled`, `audit:{id}[:field]`, `call:{id}`.
- `limit` 1..200 (standart 50). `before` — oldingi javobdagi `nextBefore` (base64url `at|id` — bir xil vaqtli hodisalar
  sahifalar orasida yo'qolmaydi / takrorlanmaydi) yoki ISO sana/vaqt (`2026-12-01`, `2026-12-01T10:00:00` — shundan
  QAT'IY oldingilar). Noto'g'ri qiymat — 400. `nextBefore` — `hasMore = false` bo'lsa `null`.
- `openTasks` — ochiq vazifalar (`TaskResponse`, muddat bo'yicha) — faqat birinchi sahifada (`before` yo'q), aks holda `null`.

| `type` | Manba | `actor` | `payload` |
|---|---|---|---|
| `CREATED` | `leads` | yaratgan xodim; Meta — `{id: null, name: "Meta Lead Ads"}` | `origin` (`META` / `IMPORT` / `PHONE_CALL` / `STAFF` / `PUBLIC_FORM`), `source`, `fullName`, `phone`, `course`, `format`; Meta: `formId`, `formName`, `campaignId`, `campaignName`, `adsetId`, `adId`, `platform` (`meta_raw_json` dan); import: `importBatch` |
| `STAGE_CHANGED` | `lead_status_history` | o'tkazgan | `from`, `fromLabel`, `to`, `toLabel`, `note`, `daysInPrevious` |
| `ASSIGNEE_CHANGED` | `audit_logs` (Lead, `ASSIGN`) | biriktirgan | `from`, `to` (ism-familiya, audit yozganicha) |
| `FIELD_CHANGED` | `audit_logs` (Lead, `CREATE`/`ASSIGN` dan tashqari) | o'zgartirgan | `field` (`amount`, `phone`, `fullName`, ...), `old`, `new`, `action`. `status`/`assignedUser`/texnik maydonlar — chiqmaydi (o'z turlari bor) |
| `COMMENT` | `lead_comments` (eski izohlar, tizim izohlari: "To'lov qabul qilindi", qo'ng'iroq natijasi) | muallif | `commentId`, `text`, `statusAtComment` |
| `NOTE` | `lead_notes` | muallif | `noteId`, `text`, `editable: true`, `updatedAt` |
| `TASK_CREATED` | `tasks` | yaratgan | `taskId`, `title`, `taskType`, `taskTypeLabel`, `description`, `dueAt` (joriy), `allDay`, `assignee {id, name}`, `autoCreated`, `status` |
| `TASK_DONE` / `TASK_CANCELLED` | `tasks` (`DONE` / `CANCELLED`) | yopgan | `taskId`, `title`, `taskType`, `taskTypeLabel`, `result` |
| `TASK_RESCHEDULED` | `audit_logs` (Task, `dueAt` o'zgarishi — `/postpone` yoki `PATCH`) | ko'chirgan | `taskId`, `title`, `taskType`, `taskTypeLabel`, `from`, `to` |
| `CALL` | `calls` + `call_recordings` | qo'ng'iroq egasi (operator) | `callId`, `direction` (`IN`/`OUT`/`MISSED`/`REJECTED`), `durationSec`, `phone`, `resultCode`, `note`, `recordingId` (yozuv bor va o'chirilmagan bo'lsa, aks holda `null` — ijro: `GET /api/calls/{callId}/recording`), `recordingDurationSec`. **SM faqat o'z qo'ng'iroqlarini ko'radi** (calls moduli qoidasi) |
| `CONVERTED` | `leads.student_id` | o'quvchini yaratgan | `studentId`, `studentName`; `at` = `leads.converted_at` (bo'lmasa o'quvchi `created_at`) |

> Audit 180 kun saqlanadi — eski lidda `ASSIGNEE_CHANGED` / `FIELD_CHANGED` / `TASK_RESCHEDULED` bo'lmasligi normal.
> **Eski shakl (deprecated):** `?page=&size=` berilsa va `before`/`limit` berilmasa — avvalgi `LeadTimelineResponse`
> `{items, page, openTasks}` o'zgarishsiz (hozirgi frontend shu bilan ishlaydi). Parametrsiz chaqiruv — yangi shakl.
> Alohida endpointlar (`/comments`, `/notes`, `/history`, `/tasks`, `/calls`) o'zgarmagan.

**O'quvchi bo'lgan sana — `studentSince`** (`service/StudentSince.java`, yagona qoida): har yozilma uchun "to'lovli
bo'lgan kun" — sinovda (`is_trial`) — hisobga kirmaydi; `trial_converted_at` bor — u; aks holda `join_date`.
`studentSince` = ularning eng ertasi (yopilgan yozilmalar ham); yo'q bo'lsa `students.created_at` sanasi.
Tekshirish SQL: `docs/ops/student-since-preview.sql` (faqat o'qiydi).

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/students` | o'zgarmagan | Yangi query **`sinceFrom`**, **`sinceTo`** (`yyyy-MM-dd`, ikkala chegara ham KIRADI, ixtiyoriy) — `studentSince` bo'yicha; boshqa filtrlar (`status`, `trial`, `source`, `search`, o'qituvchi doirasi) bilan VA. `sinceTo < sinceFrom` yoki noto'g'ri format — 400. Javobda har qatorda yangi **`studentSince`** (`LocalDate`) |
| `GET /api/students/stats` | SA, A | Yangi query `sinceFrom`, `sinceTo` — barcha kartalar (`total`, `active`, `trial`, `trialOverdue`, `frozen`, `left`, ..., `byGender`, `bySource`) shu oraliqdagi o'quvchilar bo'yicha; ta'riflar ro'yxat filtri bilan bir xil. Parametrsiz — avvalgidek |

> Diagnoz: bu o'zgarishgacha `GET /api/students` va `/stats` da sana filtri umuman yo'q edi (ro'yxat `created_at DESC`
> bo'yicha saralanadi). `admission_date` — qo'lda kiritiladigan / yaratilgan kun, "o'quvchi bo'lgan" kunni bildirmaydi.

## Yangilanishlar (2026-12-06, 3-qism): ochiq calls yo'llarida CORS

Muammo (prod): `admin.adizone.uz` dan `GET https://api.adizone.uz/api/calls/app/version` — preflight'da
`Access-Control-Allow-Origin` yo'q (ochiq zanjirda `.cors` o'chiq edi). Migratsiya yo'q.

| Endpoint | Tafsilot |
|---|---|
| `GET /api/calls/app/version`, `GET /api/calls/download/latest.apk` | Ochiq zanjir (`CallsSecurityConfig.callsPublicSecurityFilterChain`) endi admin zanjiri bilan **aynan o'sha** `corsConfigurationSource` ni ishlatadi (`SecurityConfig.ALLOWED_ORIGIN_PATTERNS`, yangi origin qo'shilmagan). Ruxsat etilgan origin'dan `OPTIONS` preflight — **200** va `Access-Control-Allow-Origin`, `Access-Control-Allow-Credentials: true`; `GET` javobida ham sarlavha. Ruxsat etilmagan origin — sarlavha yo'q (Spring `CorsFilter` 403 qaytaradi). `Origin` siz so'rov (mobil ilova) — o'zgarmagan. Qurilma zanjiri (`/api/calls/app/**` ning qolgani) — CORS siz, o'zgarmagan |

## Yangilanishlar (2026-12-06, 2-qism): "Adizone Calls" APK relizlari — CRM orqali tarqatish va yangilash

Migratsiya **V94** `call_app_releases` (idempotent, qo'lda: `psql -X -v ON_ERROR_STOP=1 -f V94__call_app_releases.sql`).
Batafsil: [calls.md §7.5](../design/calls.md). Ops: nginx'da `location = /api/calls/releases { client_max_body_size 55m; … }`;
`/opt/crm/uploads/apk/` (`app.calls.apk-dir`, env `APP_CALLS_APK_DIR`) — `crm` foydalanuvchisi yoza olsin.

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `POST /api/calls/releases` | SA | **Yangi.** multipart: `apk` (≤ 50 MB, ZIP imzosi), `versionCode` (≥ 1, mavjudlarining eng kattasidan katta — aks holda 409 `calls.release.versionCodeNotGreater`), `versionName` (`1.0.3`), `notes?` (≤ 2000), `minSupportedVersionCode?` (1..versionCode). SHA-256 va hajmni server hisoblaydi. → 201 `{id, versionCode, versionName, sha256, sizeBytes, minSupportedVersionCode, notes, active, latest, uploadedBy, createdAt, downloadUrl}`; yangi reliz darhol faol |
| `GET /api/calls/releases` | SA | **Yangi.** Relizlar `versionCode` kamayish tartibida; `latest` — hozir beriladigani (faol, eng katta versionCode), `downloadUrl` faqat unda |
| `PATCH /api/calls/releases/{id}` | SA | **Yangi.** `{active?, minSupportedVersionCode?}` — faollashtirish / nofaol qilish (ortga qaytarish), majburiy yangilanish chegarasi |
| `GET /api/calls/app/version` | **ochiq** (token ixtiyoriy) | Avvalgidek ochiq: tokensiz, noto'g'ri yoki bekor qilingan token bilan ham **200** (401 emas), 426 tekshiruvi yo'q. Javob `{success, data}`; qo'shildi: `downloadUrl` (to'liq URL — `app.base-url`, standart `https://api.adizone.uz`, + `/api/calls/download/latest.apk`), `versionCode`, `versionName`, `minSupportedVersionCode`, `sha256`, `sizeBytes`, `notes`, `releasedAt` (reliz yo'q — `null`); `latest`/`apkUrl` — faol relizdan (yo'q — env). Yaroqli `X-Device-Token` kelsa — qo'shimcha `device: {deviceId, appVersion, updateAvailable, upgradeRequired}` (aks holda maydon yo'q) |
| `GET /api/calls/download/latest.apk` | **ochiq** | **Yangi.** Eng so'nggi faol reliz APK: `application/vnd.android.package-archive`, `Content-Disposition: attachment; filename="adizone-calls-{versionName}.apk"`, `ETag` = sha256. Reliz yo'q — 404 `calls.release.none`. `CallsSecurityConfig` ochiq zanjirida faqat shu yo'l va `GET /api/calls/app/version` (CORS — admin zanjiri bilan bir xil, 3-qism); `/api/calls/app/**` ning qolgani tokensiz 401 |
| `GET /api/calls/devices` | SA | Elementga **`outdated`** qo'shildi — `appVersion` eng so'nggi faol relizdan past (reliz yo'q — `app.calls.app.latest-version`) |
| `POST /api/calls/app/heartbeat` | qurilma | `updateAvailable`, `settings.latestVersion` — endi faol relizga nisbatan (yo'q — env) |

## Yangilanishlar (2026-12-06): qo'ng'iroqlar sinxroni diagnostikasi, formatlangan telefonlar moslashuvi

Migratsiya yo'q. Ilova (`ignoreUnknownKeys = true`) yangi maydonlarni e'tiborsiz qoldiradi — ilovani yangilash shart emas.

| Endpoint | Tafsilot |
|---|---|
| `POST /api/calls/app/sync` | Javobga **qo'shimcha** maydonlar (eskilari — `created, duplicates, skipped, rejected, results` — o'zgarmagan): `received` (partiyadagi elementlar), `saved` (= `created`), `duplicate` (= `duplicates`), `skippedBeforeSyncFrom`, `skippedUnknown` (KNOWN_ONLY: `UNKNOWN_CONTACT`), `skippedExcluded`, `skippedOther` (`STAFF`, `NO_NUMBER`, `TOO_OLD`), `errors: [{key, reason}]` (REJECTED elementlar, `reason` = `calls.sync.*`). `received = saved + duplicate + skipped + errors.length`. Har sinxronda bitta INFO log: `Qo'ng'iroqlar sinxroni: qurilma #ID (user #ID, MODE) — received=…, saved=…, duplicate=…, skipped=…, rejected=…, sabablar={…} [SABAB ***1234, …]` — telefon raqamidan faqat oxirgi 4 ta (≤ 20 element) |
| `POST /api/calls/app/sync`, `GET /api/calls/app/lookup` | **Tuzatish (kontakt moslashuvi):** 17.09.2026 dan oldin formatlangan holda saqlangan telefonlar (`+998 90 045 55 17`, `8 (90) 045-5517`) endi topiladi — aniq variantlar (`+998…`, `998…`, 9 xonali) hech narsa topmasa, lid / o'quvchi / ota-ona / `students.parent_phone` bo'yicha zaxira qidiruv (oxirgi 9 raqam, istalgan ajratgich; natija kanonik shakl bilan tekshiriladi — xorijiy o'xshash raqam mos kelmaydi). Avval bunday kontakt KNOWN_ONLY da `UNKNOWN_CONTACT` bo'lib tashlanar, ALL da esa takroriy avto-lid ochilardi. Bir raqamda bir nechta kontakt — xato emas: eng so'nggi ochiq lid → o'quvchi → ota-ona → eng so'nggi (yopiq) lid |

## Yangilanishlar (2026-11-28, 2-qism): muzlatilgan → qayta qo'shilgan (FROZEN_READD), USE_RESUME

Muammo: o'quvchi muzlatilgan (balans muzlatilgan yozilmada qoladi), keyin "Muzlatishdan chiqarish" (`POST /api/students/{id}/unfreeze`
— o'sha yozilma balans bilan qayta ochiladi) o'rniga guruhga qayta qo'shilgan → muzlatilgan yozilmadagi ortiqcha to'lov yangi
yozilmaga o'tmagan, yangi yozilma "qarzdor". Resume qoidasi (`EnrollmentLifecycleService.resumeEarliestAnchor`, unfreeze bilan
umumiy): eng erta langar = max(yozilgan davrlar bo'yicha `earliestAnchor`, muzlatilgan kun).

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `GET /api/admin/repair/manual-transfers?from=&to=` | SA | Yangi manba: har qatorda **`source`** = `TRANSFERRED` \| `FROZEN_READD`. FROZEN_READD juftligi: eski yozilma `exit_reason_code = FROZEN` (hozir ham yopiq), yangi — o'sha o'quvchi, istalgan guruh, id kattaroq, `join_date` muzlatilgan kundan 0..180 kun keyin; `from/to` filtri — **yangi yozilma qo'shilgan sana** (TRANSFERRED da — eski chiqish sanasi). `continuedAnchor` — FROZEN_READD da resume qoidasidagi eng erta langar. Yangi `reasonCode`lar: `RESUME_FLOW` (TRANSFER_OK: balans allaqachon TRANSFER_OUT/IN bilan o'tkazilgan, ustma-ust davr yo'q), `NO_LOSS_DEBT` (NO_LOSS: muzlatilgan yozilmada qarz — avtomatik ko'chirilmaydi). `mode = REFUND_ONLY` endi faqat ustma-ust davr **va** langardan keyingi davr bo'lganda (ustma-ust davr yo'q — REANCHOR, faqat balans ko'chadi). SQL ko'rinishi `docs/ops/exit-readd-detect.sql` (`source` ustuni) — qoidalar bir xil |
| `POST /api/admin/repair/merge-into-transfer?dryRun=` | SA | FROZEN_READD juftliklarini ham qabul qiladi (`pairs` yoki `classification: "AFFECTED"`); manba eski yozilmadan aniqlanadi. Resume qoidasi bilan: eski balans `TRANSFER_OUT/IN` bilan ko'chadi; yangi yozilmada resume langaridan oldin boshlangan davr bo'lsa — `PERIOD_REFUND` va langar. Javobda `rows[].source`, yangi `sources` (qo'llanganlar manbalari); audit `REPAIR_MANUAL_TRANSFER` summary/changes da manba; `enrollment_transfer_links.source = FROZEN_READD` (TRANSFERRED — avvalgidek `REPAIR_MANUAL_TRANSFER`). Muzlatilgan yozilma muzlatilganicha qoladi (balans 0). Kassa/to'lovlarga tegmaydi |
| `GET /api/students/{id}/add-to-group-check?groupId=` | SA, A | `warnings[]` endi ikki xil element: yangi **`{code: "USE_RESUME", frozenEnrollmentId, groupId, groupName, balance, frozenFrom, earliestAnchor, sameGroup, message}`** — o'quvchida balansi (ledger) ≠ 0 muzlatilgan yozilma bor (shu guruhda ham); keyin avvalgi `USE_TRANSFER`. Bloklamaydi |
| `POST /api/groups/students` | SA, A | `meta.warnings[]` da `USE_RESUME` ham (yuqoridagi shakl, `USE_TRANSFER` dan oldin). Bloklamaydi |

Migratsiya yo'q (V93 jadvali yetarli).

## Yangilanishlar (2026-11-28): qo'lda ko'chirishlarni aniqlash va ta'mirlash, USE_TRANSFER ogohlantirishi, ommaviy ko'chirish (V93)

Muammo: admin o'quvchini "Guruhga ko'chirish" o'rniga qo'lda o'tkazgan (yangi guruhga qo'shib, eskisidan `TRANSFERRED` bilan
chiqargan) — eski guruhda to'langan davr qolib, yangi guruhda shu kunlar uchun yangi oylik davr hisoblangan. Transfer qoidasi
(`EnrollmentLifecycleService.transfer`, o'zgarmagan): eski yozilma davrlari o'z joyida (proratsiya yo'q), yangi yozilma eski oxirgi
davr oxiri + 1 kundan (`continuedAnchor`) hisoblanadi, eski balans `TRANSFER_OUT/IN` bilan to'liq ko'chadi.

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `GET /api/admin/repair/manual-transfers?from=&to=` | SA | **YANGI.** Faqat o'qiydi; standart — oxirgi 60 kun. Juftliklar (o'quvchi bo'yicha vaqt tartibida): eski — `TRANSFERRED` bilan yopilgan (muzlatilmagan), yangi — o'sha o'quvchi, `id` kattaroq, `|join_date − exit| ≤ 7`; zanjirda A → B → C. Javob: `{from, to, pairs, counts: {TRANSFER_OK, NO_LOSS, AFFECTED, UNCLEAR}, affected, affectedTotal, rows: [{studentId, studentName, admissionNumber, oldEnrollmentId, oldGroupId, oldGroupName, oldJoinDate, oldExitDate, newEnrollmentId, newGroupId, newGroupName, newJoinDate, newPaymentStartDate, newActive, continuedAnchor, mode (REANCHOR\|REFUND_ONLY), refundAmount, oldBalance, unusedAmount, newBalance, currentDebt, classification, reasonCode, reason, chainKey}]}`. `reasonCode`: `REPAIRED`, `TRANSFER_FLOW` (TRANSFER_OK); `NO_LOSS`, `NO_LOSS_UNPAID`; `MULTIPLE_CANDIDATES`, `NEW_SHARED`, `CHAIN`, `TRIAL`, `PER_LESSON`, `NEW_FROZEN`, `BILLING_HOLD`, `REFUND_ONLY` (UNCLEAR); `AFFECTED`. `unusedAmount = max(0, refundAmount + oldBalance)`. SQL ko'rinishi (xuddi shu qoidalar): `docs/ops/exit-readd-detect.sql` |
| `POST /api/admin/repair/merge-into-transfer?dryRun=true\|false` | SA | **YANGI.** Body: `{pairs: [{oldEnrollmentId, newEnrollmentId}]}` YOKI `{classification: "AFFECTED", from?, to?}` (boshqasi — 400 `repair.manualTransfer.request`). `dryRun` standart **true** — aynan o'sha hisob o'quvchi bo'yicha bitta tranzaksiyada bajarilib ROLLBACK qilinadi. Har juftlik: yangi yozilmaning `continuedAnchor` dan oldin boshlangan davrlari to'liq `PERIOD_REFUND` (davr sanasi bilan, asl charge'ga bog'langan, `REFUNDED`), langar `continuedAnchor` ga suriladi (REANCHOR), eski balans `TRANSFER_OUT/IN` bilan ko'chadi, yangi yozilma accrual'i yuritiladi; bog'lanish `enrollment_transfer_links` ga yoziladi. Qo'llashda har juftlik alohida tranzaksiya; zanjir juftliklari vaqt tartibida (bittasi yiqilsa — o'sha o'quvchining keyingilari `PREVIOUS_FAILED`). Idempotent (`REPAIRED`). `REFUND_ONLY` faqat aniq `pairs` bilan (langar surilmaydi). Kassa va to'lovlarga tegmaydi. Javob: `{dryRun, requested, applied, skipped, failed, totalCredit, rows: [{studentId, studentName, oldEnrollmentId, newEnrollmentId, status (APPLIED\|SKIPPED\|FAILED), reasonCode, reason, mode, continuedAnchor, refundAmount, movedAmount, credit, before, after}]}`, `before/after`: `{oldBalance, newBalance, studentBalance, studentDebt, newPaymentStartDate, newPeriods: [{id, start, end, amount, refunded, status}]}`. Billing o'chiq bo'lsa (`dryRun=false`) — 503. Audit: `REPAIR_MANUAL_TRANSFER` StudentGroup (faqat `dryRun=false`) |
| `GET /api/students/{id}/add-to-group-check?groupId=&paymentStartDate=` | SA, A | **YANGI.** Frontend "Guruhga qo'shish" formasini saqlashdan oldin. Hech narsa yozmaydi. Javob: `{studentId, groupId, warnings: [{code: "USE_TRANSFER", fromEnrollmentId, fromGroupId, fromGroupName, toEnrollmentId, toGroupId, toGroupName, unusedAmount, continuedAnchor, fromActive, message}]}`. Ogohlantirish: o'quvchi boshqa faol guruhda (har biri, `fromActive: true`) yoki oxirgi 7 kunda boshqa guruhdan chiqqan, keyin boshqa joyga yozilmagan va transfer'siz qo'shilsa `unusedAmount > 0` |
| `POST /api/groups/students` | SA, A | Javob `data: "OK"` o'zgarmagan; ogohlantirish bo'lsa yangi **`meta.warnings[]`** (yuqoridagi shakl). Bloklamaydi |
| `POST /api/groups/{g}/remove-student` | SA, A | Sabab `TRANSFERRED` (`reasonCode` yoki `reason`) va o'quvchining boshqa faol yozilmasi bo'lsa — **`meta.warnings[]`** `{code: "USE_TRANSFER", fromEnrollmentId, toEnrollmentId, unusedAmount, …}` (`unusedAmount` — faqat ±7 kun ichida qo'shilgan yozilma uchun; aks holda `null`). Bloklamaydi |
| `GET /api/enums/exit-reasons` | barcha xodimlar | **YANGI.** `[{value, label, transferHint?}]` — `ExitReasonCode` (FROZEN, AUTO_ARCHIVE dan tashqari); `TRANSFERRED` da `transferHint: true` — frontend "Guruhga ko'chirish" ni taklif qilsin |
| `POST /api/groups/{id}/transfer-students?dryRun=true\|false` | SA, A | **YANGI.** Body `{targetGroupId, studentIds?, date?, note?}`; `studentIds` berilmasa — guruhning barcha faol (muzlatilmagan) o'quvchilari. Har o'quvchi mavjud transfer oqimi bilan (`/promote` orqali, audit `TRANSFER` Group, `Idempotency-Key`). `dryRun` standart **true**. Bloklovchi holatdagilar (`NOT_IN_GROUP`, `ALREADY_IN_TARGET`, `FROZEN`) o'tkazib yuboriladi, qolganlari ko'chadi; guruh darajasidagi blok (`TARGET_CLOSED`, `TARGET_FULL`) — 409 `group.promote.blocked`. Javob: `{dryRun, fromGroupId, targetGroupId, date, canApply, groupWarnings, transferred: [{studentId, studentName, fromEnrollmentId, toEnrollmentId, credit, debt, newPaymentStartDate, codes}], skipped: [...], batchId, idempotentReplay}` (`credit` — ko'chadigan balans) |

Migratsiya `V93__enrollment_transfer_links.sql` (`enrollment_transfer_links`, UNIQUE (old, new)) — V92 dan keyin, jar dan oldin qo'lda.

## Yangilanishlar (2026-11-22, 2-qism): manba PHONE_CALL, qo'ng'iroqlar CRM filtrlari, crmWebUrl, jadval to'qnashuvi (V92)

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `GET /api/enums/lead-sources` | barcha xodimlar | **YANGI.** Lid manbalari `[{value, label, icon}]` — o'quvchi manbalari + `PHONE_CALL` ("Qo'ng'iroq (ilova)" / "Звонок (приложение)" / "Phone call (app)", `Accept-Language`). `icon` — lucide nomi (`smartphone`, `globe`, `instagram` …; noma'lum — `tag`). Frontend `KNOWN_SOURCES` konstantasi o'rniga |
| `GET /api/enums/student-sources` | barcha xodimlar | Endi `icon` ham (lucide nomi). Ro'yxat o'zgarmagan (PHONE_CALL yo'q — faqat lid manbasi) |
| `GET /api/analytics/overview` → `leads.bySource[]` | SA, A | Yangi `label` (joriy tilda, `source.*` — "Manbalar" sahifasidagi `label` bilan bir xil). `GET /api/analytics/sources` `rows[].label` — PHONE_CALL endi "Qo'ng'iroq (ilova)" |
| `GET /api/calls?…&recorded=` | SA, A, SH, SM | **YANGI parametr.** `true` — yozuvi mavjud (o'chirilmagan), `false` — yozuvsiz. Serverda (EXISTS) — sahifalash / `totalElements` to'g'ri |
| `GET /api/calls/users` | SA, A, SH, SM | **YANGI.** "Xodim" filtri: faol qurilmasi yoki qo'ng'irog'i bor xodimlar (SALES_HEAD ham) — `[{id, name, role, active, activeDevice, lastCallAt}]`, ism bo'yicha. SM — faqat o'zi; TEACHER/ACC — 403 |
| `GET /api/calls/devices` | SA | Yangi: `syncMode`, `syncFrom`, `lastHeartbeatAt` (V92). `permissions` — oxirgi heartbeat'dagi holat |
| `POST /api/calls/devices/register`, `POST /api/calls/app/heartbeat` → `settings`; `GET/PUT /api/calls/app/settings`; register `device` | qurilma | Yangi `crmWebUrl` (env `APP_CRM_WEB_URL`, standart `https://admin.adizone.uz`) — ilovada "CRM'da ochish": `crmWebUrl + lookup.crmPath` |
| `POST /api/timetable`, `PUT /api/timetable/{id}` | SA, A | To'qnashuv tekshiruvi (xona va o'qituvchi) endi yopiq (COMPLETED/CANCELLED) va `end_date` i bugundan oldin tugagan guruh darslarini **hisobga olmaydi** — dars jadvali (`GET /api/timetable*`) bilan bir xil qoida |

Migratsiya `V92__call_device_heartbeat.sql` (`call_devices.last_heartbeat_at`) — V91 dan keyin, jar dan oldin qo'lda.

## Yangilanishlar (2026-11-22): lidni o'chirish, lid bosqich filtri, "Sinov → to'lov" tuzatishi, qo'ng'iroqlar ilovasi (V91)

**Lidni butunlay o'chirish** — `LeadHardDeleteService`; mantiq `docs/ops/lead-hard-delete.sql` bilan aynan bir xil
(o'sha jadvallar, o'sha tartib, o'sha himoyalar). Bitta lid — bitta tranzaksiya; qo'ng'iroq yozuvi fayllari diskdan
COMMIT dan keyin. Audit: `action = LEAD_DELETED`, `entity_type = Lead`, `entity_id`, `details_json`
`{leadId, source, mode: SINGLE|BULK|CALL_APP, tasks, calls}` — ism / telefon **yozilmaydi**.

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `DELETE /api/leads/{id}` | **SA** (A, SH, SM — 403) | **YANGI.** 200 `data: null`. **404** `lead.delete.notFound`; **409** `lead.delete.converted` (converted / converted_at / student_id / `students.converted_from_lead_id` / CONVERTED bosqichi hozir yoki tarixda), `lead.delete.hasPayment` (`amount`, summa talab qiladigan bosqich hozir yoki tarixda, "To'lov qabul qilindi…" izohi), `lead.delete.blocked` (skript bilmaydigan FK — hech narsa o'chmaydi). O'chadi: `user_notifications` (Lead/Task entity, `/leads?lead=ID`, `/tasks?task=ID`, `task:ID:` dedupe), `telegram_outbox` (vazifa eslatmalari; LEAD_ASSIGNED — matnida lid ismi), `audit_logs` (Lead + vazifalari), `call_requests`, `call_recordings` + fayl, `calls`, `meta_webhook_events`, `lead_assignments`, `lead_comments`, `lead_notes`, `lead_status_history`, `tasks`, `leads` |
| `POST /api/leads/bulk-delete` `{leadIds: [..]}` | **SA** | **YANGI.** 1–200 ta (takrorlar bitta; bo'sh — **400** `lead.bulkDelete.empty`, > 200 — **400** `lead.bulkDelete.tooMany`). Har lid alohida tranzaksiyada. Javob: `{requested, deletedCount, deleted: [id..], skipped: [{leadId, reason}]}` — `reason` — yuqoridagi xato kodlari |
| `GET /api/leads?stageId=` | SA, A, SH, SM | **YANGI parametr.** Bosqich **id** lari, ko'p qiymatli: `?stageId=3&stageId=5` yoki `?stageId=3,5` (YOKI). `status` (kodlar) bilan birga — VA. Noma'lum id — hech narsa topilmaydi (bosqich faqat lidsiz bo'lsa o'chiriladi). SM doirasi saqlanadi. Avvalgi `status=CODE1,CODE2` o'zgarmagan |
| `GET /api/dashboard/director` → `trials`, `GET /api/dashboard/director/trials/enrollments` | SA, A | Javob shakli o'zgarmagan. **Tuzatish:** sinov boshlanishi endi `trial_started_at` → yozilmaning birinchi PRESENT/LATE darsi (`join_date` dan to'lovliga o'tgan kungacha) → to'lovliga o'tgan bo'lsa `join_date` (`estimated: true`). Sinov yozilmasi — `trial_outcome IS NOT NULL OR is_trial`. Eski to'lovlar (`cash_amount` NULL) — `amount` bo'yicha. Diagnoz: `docs/ops/trial-dashboard-diag.sql`; ixtiyoriy backfill: `docs/ops/trial-start-backfill.sql` |

**Qo'ng'iroqlar ilovasi** (`X-Device-Token`; to'liq: [calls.md](../design/calls.md) §3.3, §4.7, §4.8). Migratsiya
`V91__call_device_sync_settings.sql` (`call_devices.sync_mode`, `sync_from`) — **jar dan oldin qo'lda**.

| Endpoint | Tafsilot |
|---|---|
| `POST /api/calls/devices/register` | So'rovga `syncMode?` (ALL \| KNOWN_ONLY, standart ALL), `syncFrom?` (zona bilan; standart — **hozir**, eski qo'ng'iroqlar olinmaydi) — faqat yangi qurilma qatorida. Javobga `device: {syncMode, syncFrom}`; `syncFrom` (davom ettirish nuqtasi) = oxirgi qo'ng'iroq va `device.syncFrom` dan kechrog'i |
| `GET /api/calls/app/settings`, `PUT /api/calls/app/settings` `{syncMode?, syncFrom?}` | **YANGI.** `{syncMode, syncFrom}`. 400 `calls.settings.syncModeInvalid`, `calls.settings.syncFromFuture` |
| `POST /api/calls/app/sync` | Yangi SKIPPED sabablari: `BEFORE_SYNC_FROM`, `UNKNOWN_CONTACT` (`KNOWN_ONLY`: CRM'ga mos kelmagan — saqlanmaydi, avto-lid ochilmaydi) |
| `GET /api/calls/app/search?q=` | **YANGI.** Lid / o'quvchi / ota-ona — ism yoki telefon; `q` ≥ 2 belgi (400 `calls.search.tooShort`), ≤ 20 natija. `[{type, leadId?, studentId?, parentId?, name, phone?, subtitle?, restricted, owner?}]`; SM — boshqa operator lidi `restricted` (lookup bilan bir xil) |
| `GET /api/calls/app/calls?recorded&from&to&page&size` | **YANGI.** Qurilma egasining qo'ng'iroqlari, `PageResponse<CallItem>` |
| `GET /api/calls/app/calls/{id}/recording` | **YANGI.** Oqim, `Range` → 206; faqat o'ziniki (boshqasi — 404) |
| `DELETE /api/calls/app/calls/{id}` | **YANGI.** O'z qo'ng'irog'i yozuvi bilan, `created_at` dan 7 kun ichida (409 `calls.delete.tooOld`). Avto-lid shu qo'ng'iroq tufayli ochilgan va boshqa faollik yo'q — lid ham `LeadHardDeleteService` orqali o'chadi. `{callId, recordingDeleted, leadId?, leadDeleted, leadKeptReason?}` |

## Yangilanishlar (2026-11-21, "Adizone Qo'ng'iroqlar" — xodim telefonidagi qo'ng'iroqlar CRM'da, V90)

> Android ilova (Kotlin, keyingi bosqich) xodimning o'z SIM raqamidagi qo'ng'iroqlarni sinxron qiladi, kiruvchi qo'ng'iroqda CRM
> kartasini ko'rsatadi, natijani lid timeline'iga yozadi, yozuvni yuklaydi, CRM'dan "qo'ng'iroq qil" so'rovini oladi.
> To'liq shartnoma (JSON namunalari, xato kodlari, sinxron/idempotentlik, ops): [calls.md](../design/calls.md).
> Kod: `calls/*` — `CallAppController` (ilova), `CallDeviceController`, `CallCrmController`. Migratsiya `V90__calls.sql`.
> Sozlamalar `app.calls.*` (avto-lid yoqiq, yozuv ≤ 50 MB, retention 180 kun, FCM o'chiq). Yangi lid manbasi `PHONE_CALL` ("Qo'ng'iroq").

**Ruxsat:** ilova va CRM — SA, A, SH, SM (boshqalar **403**). SM — faqat o'z qo'ng'iroqlari (boshqasi **404**, ro'yxatda filtr
majburan o'zi); qarz summasi — faqat SA/A. Qurilmalar ro'yxati / revoke — faqat SA.
**Ilova avtorizatsiyasi:** `/api/calls/app/**` — alohida zanjir (`CallsSecurityConfig`, `@Order(2)`), sarlavha `X-Device-Token`
(admin JWT u yerda **401**). `X-App-Version` < `min-supported` → **426** `calls.app.upgradeRequired`.

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `POST /api/calls/devices/register` `{deviceUid, model, androidVersion, appVersion, fcmToken?}` | SA, A, SH, SM (JWT) | **201** `{deviceId, deviceToken (bir marta!), user, syncFrom, settings}`. Bazada faqat SHA-256. Xodimning boshqa faol qurilmasi va shu telefondagi boshqa hisob revoke |
| `GET /api/calls/devices` | SA | `[{id, user, deviceUid, model, androidVersion, appVersion, active, createdAt, lastSeenAt, lastSyncAt, revokedAt, permissions, pushRegistered}]` |
| `DELETE /api/calls/devices/{id}` | SA | Revoke (qator qoladi) — ilova keyingi so'rovda **401** `calls.device.revoked` |
| `POST /api/calls/app/sync` `{calls: [{key, direction, phone, startedAt, durationSec}]}` | qurilma | ≤ 200; idempotent (`UNIQUE (device_id, device_call_key)`). Har element: `CREATED \| DUPLICATE \| SKIPPED (EXCLUDED, STAFF, NO_NUMBER, TOO_OLD) \| REJECTED`, `callId`, `contact {type, leadId, studentId, parentId, name, autoLeadCreated}`. Notanish raqamdan IN/MISSED → avtomatik lid (mas'ul — egasi, telefon bo'yicha dedupe). Hisoblagichlar va `errors[]` — 2026-12-06 bo'limi |
| `POST /api/calls/app/calls/{id}/recording` (multipart `file`, `sha256`, `durationSec?`) | qurilma | ≤ 50 MB audio; SHA-256 tekshiruvi (400 `calls.recording.sha256Mismatch`); takror o'sha hash — 200 `duplicate: true`; boshqa hash — **409** `calls.recording.exists` |
| `GET /api/calls/app/lookup?phone=` | qurilma | Kiruvchi qo'ng'iroq kartasi: `type` LEAD\|STUDENT\|PARENT\|UNKNOWN, `lead` / `student` (guruhlar, `debtor`, `debtDays`, `debtAmount` — faqat SA/A) / `children`, `lastCall`, `openTask`, `crmPath`; SM uchun boshqa operator lidi — `restricted: true`. Kesh 30 s |
| `PATCH /api/calls/app/calls/{id}/result` `{resultCode, note?, leadStageId?, nextTask?}` | qurilma | Lid: timeline izohi (`LeadService.addComment`), bosqich (`updateStatus`, V79 qoidalari), vazifa; o'quvchi: `calls.note` + o'quvchi vazifasi. Begona lidda bosqich/vazifa — **403** `calls.result.leadForbidden` |
| `GET /api/calls/app/requests/pending`, `POST /api/calls/app/requests/{id}/ack {status}` | qurilma | CRM so'rovlari; `DELIVERED \| DIALED \| CANCELLED`, takror — 200, yopilgan/eskirgan — **409** |
| `GET/PUT /api/calls/app/exclusions` | qurilma | Shaxsiy raqamlar (≤ 500), sinxron qilinmaydi |
| `GET /api/calls/app/lead-stages` | qurilma | `GET /api/lead-stages` bilan bir xil — natija ekrani uchun |
| `GET /api/calls/app/version` | ochiq (token ixtiyoriy) | `{latest, minSupported, apkUrl, downloadUrl, versionCode, …, device?}` — 2026-12-06 (2-qism): reliz maydonlari qo'shilgan |
| `POST /api/calls/app/heartbeat`, `POST /api/calls/app/logout` | qurilma | Ruxsatlar holati, FCM token; o'zini revoke |
| `POST /api/calls/requests` `{phone?, leadId?, studentId?, userId?}` | SA, A, SH, SM | **201** PENDING (TTL 120 s); faol qurilma yo'q — **409** `calls.request.noDevice`; boshqa xodimga — faqat SA/A/SH. FCM — `app.calls.fcm.enabled` (standart o'chiq) |
| `GET /api/calls/requests/{id}`, `POST /api/calls/requests/{id}/cancel` | SA, A, SH, SM | Holatni kuzatish / bekor qilish |
| `GET /api/calls?userId&from&to&direction&contactType&phone&page&size` | SA, A, SH, SM | `PageResponse<CallItem>` (yozuv holati bilan) |
| `GET /api/calls/{id}` | SA, A, SH, SM | `CallItem` |
| `GET /api/leads/{id}/calls`, `GET /api/students/{id}/calls` | SA, A, SH, SM | Lid / o'quvchi kartasi (lidga ruxsat ham tekshiriladi). TEACHER/ACC — **403** |
| `GET /api/calls/{id}/recording` | SA, A, SH, SM | Oqim, `Range` → **206**; retention o'chirgan — **410** `calls.recording.deleted` |
| `GET /api/calls/{id}/recording/link` → `GET /api/calls/recordings/stream?callId&exp&sig` | SA, A, SH, SM → ochiq | `<audio src>` uchun 10 daqiqalik HMAC havola |
| `GET /api/calls/stats?from&to` | SA, A, SH, SM | Xodim bo'yicha `total, incoming, outgoing, missed, rejected, talkSeconds, missedNotCalledBack` + `totals`; SM — faqat o'zi |

Ops: nginx'da yozuv yo'li uchun `client_max_body_size 55m` (hozir 10m), `spring.servlet.multipart.max-file-size` 50MB;
yozuvlar `/opt/crm/uploads/calls/yyyy/MM/` (ochiq `/api/files/**` bermaydi), retention har kecha 04:10 — [calls.md](../design/calls.md) §10.

## Yangilanishlar (2026-11-20, taklif va shikoyatlar — murojaatlar, V89)

> O'quvchi boti (@adizonestudents_bot) va Mini App orqali qabul, CRM'da ko'rib chiqish, javob yuboruvchiga bot orqali.
> Dizayn: [telegram-platform.md](../design/telegram-platform.md) §12; Mini App: [miniapp-api.md](../design/miniapp-api.md) §7b.
> Controller: `appeal/AppealController.java` (CRM), `appeal/AppAppealController.java` (Mini App). Migratsiya `V89__appeals.sql`.
> Buyurtmachi hali tasdiqlamagan — standartlar `app.appeals.*` (limit 5/kun, matn ≤ 3000, holat 30 daqiqa, prefiks `MRJ`).

**Ruxsat:** SecurityConfig `/api/appeals/**` — SA, A; qolgan rollar **403**. SA — hammasi; A — faqat `assignee` o'zi bo'lganlari
(boshqasi **404** `appeal.notFound`, ro'yxat / sanoq / hisobotda yo'q). TEACHER turidagi murojaat predmeti bo'lgan o'qituvchining
useri (SA yoki A bo'lsa ham) uni hech qachon ko'rmaydi va unga biriktirib bo'lmaydi.
**Anonimlik:** anonim murojaatda `sender = null`, ro'yxatda `senderName = null`; `telegram_chat_id` hech bir javobda yo'q.

| Endpoint | Rol | Tafsilot |
|---|---|---|
| `GET /api/appeals?status&type&assigneeId&from&to&q&page&size` | SA, A | `PageResponse<ListItem>`, yangilari oldin, `size` ≤ 100. `q` — raqam, matn, kontakt ismi / telefoni (o'quvchi ismi bo'yicha EMAS). `from/to` — yaratilgan sana (ISO). `ListItem`: `{id, number, type, status, anonymous, source: BOT\|MINIAPP, textPreview (≤200), senderName, assignee: {id, name}, teacher: {id, name}, messagesCount, lastMessageAt, createdAt, firstResponseAt, resolvedAt}`. 400 `appeal.status.invalid` / `appeal.type.invalid` / `appeal.date.invalidRange` |
| `GET /api/appeals/{id}` | SA, A | `{id, number, type, status, anonymous, source, language, text, sender, assignee, teacher, createdAt, updatedAt, firstResponseAt, resolvedAt, messages}`. `sender` (anonimda `null`): `{linked, kind: STUDENT\|PARENT\|TEACHER\|null, name, phone, student: {id, name}, parent: {id, name}}`. `messages`: `[{id, authorType: SENDER\|STAFF, author: {id, name}\|null, text, internal, delivered, createdAt}]` — ichki izohlar ham |
| `PATCH /api/appeals/{id}` `{status?, assigneeUserId?, teacherId?}` | SA, A | Faqat berilgan maydonlar; `assigneeUserId: null` / `teacherId: null` — tozalash. `status`: IN_PROGRESS / RESOLVED / REJECTED (NEW ga qaytish — 400 `appeal.status.invalidTransition`); RESOLVED/REJECTED → `resolvedAt` va yuboruvchiga bot xabari (`app.appeals.notify-sender-on-close`). `assigneeUserId` — faqat **SA** (A → 403 `appeal.assign.forbidden`), faol SA/A (400 `appeal.assignee.invalid`), predmet o'qituvchi emas (400 `appeal.assignee.isSubject`); yangi mas'ulga `APPEAL_NEW` (`assigned`). `teacherId` — faqat TEACHER turida (400 `appeal.teacher.typeMismatch` / `appeal.teacher.notFound`). Javob — `Detail` |
| `POST /api/appeals/{id}/messages` `{text, internal?}` | SA, A | STAFF xabari (≤ 3000). `internal=false` — yuboruvchiga bot (outbox, MANUAL: darhol, sokin soatda ovozsiz), "✍️ Javob yozish" tugmasi bilan; `delivered` = navbatga qo'yildi; birinchi javob `firstResponseAt`, NEW → IN_PROGRESS. `internal=true` — faqat xodimlar uchun, yuborilmaydi. Javob — `Message` |
| `GET /api/appeals/counts` | SA, A | `{new, inProgress}` — joriy xodim ko'radiganlari (sidebar badge) |
| `GET /api/appeals/stats?from&to` | SA, A | Standart — oxirgi 30 kun. `{from, to, total, byType: {SUGGESTION: n, …}, byStatus: {NEW: n, …}, responded, avgFirstResponseMinutes, resolved, avgResolutionMinutes}` (o'rtachalar — `null` agar yo'q). A — faqat o'ziniki |
| `GET /api/app/appeals`, `POST /api/app/appeals`, `POST /api/app/appeals/{id}/messages` | app JWT | [miniapp-api.md](../design/miniapp-api.md) §7b. 429 `appeal.limit` |
| `POST /api/admin/telegram/set-webhook` | SA | `allowedUpdates` endi `["message", "callback_query"]` — **deploydan keyin qayta chaqiring** |

Qo'ng'iroqcha turlari: `APPEAL_NEW`, `APPEAL_MESSAGE` (havola `/appeals/{id}`, `entityType = APPEAL`) — [notifications.md](../design/notifications.md) §4.

## Yangilanishlar (2026-11-19, jadvalda yopiq guruhlar, lid yopilganda vazifalar, to'lovni qabul qilgan xodim)

> Prod bug: dars jadvalida COMPLETED/CANCELLED guruhlar ko'rinardi. Sabab: guruh holati o'zgarganda (`GroupService.updateStatus`)
> `timetable` qatorlari o'chirilmaydi, `AcademicService` ning jadval so'rovlari (`TimetableRepository.findByDayOfWeekWithDetails*`,
> `findAll`, `findByTeacherScope`, `findByGroupId`, `findByTeacherId`, `findByClassEntityId`) esa guruh holati va `end_date` ni
> tekshirmasdi. Endi filtr o'qishda qo'llanadi. Sxema o'zgarmadi.

| Endpoint | Rol | O'zgarish |
|---|---|---|
| `GET /api/timetable/grid`, `GET /api/timetable/by-room` | SA, A, T | Standart holda faqat **ACTIVE/FORMING** guruhlar darslari va `end_date` si sanadan oldin bo'lmaganlari. Yangi **`date`** (ISO, ixtiyoriy): hafta kuni undan olinadi (`dayOfWeek` endi ixtiyoriy; ikkalasi berilsa mos kelishi shart, aks holda 400), `end_date < date` bo'lgan guruh darsi chiqmaydi; `date` berilmasa — bugun (Toshkent). Guruhsiz (eski sinf) yozuvlar avvalgidek |
| `GET /api/timetable`, `/group/{groupId}`, `/teacher/{teacherId}`, `/class/{classId}` | SA, A, T | Xuddi shu qoida, sana — bugun. `GET /api/timetable` filtri bazada (pagination to'g'ri) |
| yuqoridagilarning barchasi | **`includeClosed=true`** — faqat SA, A (T → **403**) | Filtrsiz: COMPLETED/CANCELLED va `end_date` o'tgan guruhlar ham. Standart `false` |
| `PATCH /api/leads/{id}/status`, `POST /api/leads/{id}/convert` | o'zgarmagan | Lid yopiq bosqichga (kind **REJECTED** yoki **CONVERTED**) o'tganda uning barcha OCHIQ vazifalari avtomatik **`CANCELLED`**: `result = "Lid yopildi"`, `completedBy` — bosqichni o'zgartirgan xodim, `completedAt` — vaqt. Bosqich o'zgarishi audit yozuvida `tasksCancelled: [id...]`. DONE vazifalarga tegilmaydi; "bajarildi" statistikasiga kirmaydi. Bosqich qaytarilsa vazifalar **tiklanmaydi**. `nextTask` berilsa u bekor qilishdan keyin yaratiladi (ochiq qoladi) |
| `PaymentResponse` (`POST /api/payments`, `GET /api/payments`, `/student/{id}`, bekor qilish va h.k.) | o'zgarmagan | Yangi **`receivedByName`** (String) — to'lovni qabul qilgan xodim (`payments.received_by`): "Ism Familiya", ism-familiya bo'sh bo'lsa login, noma'lum bo'lsa `null`. Termochek uchun |

## Yangilanishlar (2026-11-14, qisman saqlangan davomat — PARTIAL)

> Prod bug: guruhda kunga bitta yozuv bo'lsa ham `GET /api/attendance/group/{id}?date=` FAQAT yozuvlarni qaytarardi —
> qisman saqlangan kunda belgilanmagan o'quvchi ro'yxatdan yo'qolardi (guruh 27, 14.11.2026). Endi ro'yxat —
> `AttendanceRosterService` (Mini App bilan bir xil). Dars "olingan" — shu kuni faol o'quvchilarning HAMMASI belgilangan
> (`AttendanceDueService.marking`); bir qismi — qisman. Sxema o'zgarmadi.

| Endpoint | Rol | O'zgarish |
|---|---|---|
| `GET /api/attendance/group/{id}?date=` | o'zgarmagan | Ro'yxat = shu kuni faol yozilmalar (qo'shilgan, chiqmagan, muzlatilmagan; sinov ham) ∪ shu kungi yozuvlar, ism bo'yicha. Yozuvi yo'qlar — `id: null`, `status: null`, `notes: ""` |
| `GET /api/attendance/missing`, `/missing/my` | o'zgarmagan | Qisman dars ham ro'yxatda. `MissingDateItem`: yangi **`activeStudents`**, **`unmarkedStudents`**, **`partial`**. `MissingAttendanceResponse`: yangi **`partialCount`** (`missingCount` ga kiradi) |
| `GET /api/dashboard/director` → `attendance` | o'zgarmagan | `AttendanceSection.partial` (yangi). `planned = taken + partial + missing + upcomingToday`; `taken` — faqat to'liq olingan |
| `GET /api/dashboard/director/attendance/lessons` (`LessonRow`) | o'zgarmagan | Yangi holat **`PARTIAL`** (`?status=PARTIAL` filtri ham), yangi **`unmarkedStudents`** |

## Yangilanishlar (2026-11-11, oylik KPI metrikasi — SALES_HEAD yangi o'quvchilar pog'onalari, "≥" pog'onalar — V88)

> Buyurtmachi: SALES_HEAD oyligi = fiksa × stavka + oy davomida **markazga** kelgan yangi o'quvchilar soni bo'yicha
> pog'ona (masalan ≥100 → 1 000 000, ≥200 → 2 000 000, ≥300 → 4 000 000; eng yuqorisi, yig'ilmaydi; summalar qoidada).
> Migratsiya V88: `salary_rules.kpi_metric` (`ACTIVE_STUDENTS` | `NEW_STUDENTS`, standart `ACTIVE_STUDENTS`),
> `salary_rule_kpi_tiers.inclusive` (standart false). Mavjud admin qoidalari va pog'onalari o'zgarmaydi.
> Formulalar: [payroll-v2.md §14](../design/payroll-v2.md).

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `POST/PUT /api/salary-rules` | SA | Yangi ixtiyoriy **`kpiMetric`**: `ACTIVE_STUDENTS` (oy oxiridagi faol o'quvchilar; berilmasa shu) \| `NEW_STUDENTS` (oyda markazga kelgan yangi o'quvchilar — "yangi o'quvchi" ta'rifi, `attributed_user` bo'yicha emas). **`kpiTiers[]`** da yangi ixtiyoriy **`inclusive`**: `true` — "metrika ≥ threshold", `false`/null — "metrika > threshold" (avvalgidek). `kpiTiers` va `kpiMetric` endi **ADMIN va SALES_HEAD** uchun; SALES_MANAGER / TEACHER da `kpiTiers` yoki `kpiMetric: NEW_STUDENTS` → **400** `salaryRule.field.notApplicable` (avvalgidek). Eski `kpiThreshold`/`kpiBonus` — faqat ADMIN (SALES_HEAD da → 400). Takroriy chegara → 400 `salaryRule.kpiTiers.invalid`; noma'lum `kpiMetric` → 400. Javobda `kpiMetric`, `kpiTiers[].inclusive`; `kpiThreshold`/`kpiBonus` (eski "≥" ko'rinish) faqat ADMIN + `ACTIVE_STUDENTS` da (eng past pog'ona: "> N" → N + 1, "≥ N" → N), aks holda `null` / 0 |
| `GET /api/salary-rules`, `GET /api/salary-rules/{id}` | SA | Javobda `kpiMetric`, `kpiTiers[].inclusive` (mavjud qoidalarda `ACTIVE_STUDENTS`, `false`) |
| `GET /api/payroll/calculate*`, `POST /api/payroll/generate`, `/{id}/recalculate`, `GET /api/payroll/{id}` | SA, A, ACC (avvalgidek) | v3 (oktyabr 2026 dan): SALES_HEAD qoidasida pog'ona bo'lsa — `KPI` qatori (pog'onasiz SALES_HEAD — avvalgidek, KPI yo'q). `formula`: `"KPI: yangi o'quvchilar 214 ≥ 200 → 2 000 000"`, bajarilmasa `"KPI: yangi o'quvchilar 99 < 100 → 0"`; admin `"KPI: 520 > 500 → 1 000 000"` (o'zgarmagan) yoki "≥" pog'onada `"KPI: 520 ≥ 500 → …"`. `items.kpi` da yangi `metric` (`ACTIVE_STUDENTS` \| `NEW_STUDENTS`; eski snapshot'da null), `tiers[].inclusive`; `rule.kpiMetric`. `NEW_STUDENTS` da `totalActiveStudents` — null, soni `items.kpi.actual` da |

## Yangilanishlar (2026-11-11, davomat intizomida kelganlar; oxirgi guruh; o'quvchi oqimi va retention)

> Buyurtmachi: (A) "Davomat intizomi"dagi `11/11` (belgilangan/kutilgan) "11 kishi keldi" deb o'qilyapti; (B) chiqib
> ketganlar ro'yxatda "Guruhsiz"; (C) o'qituvchi/guruh kesimida oylik oqim, yo'qotish va retention. Sxema o'zgarmadi
> (migratsiya yo'q).

| Endpoint | Rol | O'zgarish |
|---|---|---|
| `GET /api/dashboard/director/attendance/lessons` (`LessonRow`) | o'zgarmagan | Yangi **`present`** (PRESENT + LATE), **`absent`** (ABSENT), **`excused`** (EXCUSED). `markedCount / activeStudents` — belgilangan / kutilgan, kelganlar emas. Hammasi bitta guruhlangan so'rovdan (N+1 yo'q) |
| `GET /api/students`, `GET /api/students/search` (`StudentResponse`) | o'zgarmagan | Joriy guruh yo'q bo'lsa (chiqib ketgan / muzlatilgan): **`lastGroup`** `{id, name, teacherId, teacherName}`, **`leftAt`** (`leave_date ?? exit_date`), **`exitReasonCode`**, **`exitReasonLabel`** (o'zbekcha). Oxirgi guruh — eng oxirgi YOPILGAN yozilma (`/left` bilan bir qoida); joriy guruh bo'lsa hammasi `null`. Batch (2 so'rov) |
| `GET /api/students?lastTeacherId=` | o'zgarmagan | Yangi filtr: joriy (ochiq) yozilmasi yo'q va oxirgi yopilgan yozilmasi shu o'qituvchi guruhida bo'lganlar; boshqa filtrlar bilan birga |
| `GET /api/students/left` (`LeftStudentResponse`) | o'zgarmagan | Yangi `lastTeacherId`, `lastTeacherName`, `exitReasonLabel`; query `?lastTeacherId=` |
| `GET /api/analytics/student-flow?month=YYYY-MM&teacherId=&groupId=` | SA, A (T, ACC — 403) | **YANGI.** `month` — standart joriy oy; noto'g'ri yoki kelajak — 400 `dashboard.param.invalid`. Javob: `{month, from, to, asOf, monthFinal, total, teachers[]}`; `teachers[]` — `FlowRow` + `groups[]` (guruh qatorlari). `FlowRow`: `teacherId`, `teacherName`, `groupId`, `groupName`, `groupStatus`, `startActive`, `joined`, `transferredIn`, `completed`, `leftWithReason`, `leftByReason{kod: soni}`, `leftNoReason`, `transferredOut`, `frozen`, `endActive`, `lost = leftWithReason + leftNoReason`, `potential = startActive + joined + transferredIn − completed − transferredOut`, `lostRevenue` (yo'qotilganlarning oylik narxi, chegirmadan keyin), `retentionNextMonth {paidStudents, retainedStudents, percent, final}`. Kesh 60 s |
| `GET /api/analytics/student-flow/students?month&teacherId&groupId&category=` | SA, A | **YANGI.** `category` = `lost` \| `leftWithReason` \| `leftNoReason` \| `completed` \| `joined` \| `transferredIn` \| `transferredOut` \| `frozen` (boshqasi — 400). Qator: `{studentId, studentName, phone, studentGroupId, groupId, groupName, teacherId, teacherName, category, date, reasonCode, reasonLabel, notes, monthlyPrice}`; `date` bo'yicha |

**Oqim ta'riflari** (`dashboard/StudentFlowService`): birlik — to'lovli YOZILMA (sinov kirmaydi; sinovdan o'tgan yozilma
`trial_converted_at` dan hisoblanadi). Yopilgan kun `leave_date ?? exit_date ?? frozen_from`. Chiqish turi mavjud kodlardan
(`RetentionMetricsService.exits`, KPI "saqlab qolish"): muzlatish (`frozen_from`, FROZEN, AUTO_ARCHIVE) → `frozen`;
TRANSFERRED → `transferredOut`; GRADUATED, yoki guruh COMPLETED/CANCELLED va chiqish `end_date` dan keyin, yoki yozilma
tugagan guruhda ochiq qolgan (`end_date` da) → `completed`; qolgani — ketish: aniq sabab (PRICE, SCHEDULE, MOVED_AWAY,
QUALITY, HEALTH, NO_TIME) yoki izoh/erkin matn → `leftWithReason`, aks holda `leftNoReason`. `transferredIn` — o'sha
o'quvchining TRANSFERRED bilan yopilgan to'lovli yozilmasidan keyingi (± 31 kun) yozilma. O'qituvchi — guruhning hozirgi
o'qituvchisi. Retention: shu oyda boshlangan, real to'lov (PAYMENT / TRANSFER_IN krediti) bilan to'liq yopilgan davri bor
o'quvchilardan keyingi oyda boshlangan shunday davri borlar (istalgan guruhda); keyingi oy tugamagan — `final = false`.
PER_LESSON yozilmalar retention'ga kirmaydi.

## Yangilanishlar (2026-10-25, davomatda qarzdor belgisi; qarzdorlarning bugungi davomati)

> Buyurtmachi: o'qituvchi davomatda qarzdorni ko'radi (darsdan chiqaradi), admin — qarzdor bugun kelgan-kelmaganini.
> Qarzdor ta'rifi — `DebtorService` (billing-v2 §4.5) bilan AYNAN bir xil: `DebtorService.debtFlags(groupId, studentIds, today)`
> — guruh bo'yicha BITTA so'rov (`StudentGroupRepository.findWithDebtByStudentIds`), ACTIVE doirasi, OVERDUE =
> `BillingStatusService.isOverdue`. Holat — bugungi (tanlangan sanadan qat'i nazar). Sxema o'zgarmadi (migratsiya yo'q).

| Endpoint | Yangi maydonlar | Izoh |
|---|---|---|
| `GET /api/attendance/group/{groupId}?date` (SA, A, T), `POST /api/attendance/mark` javobi | `debtor`, `debtSince`, `debtDays`, `debtAmount`, `studentDebtor`, `studentDebtSince`, `studentDebtDays`, `studentDebtAmount`, `otherGroupDebt` | `debtor*` — shu guruh yozilmasi; `studentDebtor*` — o'quvchi bo'yicha (boshqa guruhdagi qarz ham); `otherGroupDebt` — boshqa guruhda OVERDUE. **Summa** (`debtAmount`, `studentDebtAmount`) — faqat SA / ADMIN / ACCOUNTANT, **TEACHER uchun null**. Oylik jurnal (frontend `AttendanceJournalPage` — har sana uchun shu endpoint) ham shu maydonlar bilan |
| `GET /api/app/teacher/attendance/{groupId}`, `PUT` javobi (Mini App o'qituvchi) | `debtor`, `debtSince`, `debtDays`, `studentDebtor`, `studentDebtDays`, `otherGroupDebt`, `debtAmount` (har doim null) | [miniapp-api.md](../design/miniapp-api.md) §7 |
| `GET /api/payments/debtors?…&today=` (SA, A, ACC) | qatorda `todayStatus`, `lastAttendedOn`; `groups[]` da ham `todayStatus`, `lastAttendedOn` | `todayStatus`: `PRESENT` / `LATE` / `ABSENT` / `EXCUSED` (bugungi davomat), `NOT_MARKED` (bugun dars bor, davomat yo'q), `NO_LESSON`; o'quvchi qatorida — guruhlari ichida eng "kelgan" (shu tartib). `lastAttendedOn` — oxirgi PRESENT/LATE (barcha guruhlar). Filtr `today=present` — bugun kelgan (PRESENT + LATE) qarzdorlar; aniq holat nomi ham (`today=NOT_MARKED`); noto'g'ri — 400 `debtors.today.invalid`. `totalDebtors`, `totalDebt` — filtrdan keyingi to'plam |
| `GET /api/dashboard/director/debtors` | o'sha maydonlar | Filtr parametri yo'q (2026-12-17 dan `includeFrozen` — yuqoridagi bo'lim) |

## Yangilanishlar (2026-10-24, kitoblar ombori — 2-bosqich, V87)

> Dizayn: [cash-and-books.md](../design/cash-and-books.md) §2, §2.7. **Tannarx** (`avgCost`, `stockValue`, `unitCost`, `lineCost`,
> `totalCost`, `paidAmount`, `remaining`, `payments`, `cost`, `margin`, `giftsCost`) faqat SUPER_ADMIN javobida — boshqalarda
> maydon JSON da umuman yo'q (`@JsonInclude(NON_NULL)`, servisda rol tekshiruvi). Sotuv kassasi — sotuvchining o'z kassasi
> (1-bosqich a'zolik qoidasi: boshqa kassa — 404, biriktirilmagan — 400 `cash.noRegisterAssigned`).

| Endpoint | Rol | Izoh |
|---|---|---|
| `GET /api/study-levels` | SA, A, ACC, T | `[{id, language, code, name, sortOrder, active, giftBookItemId, giftBookTitle}]` |
| `POST /api/study-levels`, `PUT /{id}` | SA | `{language, code, name?, sortOrder, active, giftBookItemId}` — nom berilmasa `"<til> <KOD>"`; (til, kod) katta-kichik harfsiz UNIQUE (409 `book.level.duplicate`); `giftBookItemId` — shu darajadagi STUDY kitob (400 `book.level.giftBookInvalid`), `0` — olib tashlash |
| `GroupRequest.levelId`, `GroupResponse.levelId/levelName` | — | Yaratishda berilmasa — kursniki; tahrirlashda null — o'zgarmaydi, `0` — olib tashlash; yo'q daraja — 404 `book.level.notFound`. `CourseRequest/CourseResponse.levelId` — yangi guruh uchun standart |
| `GET /api/books?kind&levelId&active&lowStock` | SA, A, ACC | `[{id, kind (STUDY/FICTION), title, author, levelId, levelName, salePrice, stockQty, minStock, low, active, avgCost*, stockValue*}]`; `low` = `stockQty ≤ minStock` |
| `GET /api/books/{id}`, `/{id}/movements?page&size` | SA, A, ACC | Harakatlar: `{type (RECEIPT/SALE/GIFT/ADJUSTMENT), qtyDelta, qtyAfter, unitCost*, refType, refId, reason, createdByName, createdAt}` |
| `POST /api/books`, `PUT /api/books/{id}` | SA | `{kind, title, author, levelId, salePrice, minStock?, active}`; STUDY — daraja majburiy, FICTION — darajasiz; `minStock` standart: STUDY 30, FICTION 3 (`app.books.low-stock.study/fiction`); tur o'zgarmaydi |
| `POST /api/books/adjustments` | SA | `{bookItemId, qtyDelta, unitCost?, reason}` — boshlang'ich qoldiq (musbat + tannarx) yoki hisobdan chiqarish (manfiy); sabab majburiy; minus — 409 `book.stock.insufficient` |
| `GET /api/books/suppliers` | SA, A | Nomlar (kirim formasi) |
| `POST /api/books/suppliers`, `PUT /{id}` | SA | `{name, phone, note, active}` |
| `POST /api/books/receipts` | SA, A | `{supplierId, receiptDate?, note, lines:[{bookItemId, qty, unitCost?}]}` — ombor DARHOL ko'payadi. Admin `unitCost` yuborsa — 403 `book.cost.directorOnly`; tannarxsiz — `COST_PENDING` |
| `GET /api/books/receipts?supplierId&status`, `/{id}` | SA hammasi; A — o'zi kiritganlari | `ReceiptDto` (tannarx maydonlari — faqat SA) |
| `PUT /api/books/receipts/{id}/costs` | SA | `{lines:[{lineId, unitCost}]}` — hammasi to'ldiriladi → `UNPAID`; to'lov bo'lgan kirimda — 409 `book.receipt.costLocked` |
| `POST /api/books/receipts/{id}/payments` | SA | `{amount, cashRegisterId, paymentMethod, cashPart, cardPart, note}`, `Idempotency-Key`. Faqat DIRECTOR kassa (400 `cash.directorRegisterRequired`); `COST_PENDING` — 409 `book.receipt.costPending`; qarzdan ko'p — 400 `book.payment.exceedsDebt`; qisman — `PARTIAL`. Kassa EXPENSE `BOOK_PURCHASE` |
| `GET /api/books/reports/supplier-debts` | SA | `[{supplierId, supplierName, totalCost, paid, debt, costPendingReceipts}]` |
| `POST /api/books/sales` | SA, A, ACC | `{studentId? \| buyerName + buyerPhone, cashRegisterId, paymentMethod, cashPart, cardPart, lines:[{bookItemId, qty}], expectedTotal?}`, `Idempotency-Key` (takror — 200 + `idempotentReplay`). Narx serverdan, chegirma yo'q; o'quv + badiiy bitta chekda; `expectedTotal` mos kelmasa — 409 `book.sale.priceChanged`; ombor yetmasa — 409 `book.stock.insufficient`. Kassa INCOME `BOOK_SALE` (`cash_transactions.book_sale_id`) |
| `GET /api/books/sales?from&to&studentId`, `/{id}` | SA hammasi; A, ACC — o'z kassasidagilar | `SaleDto {receiptNumber, totalAmount, lines:[{bookTitle, kind, qty, unitPrice, lineTotal, unitCost*}], …}` |
| `GET /api/books/gifts/eligibility?studentId&studentGroupId` | SA, A, ACC | `{eligible, reason, firstVisitDate, firstVisitAssumed, studentGroupId, groupName, levelId, levelName, bookItemId, bookTitle, stockQty}`; `reason`: `ALREADY_GIVEN`, `NOT_FIRST_VISIT_DAY`, `NOT_FULLY_PAID`, `NO_LEVEL`, `NO_GIFT_BOOK`, `OUT_OF_STOCK` |
| `POST /api/books/gifts` | SA, A, ACC | `{studentId, studentGroupId?}` — shart qulf ostida qayta tekshiriladi; bajarilmasa — 409 `book.gift.notEligible` (`data.reason`). Ombor −1, kassaga yozilmaydi |
| `GET /api/books/gifts?from&to` | SA, A, ACC | `unitCost` — faqat SA |
| `GET /api/books/reports/stock?kind&levelId`, `/reports/low-stock` | SA, A, ACC | `BookDto` ro'yxati (faol kitoblar) |
| `GET /api/books/reports/sales?from&to&groupBy=ITEM\|KIND\|DAY` | SA, A, ACC (A — o'z kassasi) | `{rows:[{key, label, qty, revenue, cost*, margin*, costIncomplete*}], total, giftsCount*, giftsCost*}` |
| `GET /api/finance/report` | SA | + `bookSales`, `bookSalesByKind {STUDY, FICTION}`, `bookPurchases`; `netProfit = … + bookSales − bookPurchases` (kitob sotuvi `otherIncome` ga, xaridi `totalExpenses` ga kirmaydi) |
| `GET /api/analytics/overview` (SA) | — | Kitob sotuvi — `otherIncome` da, xaridi — `expenses` da (net hisobot bilan bir xil) |
| `GET /api/cash-registers/{id}/by-category`, topshirish preview `byCategory` | — | `BOOK_SALE` → `BOOK_SALE_STUDY` ("O'quv kitob") va `BOOK_SALE_FICTION` ("Badiiy kitob") qatorlari |
| `CashTransactionDto` | — | + `bookSaleId`, `bookSupplierPaymentId` |
| Qo'ng'iroqcha `BOOK_LOW_STOCK` | SA, ADMIN | Kamaygandan keyin `stockQty ≤ minStock` — kalit `lowstock:{bookId}:{kun}` (kuniga bitta), `link: /books` |

`*` — faqat SA javobida.

## Yangilanishlar (2026-10-18, kassa va ruxsatlar — 1-bosqich, V86)

> Dizayn: [cash-and-books.md](../design/cash-and-books.md) §0.1, §1. Ruxsat **bitta nuqtada** (`CashAccessService`): SA — hamma kassa;
> ADMIN va **ACCOUNTANT (endi admin kabi)** — faqat a'zo bo'lgan ADMIN kassa; boshqa kassa va Direktor kassasi — **404**;
> hech qaysi kassaga biriktirilmagan — **400** `cash.noRegisterAssigned`. To'lov, imtihon, qo'lda kirim/chiqim, xarajat — faqat a'zo kassaga
> (`recordIncome / recordExpense / recordReversal` ichida tekshiriladi). V86 + ops: [cash-and-books-deploy.md](../ops/cash-and-books-deploy.md).

| Endpoint | Rol (oldin → keyin) | Izoh |
|---|---|---|
| `GET /api/cash-registers` | SA, A, ACC (hammasi) → SA hammasi; A/ACC — o'z kassasi | `CashRegisterDto` + `kind` (`ADMIN`/`DIRECTOR`), `floatAmount` (razmen), `members[{userId, name, role}]` |
| `GET /api/cash-registers/my` | **yangi** — SA, A, ACC | To'lov / imtihon / xarajat dialoglari uchun faol, yoziladigan kassalar. Biriktirilmagan — 400 `cash.noRegisterAssigned` |
| `GET /api/cash-registers/{id}`, `/balance`, `/by-method`, `/transactions`, `/transactions/export` | A/ACC — faqat o'z kassasi (boshqasi **404**) | `/transactions` + query `category`; qatorda `category`, `handoverId` |
| `GET /api/cash-registers/{id}/by-category?from&to` | **yangi** — SA; A/ACC o'z kassasi | `[{category, name, direction, scope, amount}]` — kirim/chiqim − bekor qilingan; o'quvchi to'lovi, imtihon, oylik ham (kassa ko'rinishi) |
| `POST /api/cash-registers`, `PUT /{id}`, `PATCH /{id}/status`, `DELETE /{id}` | SA, A, ACC / SA, A → **SA** | body + `kind` (`ADMIN` standart / `DIRECTOR`), `floatAmount` (≥ 0, aks holda 400 `cash.register.floatNegative`) |
| `PUT /api/cash-registers/{id}/members` | **yangi** — SA | `{userIds: [..]}` — ro'yxat almashtiriladi; faqat ADMIN/ACCOUNTANT (400 `cash.members.invalidUser`), DIRECTOR kassaga — 400 `cash.members.directorRegister`; "bir admin — bitta kassa": boshqa kassadan ko'chiriladi |
| `POST /api/cash-registers/{id}/income` | kassa — a'zo | + `category` (standart `OTHER_INCOME`; admin — faqat DAILY; SYSTEM — 400 `cash.category.system`) |
| `POST /api/cash-registers/{id}/expense` | kassa — a'zo | + `category` (standart `OTHER_DAILY`). DAILY — admin o'z kassasidan; STRATEGIC — 403 `cash.category.directorOnly` (SA: faqat Direktor kassasidan, aks holda 400 `cash.directorRegisterRequired`). Nomi = kategoriya nomi |
| `POST /api/cash-registers/transfer` | SA, A, ACC → **SA** | Admin naqdni kunlik topshirish orqali o'tkazadi |
| `GET /api/cash-registers/{id}/handover/preview` | **yangi** — SA; A/ACC o'z kassasi | `{cashBalance, floatAmount, expectedCash = cashBalance − floatAmount, transactionCount, fromDate, toDate, previewHash, pendingHandoverId, lines[{paymentMethod, expectedIn, expectedOut, expectedNet}], byCategory[]}` — topshirilmagan yozuvlar aniq usul bo'yicha (CASH, CARD, TERMINAL, CLICK, PAYME, UZUM, OTHER) |
| `POST /api/cash-registers/{id}/handovers` | **yangi** — A/ACC o'z kassasi (SA ham) | `{declaredCash, note, previewHash}`, header `Idempotency-Key` (takror — 200 + `idempotentReplay`). 201 → `CashHandoverDto` (SUBMITTED). Ochiq topshirish bor — 409 `cash.handover.pending`; preview'dan keyin yangi yozuv — 409 `cash.handover.previewChanged` |
| `GET /api/cash-handovers?status&cashRegisterId&from&to&page&size` | **yangi** — SA hammasi; A/ACC o'z kassasiniki | Spring `Page<CashHandoverDto>` |
| `GET /api/cash-handovers/{id}` | **yangi** — SA; A/ACC o'z kassasiniki (boshqasi 404) | `CashHandoverDto {.., status, expectedCash, declaredCash, countedCash, cashDiff, lines[{.., actual, diff}], submittedByName, decidedByName}` |
| `POST /api/cash-handovers/{id}/accept` | **yangi** — SA | `{countedCash, actuals: {CARD: .., TERMINAL: .., CLICK: ..}, diffNote, targetCashRegisterId?}`. Naqd → Direktor kassasiga TRANSFER (`Topshirish (chiqim/kirim)`), farq → `CASH_SHORTAGE` / `CASH_SURPLUS` yozuvi (jarima yo'q), naqdsiz — faqat `diff`. Maqsad ko'rsatilmasa — yagona faol DIRECTOR kassa, aks holda 400 `cash.handover.targetRequired` |
| `POST /api/cash-handovers/{id}/reject` | **yangi** — SA | `{reason}` (≥ 3). Yozuvlar bo'shatiladi — admin qayta topshiradi |
| `GET /api/cash-handovers/report?from&to` | **yangi** — SA | Kassa bo'yicha: `count`, `countedCash`, `shortage`, `surplus` |
| `GET /api/cash-categories?direction` | **yangi** — SA hammasi; A/ACC — faqat faol DAILY | `[{code, direction, scope, name, active, sortOrder}]` |
| `POST /api/cash-categories`, `PUT /api/cash-categories/{code}` | **yangi** — SA | Yangi: DAILY / STRATEGIC (SYSTEM — 400); PUT: `name`, `sortOrder`, `active` (SYSTEM ni o'chirib bo'lmaydi) |
| `POST /api/expenses`, `/api/finance/expenses` | kassa — a'zo | `category` — `cash_categories.code` (String; avval enum). DAILY — admin, kassa majburiy (400 `expense.cashRegister.required`); STRATEGIC — SA (kassasiz yoki Direktor kassasi); SYSTEM (SALARY ...) — 400. Javob + `categoryName` |
| `GET /api/expenses`, `/api/finance/expenses` | SA hammasi; A/ACC — o'z kassasidagi DAILY | |
| `GET /api/finance/report` | SA, A, ACC → **SA** | + `otherIncome`, `refunds`, `cashShortage`, `expenseByScope {DAILY, STRATEGIC, SYSTEM}`. `totalExpenses` = kassadan chiqimlar kategoriya bo'yicha (oylik, qaytarishdan tashqari; eski kategoriyasiz yozuvlar ham) + kassasiz xarajatlar. `netProfit = totalIncome + examFees + otherIncome − totalExpenses − payrollPaid − refunds`. **O'tgan oylar raqamlari o'zgaradi** |
| `GET /api/analytics/overview` | SA, A | A uchun `finance: null`; SA — + `otherIncome`, `refunds` metrikalari, `net` hisobot bilan bir xil |
| `GET /api/analytics/dashboard`, `/revenue` (eskirgan) | SA, A → **SA** | |
| `GET /api/dashboard/director` | ACC: collections, debtors → ADMIN bilan bir xil | `collections`, `debtors` (va drill-down) — faqat SA |
| `POST /api/payroll/{id}/pay` | SA, A, ACC → **SA** | Kassa ko'rsatilsa — faqat DIRECTOR (400 `cash.directorRegisterRequired`) |
| `POST /api/students/{id}/refund-payout` | SA, A → **SA** | Faqat Direktor kassasidan |

## Yangilanishlar (2026-10-17, o'quvchi kanali: to'lov yaqinlashdi, dars eslatmasi, Mini App e'lonlari va sozlamalari — V85)

> Hammasi `NotificationService.dispatch` orqali ([notifications.md](../design/notifications.md) §4, §6–§7). O'quvchi / ota-ona bot flag'lari **standart O'CHIQ** (`app.notify.*`, [env.md](../ops/env.md)). V85: `app_notice_reads`, `app_notification_prefs`. E'lon auditoriyasi o'zgarmadi (`notice_target_roles` da `STUDENT` / `PARENT` allaqachon bor).

| Endpoint (Mini App, `ROLE_APP`) | Javob | Izoh |
|---|---|---|
| `GET /api/app/notices` | `ApiResponse<{items: [{id, title, content, noticeType, publishedAt, expiresAt, read}], unread}>` | Faqat `STUDENT` (identity SELF) / `PARENT` (identity PARENT) ga **aniq** qaratilgan faol e'lonlar; bo'sh ("hamma") auditoriya — yo'q |
| `POST /api/app/notices/{id}/read` | yangilangan ro'yxat | Idempotent; ko'rinmaydigan — **404** `app.notice.notFound` |
| `GET /api/app/notification-settings` | `ApiResponse<[{topic, enabled, available}]>` | `topic`: `absent`, `payment_overdue`, `payment_due_soon`, `lesson`, `notice`; `available` — server flag'i |
| `PUT /api/app/notification-settings` | o'sha | `{"lesson": false}` — qisman; noma'lum — **400** `app.notifySettings.unknownTopic`, `null` — **400** `app.notifySettings.valueRequired` |

| Bot hodisasi (`event_code`) | Qachon | Kimga | Kalit | Flag |
|---|---|---|---|---|
| `PAYMENT_DUE_SOON` | har kuni `app.notify.payment-due-soon.cron` (10:00): keyingi to'lov = bugun + `days-before` (3); ro'yxat/summa — `GET /api/payments/expected` bilan bir xil | ulangan ota-ona + o'quvchi | `due:{studentId}:{sana}:i{identityId}` | `app.notify.payment-due-soon.enabled` |
| `LESSON_REMINDER` | har 15 daqiqa: boshlanishiga `minutes-before` (120) qolgan dars; bayram / bekor — yo'q; sokin soatda — yuborilmaydi | shu kuni faol yozilmalar (sinov ham) | `lesson:{groupId}:{sana}:{studentId}:i{identityId}` | `app.notify.lesson-reminder.enabled` |
| `NOTICE_APP` | e'lon ko'rinadigan bo'ldi, auditoriyada `STUDENT` / `PARENT` | mos munosabatdagi ulangan identity'lar | `notice-app:{id}:i{identityId}` | `app.notify.notice-to-students.enabled` |

> E'lon chop etilganda xodimlarga `NOTICE_NEW` endi faqat auditoriyadagi **xodim** rollariga (`STUDENT` / `PARENT` chiqariladi; bo'sh auditoriya — barcha xodim rollari). `dispatch`: server flag o'chiq → `disabled`; foydalanuvchi o'chirgan → `optedOut` (`DispatchResult`).

## Yangilanishlar (2026-10-17, yagona bildirishnoma xizmati — V84)

> **`NotificationService.dispatch`** ([notifications.md](../design/notifications.md)) — barcha ogohlantirishlar bitta yo'ldan: xodim → qo'ng'iroqcha (`user_notifications` + STOMP) va Telegram'ga ulangan bo'lsa bot; o'quvchi/ota-ona → bot (`telegram_outbox`, `AppIdentityStudent` orqali). Eski `service/TelegramService` va `Parent.telegramChatId` **olib tashlandi** (davomat va qarz xabarlari ilgari faqat logga tushardi). Shablonlar — `messages*.properties` `notify.*` (uz asosiy, ru; bot xabari `AppIdentity.language` tilida). Yangi endpoint YO'Q.
> V84: `user_notifications.dedupe_key` (`UNIQUE (user_id, dedupe_key)` — takror himoyasi), `app_identities.language`, `telegram_outbox` holati `CANCELLED`.

| O'zgarish | Tafsilot |
|---|---|
| `POST /api/app/auth` | `Accept-Language` sarlavhasi (ixtiyoriy) → `AppIdentity.language` (`ru*` → `ru`, boshqasi → `uz`); yo'q bo'lsa Telegram `language_code`. Javob o'zgarmagan |
| `ParentRequest` | `telegramChatId` maydoni **olib tashlandi** (yuborilsa e'tiborsiz qoldiriladi) |
| STOMP `/user/queue/notifications` | yangi kadr `{type: "NOTIFICATIONS_READ", unreadCount}` — server tomonda o'qilgan qilinganda (ichki/EXTERNAL suhbat oxirigacha o'qildi) |
| `DirectorDigestService.Result.sent` | endi "outbox'ga qo'yilgan" (yetkazish — worker) |

| `type` (yangi) | Qachon | Kimga | `entityType` / `link` |
|---|---|---|---|
| `CHAT_INTERNAL` | ichki suhbatda yangi xabar (`/app/chat.send`); shu suhbat bo'yicha **o'qilmagani yangilanadi**; suhbat oxirigacha o'qilsa — o'qilgan | suhbatning boshqa faol a'zolari (yuboruvchidan tashqari); ulangan o'qituvchi — bot ham (5 daqiqada bitta) | `Conversation` / `/chat?conversation={id}` |
| `LEAD_ASSIGNED` | `PATCH /api/leads/{id}/assign` (mas'ul o'zgarganda); `POST /api/leads/bulk-assign` — **bitta** "Sizga N ta lid biriktirildi"; avto (Meta, sayt, standart mas'ul) — "Yangi lid biriktirildi" | yangi mas'ul (o'zini biriktirsa — yo'q) | `Lead` / `/leads?lead={id}`; ommaviy — `User` / `/leads?assignedUserId={id}` |
| `NOTICE_NEW` | e'lon ko'rinadigan bo'ldi (chop etilgan holda yaratildi yoki qoralama chop etildi); bir e'lon — bir marta (`notice:{id}`) | auditoriya rollaridagi faol xodimlar (bo'sh — hamma), muallifdan tashqari; ulangan o'qituvchi — bot ham | `Notice` / `/notices?notice={id}` |
| `TASK_DUE_SOON` | `TaskDeadlineReminderJob` (har 15 daqiqa, `app.tasks.reminder.enabled`): ochiq vazifa muddatiga ≤ 1 soat ("kun davomida"ga yo'q) | vazifa egasi (+ bot, ulangan bo'lsa) | `Task` / `/tasks?task={id}` |
| `TASK_OVERDUE` | o'sha job: muddati o'tgan (oxirgi 24 soat) | vazifa egasi (+ bot) | `Task` / `/tasks?task={id}` |

| Bot hodisasi (`event_code`) | Qachon | Kimga | Kalit |
|---|---|---|---|
| `STUDENT_ABSENT` | davomat ABSENT (bugun/kecha); ABSENT → boshqa holat — yuborilmagani `CANCELLED` | ulangan ota-ona va o'quvchining o'zi | `absent:{attendanceId}:i{identityId}` |
| `PAYMENT_OVERDUE` | 10:00 (`app.billing.reminder-cron`): OVERDUE kuni va keyin har `app.notify.payment-overdue.repeat-days` kunda (standart 1 — har kuni) | ulangan ota-ona va o'quvchi; ulanmagani sanaladi | `pay:{studentId}:{sana}:i{identityId}` |

> `STUDENT_ABSENT` va `PAYMENT_OVERDUE` bot xabarlari flag bilan, **standart O'CHIQ**: `app.notify.student-absent.enabled` (`APP_NOTIFY_STUDENT_ABSENT_ENABLED`), `app.notify.payment-overdue.enabled` (`APP_NOTIFY_PAYMENT_OVERDUE_ENABLED`). O'chiq — outbox'ga yozilmaydi, faqat log; xodimlar qo'ng'iroqchasiga ta'sir yo'q.
| `DIRECTOR_DIGEST` | 20:00, `app.dashboard.digest.enabled` | `app.dashboard.digest.chat-ids` | `digest:{sana}:c{chatId}` |

> Telegram xatolari (`TelegramOutboxWorker`): `last_error` — haqiqiy javob (tokensiz); **403** → FAILED, qayta urinilmaydi, chatning qolgan xabarlari FAILED, identity `UNLINKED` (`BOT_BLOCKED`); **429** → `retry_after` hurmat qilinadi, urinish sanalmaydi, worker to'xtaydi; boshqa 4xx → darhol FAILED; 5xx/tarmoq → 1/5/30/120 daqiqa.

## Yangilanishlar (2026-10-02, phase 5)

> Bu hujjatning qolgan qismi oldingi holatda (qator raqamlari eskirgan bo'lishi mumkin). Quyidagi o'zgarishlar tegishli jadvallarga kiritilgan; to'liq ro'yxat va sabablar — [phase5-audit.md §14](phase5-audit.md).

| Endpoint | O'zgarish |
|---|---|
| Barcha "authenticated" yo'llar, `/ws` | Faqat STAFF (SA, A, SM, T, ACC). ST/P login → 403 `auth.roleNotAllowed` |
| Parol bilan bog'liq hamma joy | Parol 8–72 belgi; parol tiklansa/almashtirilsa eski access tokenlar 401 |
| `POST /api/users`, `create-for-teacher` | Band login → 409 `user.username.taken` ("200 ALREADY_EXISTS" yo'q) |
| `/api/users/**` (ADMIN aktor) | ADMIN/SA hisoblari va rollari — faqat SA (403) |
| `GET /api/users`, `GET /api/teachers` | `page` berilsa `PageResponse` + `q`, `role`/`status`, `active`; `page` yo'q — eski massiv |
| `PUT /api/teachers/{id}` | Qisman yangilash (yuborilmagan maydon o'zgarmaydi) |
| `DELETE /api/teachers/{id}`, PUT `status: INACTIVE` | Faol guruhlar bo'lsa 409 `teacher.hasActiveGroups` (`data.groups`) |
| `POST /api/teachers/{userId}/ensure-profile` | SKIPPED → 409 `teacher.profile.*` |
| `/api/notices/**` | Auditoriya `targetRoles`; lenta, `unread-count`, detal joriy rol bo'yicha |
| Imtihonlar | `eligible-students`, `register-student`, `calculate-payment` — TEACHER faqat o'z guruhlari; `changeReason` → `editNote` aliasi |
| `POST /api/contracts/generate` | Raqam `CTR-YYYY-NNNNN`, har yil 00001 dan |
| Har qanday endpoint | Baza cheklovi: 409 `error.conflict.*` / 400 `error.data.invalid`; yetishmagan parametr 400 `error.param.missing` |

## Yangilanishlar (2026-10-02, filtrlar va ta'til preview)

> Batafsil (javob shakli, xato kodlari): [leaves-exams-contracts-api.md](../design/leaves-exams-contracts-api.md) §1.8, §2, §4, §6.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/substitutions/my` | T | Query `from` (standart bugun), `to` (standart `from` + 1 yil, ko'pi bilan 1 yil). Endi o'qituvchi **asosiy yoki o'rinbosar** bo'lgan faol belgilar; har yozuvda `role`: `ORIGINAL` / `SUBSTITUTE`. 400 `substitution.range.invalid` / `substitution.range.tooLong` |
| `GET /api/exams` | SA, A, **ACC**, T | Query `groupId`, `from`, `to` (imtihon sanasi), `status` = `ACTIVE` (standart) / `UPCOMING` / `PAST` / `INACTIVE`. 400 `exam.status.invalid`, `exam.dates.invalid`. TEACHER — o'z guruhi yoki o'ziga biriktirilgan (guruhsiz ham) |
| `GET /api/exams/{id}` | SA, A, **ACC**, T | ACCOUNTANT o'qiy oladi; `GET /api/exams/{id}/eligible-students` ham (yaratish/tahrir/o'chirish/natijalar — 403) |
| `GET /api/contracts` | SA, A | Query `q` (o'quvchi ismi/familiyasi, telefoni yoki ota-ona telefoni, shartnoma raqami; `%`/`_` oddiy belgi), `from`, `to` (shartnoma sanasi). 400 `contract.dates.invalid` |
| `GET /api/leaves/{id}/deduction-preview` | SA, A | **Yangi.** Ta'til haqsiz deb hisoblanganda ayirma (PENDING ham), oylar bo'yicha `[{month, year, workDays, unpaidDays, fixedSalary, amount}]`; formula payroll bilan bir xil, bayram ish kuni emas; qoida yo'q → `fixedSalary`/`amount` null |

## Yangilanishlar (2026-10-03, phase 6 — "Tez orada" sahifalari)

> To'liq shartnoma: [phase6-api.md](../design/phase6-api.md). Migratsiya V65.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/analytics/overview` | SA, A | **Yangi.** Moliya, o'quvchilar, lidlar, guruhlar + oldingi davr va vaqt qatorlari |
| `GET /api/analytics/staff?role=TEACHER\|SALES\|ADMIN` | SA, A; SH — faqat `SALES` | **Yangi javob** (`role` bilan). `role` siz — eski javob, deprecated |
| `GET /api/analytics/dashboard`, `/revenue`, `/students`, `/marketing/sources`, `/staff/summary`, `/staff/{userId}/trend` | SA, A | **Deprecated** |
| `GET /api/homework?groupId&from&to`, `GET/PUT /api/homework/{id}/students` | SA, A, T (o'z guruhi) | Filtrlar, o'quvchilar bo'yicha holat/baho; fayl biriktirish; eski submission endpointlari deprecated va endi egalikni tekshiradi |
| `POST /api/groups/{fromId}/promote/preview`, `/promote` | SA, A | **Yangi.** Guruhga ommaviy ko'chirish, Idempotency-Key, audit `TRANSFER` |
| Chat `chat.*` matnlari | — | Argumentsiz 9 ta o'zbekcha matnda ikki apostrof xatosi tuzatildi |

## Yangilanishlar (2026-10-02, SALES_HEAD qarorlari)

> SH ning to'liq ruxsatlar jadvali — [§0.2a](#02a-sales_head-sh-effektiv-ruxsatlari).

| Endpoint | O'zgarish |
|---|---|
| `DELETE /api/tasks/{id}` | Begona vazifani faqat SA/A o'chiradi; SH (va SM) — faqat o'zi yaratganini. Avval SH hammasini o'chira olardi |
| `DELETE /api/leads/notes/{id}` | Begona izohni faqat SA/A o'chiradi; SH — faqat o'zinikini. Avval SH hammasini o'chira olardi |
| `GET /api/exams/{id}/eligible-students` | ACCOUNTANT ham (faqat o'qish). `/results` — ACC uchun yopiq |
| `POST /api/notices` | `targetRoles: ["SALES_HEAD"]` qabul qilinadi (avval ham enum bo'yicha qabul qilinardi; V60 eski `target_role` ko'chirishida ham SALES_HEAD bor) |
| `POST /api/leads/{id}/convert`, `/api/leads/operators`, dashboard operatorlari | O'zgarish yo'q — SH allaqachon bor edi, test bilan tasdiqlandi |

## Yangilanishlar (2026-10-03, onboarding holati — V67)

> Xodim qaysi frontend turlarini ("tour") ko'rganini saqlash. Jadval `user_onboarding (user_id, tour_key, seen_at)`, PK `(user_id, tour_key)`, FK `users` ON DELETE CASCADE. Batafsil — [Users](#users--controllerusercontrollerjava) jadvali.

| Endpoint | Rollar | Javob | Izoh |
|---|---|---|---|
| `GET /api/users/me/onboarding` | **barcha STAFF** (SA, A, SH, SM, ACC, T) | `ApiResponse<[{key, seenAt}]>`, `key` bo'yicha tartiblangan | Faqat joriy foydalanuvchi yozuvlari |
| `PUT /api/users/me/onboarding/{key}` | barcha STAFF | `ApiResponse<{key, seenAt}>` 200 | Idempotent: qayta chaqiruv xato emas, birinchi `seenAt` saqlanadi. Kalit noto'g'ri → 400 `onboarding.key.invalid`; 200 tadan ortiq kalit → 409 `onboarding.limit` |
| `DELETE /api/users/me/onboarding` | barcha STAFF | `ApiResponse<{deleted: n}>` 200 | Hammasini tozalash ("turlarni qayta ko'rish"); bo'sh bo'lsa `deleted: 0` |

## Yangilanishlar (2026-10-03, xodim bildirishnomalari — V71; Telegram ilova CRM endpointlari — V68–V70)

> **Bildirishnomalar markazi (CRM qo'ng'iroqchasi, phase5-audit S-04).** Jadval `user_notifications (user_id, type, title, body, link, entity_type, entity_id, read_at, created_at)`, FK `users` ON DELETE CASCADE; 90 kundan eskilari har kecha 04:00 da o'chiriladi. Legacy `notifications` jadvali (kodsiz, 0 qator, `read_at`/`link` yo'q) **ishlatilmaydi** va o'chirilmaydi (X-06 — alohida qaror).
> Bildirishnoma biznes amali **commit bo'lgandan keyin** yoziladi va push qilinadi (rollback — bildirishnoma yo'q); amalni bajargan xodimning o'ziga yuborilmaydi. Matn — faqat o'zbekcha, yozilish paytida tayyorlanadi.

| Endpoint | Rollar | Javob | Izoh |
|---|---|---|---|
| `GET /api/notifications/me?page&size` | **barcha STAFF** | `ApiResponse<PageResponse<{id, type, title, body, link, entityType, entityId, read, readAt, createdAt}>>` | Faqat o'zinikini, yangilari oldin; `page` 0 dan, `size` 1..100 (standart 20) |
| `GET /api/notifications/me/unread-count` | barcha STAFF | `{count}` | Qo'ng'iroqcha belgisi |
| `POST /api/notifications/{id}/read` | barcha STAFF | bitta bildirishnoma (`read: true`) | Idempotent; begona yoki yo'q → **404** `notification.notFound` |
| `POST /api/notifications/read-all` | barcha STAFF | `{updated: n}` | Faqat o'zinikini |
| STOMP `SUBSCRIBE /user/queue/notifications` | barcha STAFF | `{type: "NOTIFICATION", notification: {...yuqoridagi qator}, unreadCount}` | CH-01 oq ro'yxatiga qo'shildi (`ChatChannelInterceptor`); har sessiyaning o'z navbati |

| `type` | Qachon | Kimga | `entityType` / `link` |
|---|---|---|---|
| `APP_LINK_REQUEST` | Telegram ilovada yangi qo'lda ulash so'rovi | faol SA, A, SH | `AppLinkRequest` / `/app-link-requests` |
| `CHAT_EXTERNAL` | ilova foydalanuvchisi EXTERNAL suhbatga yozdi | suhbatning faol xodim a'zolari; shu suhbat bo'yicha **o'qilmagani yangilanadi** (har xabarga yangi qator emas) | `Conversation` / `/chat?conversation={id}` |
| `ABSENCE_NOTICE` | o'quvchi / ota-ona sabab bildirdi | guruh o'qituvchisi + shu kungi o'rinbosar (useri bo'lsa) | `AbsenceNotice` / `/attendance?groupId=&date=` |
| `ATTENDANCE_UNLOCK_REQUEST` | `POST /api/attendance/unlock-requests` (CRM yoki ilova) | faol SA, A | `AttendanceUnlockRequest` / `/attendance/unlock-requests` |
| `ATTENDANCE_UNLOCK_DECIDED` | `PATCH …/{id}/approve` yoki `/reject` | so'ragan o'qituvchi | `AttendanceUnlockRequest` / `/attendance?groupId=&date=` |
| `LEAVE_REQUEST` | `POST /api/leaves` | faol SA, A (ariza beruvchidan tashqari) | `Leave` / `/leaves/{id}` |
| `LEAVE_DECIDED` | `POST /api/leaves/{id}/approve` yoki `/reject` | ta'tildagi xodim (+ ariza bergan, boshqa bo'lsa) | `Leave` / `/leaves/{id}` |

`link` — frontend yo'li uchun ishora; ishonchli havola — `entityType` + `entityId`.

**Telegram ilova — CRM endpointlari** (batafsil: [miniapp-api.md](../design/miniapp-api.md) §8):

| Endpoint | Rollar | Izoh |
|---|---|---|
| `GET /api/app-link-requests?status` | SA, A, SH | Qo'lda ulash so'rovlari; `status` PENDING (standart) \| APPROVED \| REJECTED \| CANCELLED \| ALL |
| `POST /api/app-link-requests/{id}/approve` | SA, A, SH | Identity ulanadi, bot xabari; 409 `appLinkRequest.notPending` / `noMatch` |
| `POST /api/app-link-requests/{id}/reject` `{reason}` | SA, A, SH | Sabab majburiy (≤ 500) — ilovada `GET /api/app/link/manual/status` da va bot xabarida ko'rinadi |
| `GET /api/absence-notices?groupId&date` | SA, A, T | O'quvchi/ota-ona sabab bildirishlari; T — o'z guruhi yoki o'rinbosarlik kuni |
| `GET /api/attendance/group/{id}?date` | (o'zgarmagan) | Har qatorda `absenceNotice` yoki `null` |
| `/api/chat/**`, STOMP | (o'zgarmagan) | `type: EXTERNAL` suhbatlar (`externalTarget`, `externalStatus`); ilova xabarida `senderType: APP`, `senderId: null` |

## Yangilanishlar (2026-10-04, chiqib ketganlar / muzlatilganlar, o'qituvchi KPI oy bo'yicha — V72, kassa to'lov usullari bo'yicha)

> **Chiqib ketganlar.** `GET /api/students/left` ilgari `StudentResponse` qaytarardi — unda oxirgi guruh, chiqish sanasi va sababi umuman yo'q edi, `currentGroup*` esa faqat FAOL yozilmadan olinardi (chiqib ketganda doim null). Endi `LeftStudentResponse`. Ro'yxat a'zoligi o'zgarmagan: `students.status IN (LEFT, GRADUATED)`.
> **Muzlatilganlar.** Summa endi billing v2 ledger'idan (har muzlatilgan yozilma: Σ `balance_transactions.amount`), `students.balance` (barcha guruhlar yig'indisi) emas. Muzlatilgan yozilmasi bor, lekin boshqa guruhda o'qiyotgan (ACTIVE) o'quvchi ham ro'yxatda; ARCHIVED — yo'q.
> **O'qituvchi KPI.** Hamma ko'rsatkich oraliq (yoki oy) bo'yicha; maxraj 0 → `null` ("ma'lumot yetarli emas"), 100% emas. Yopilgan oy `teacher_kpi_monthly` (V72) snapshot'idan; har oyning 1-kuni 01:00 (Asia/Tashkent) da o'tgan oy yoziladi (`app.kpi.monthly-snapshot-cron`).
> **Kassa.** To'lov usuli guruhlari: `CASH`, `CARD`, `TERMINAL`, `ONLINE` (CLICK/PAYME/UZUM), `OTHER` (2026-10-05: `BANK` guruhi yo'q — eski BANK → `TERMINAL`). `CASH_AND_CARD` — `cashPart → CASH`, `cardPart → CARD`; qismsiz eski yozuv to'liq CASH (saqlangan `cash_balance` ham shunday). Guruh bazada saqlanmaydi — `payment_method` + `cash_part/card_part` dan hisoblanadi.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/students/left` | (o'zgarmagan) | `ApiResponse<List<LeftStudentResponse>>`: `id`, `firstName`, `lastName`, `fullName`, `phone`, `parentPhone`, `status`, **`lastGroupId`, `lastGroupName`, `lastStudentGroupId`, `leaveDate`, `exitReason`** (matn; yo'q bo'lsa kod nomi), `exitReasonCode`, `exitNotes`, `balance`, `debt`, `updatedAt`. Oxirgi guruh — eng oxirgi YOPILGAN yozilma (`leave_date ?? exit_date`, keyin id); yangi chiqqanlar tepada |
| `GET /api/students/frozen` | SA, A, ACC | `FrozenStudentResponse` + `studentStatus`, `totalRemaining`, `totalDebt`, **`enrollments[]`** `{studentGroupId, groupId, groupName, frozenFrom, balance, remainingAmount, debt, note}`. `balance` endi Σ muzlatilgan yozilmalar ledger qoldig'i; `frozenDate`/`lastGroup*` — eng oxirgi muzlatilgani |
| `GET /api/teachers/{id}/kpi`, `/me/kpi` | (o'zgarmagan) | Yangi query **`month=YYYY-MM`** (`from/to` o'rniga). Joriy oy — jonli (oy boshidan bugungacha), yopilgan — snapshot (yo'q bo'lsa jonli). Kelajak oy / noto'g'ri format → 400. Javobda `month`; `current` da `month`, `source` (`LIVE`/`SNAPSHOT`), `computedAt` va xom sonlar |
| `GET /api/teachers/kpi/ranking` | SA, A | Yangi query **`month=YYYY-MM`**; javobda `month`, `source` (`LIVE`/`SNAPSHOT`/`MIXED`), har qatorda `source`. `studentCount` — oraliq oxirida ochiq (sinovsiz) yozilmalar |
| `POST /api/teachers/kpi/snapshots?month=YYYY-MM` | **SA** | YANGI. Yopilgan oy snapshot'ini qayta hisoblaydi (ustidan yozadi, `source = MANUAL`). Joriy/kelajak oy → 400. Javob `{month, rows}` |
| `GET /api/cash-registers`, `/{id}` | (o'zgarmagan) | `CashRegisterDto.balanceByMethod: {CASH, CARD, TERMINAL, ONLINE, OTHER → summa}` |
| `GET /api/cash-registers/{id}/balance` | (o'zgarmagan) | `CashBalanceDto` + `byMethod[]` (`CashChannelSummaryDto`, `net` = qoldiq), `unattributedCash`, `unattributedNonCash` (saqlangan chelak − tranzaksiyalardan; boshlang'ich qoldiq / qo'lda o'zgarish), `reconciled` |
| `GET /api/cash-registers/{id}/by-method?from&to` | SA, A, ACC | YANGI. `CashChannelReportDto {cashRegisterId, from, to, channels[6], total}` — davr oqimi guruhlar bo'yicha |
| `GET /api/cash-registers/{id}/transactions`, `/export` | (o'zgarmagan) | Yangi query **`channel`** (guruh; noto'g'ri → 400). Har qatorda `channelAmounts` (`CASH_AND_CARD` → `{CASH, CARD}`). Eksportda oxirgi ustun "Usul guruhi" |
| `GET /api/finance/report` | (o'zgarmagan) | + `incomeByMethod`, `expenseByMethod` (6 kalit), `cashFlowByMethod[]` — barcha kassalar `cash_transactions` (kirim − bekor qilingan; chiqim − bekor qilingan; o'tkazma alohida) |

**KPI ko'rsatkichlari (oraliq `[from, to]`, `TeacherKpiService`):**

| Ko'rsatkich | Surat / maxraj | Maxraj 0 |
|---|---|---|
| `attendanceRate` | oraliqdagi belgilangan davomat: (PRESENT + LATE) / hammasi | `null` |
| `paymentRate` | `billing_periods`: muddati (`due_date`) oraliqda, natijasi ma'lum (to'langan yoki `grace_until` o'tgan) davrlardan to'langani | `null` |
| `onTimePaymentRate` | o'sha davrlardan `paid_on ≤ grace_until` | `null` |
| `retentionRate` | (oxirida ochiq + bitirgan) / (… + ketgan); ketgan — `ExitReasonCode.isChurn()` (TRANSFERRED/FROZEN/GRADUATED emas); sinov yozilmalari hisobga olinmaydi | `null` |
| `overallScore` | null bo'lmaganlari o'rtachasi; hammasi null → `null`, `insufficientData: true` | — |

Hali grace ichida va to'lanmagan davr (`periodsPending`) maxrajga kirmaydi. To'lov davri o'qituvchisi — `billing_periods.teacher_id` (davr yozilgandagi), bo'lmasa guruhning hozirgisi. `billing_hold`, qaytarilgan va PER_LESSON (davrsiz) hisobga olinmaydi — direktor dashboardi "Muddati kelgan to'lovlar" bilan bir xil ta'rif.

## Yangilanishlar (2026-10-04, hold'dagi yozilmalar CRM'dan — V77)

> Migratsiya qo'llanmagan (hold) yozilmalar — mavjud `POST /api/admin/billing/migration/apply-sg` mantiqi CRM uchun.
> Reja eng oxirgi qo'llangan migratsiya run parametrlari (T, G) bilan, **sof hisobda** (billing-v2 §9.7.1: davrlar R..T to'liq fee, kredit = PAID to'lovlar gross − balance_used, v1 PERIOD_CHARGE to'liq neytrallanadi; A14 almashtirish yo'q); run yo'q — 409 `migration.notApplied`.
> `POST /api/admin/billing/migration/apply-sg` ham shu sof hisob bilan yozadi: davrlar + `MIGRATION` (neytral oila) + kerak bo'lsa `MANUAL_ADJUST` `[held-net]` (`netAdjustment`, `migration_run_id` bilan — `revert-sg` uni ham qaytaradi). Bulk dry-run/apply o'zgarmagan. Qo'llangan SG lar tekshiruvi — docs/ops/held-review.md.
> Har qo'llash `billing_held_applications` ga yoziladi (kalit, sabab, langar oldin/keyin, reja hash, kim, qachon).

| Endpoint | Rollar | So'rov | Javob | Izoh |
|---|---|---|---|---|
| `GET /api/admin/billing/held` | **SA** | — | `ApiResponse<{migrationRunId, cutover, total, rows[]}>`; qator: `studentGroupId, studentId, studentName, phone, groupId, groupName, joinDate, paymentStartDate, paymentsCount, paymentsSum, paidNet, otherLedger, category, periods[{start, end, status, fee, amount}], charges, migrationAmount, netAdjustment, balanceBefore, balanceAfter, debtAfter, debtSinceAfter, statusAfter, nextPaymentDateAfter, anomalies[], blocking, planHash` | Faqat o'qiydi (dry-run). Reja — sof hisob (billing-v2 §9.7.1): `balanceAfter = paidNet + otherLedger − charges`, davrlar to'liq fee bilan |
| `POST /api/admin/billing/held/{sgId}/preview` | **SA** | body (ixt.) `{paymentStartDate}` | `ApiResponse<HeldRow>` (yuqoridagi qator) | Hech narsa yozmaydi; `paymentStartDate` — shu langar bilan reja. Hold emas — 409 `migration.sgNotHeld` |
| `POST /api/admin/billing/held/{sgId}/apply` | **SA** | header **`Idempotency-Key`** (majburiy, ≤ 100); body `{reason (majburiy, ≤ 1000), paymentStartDate?, expectedPlanHash?}` | `ApiResponse<{studentGroupId, migrationRunId, anchorBefore, anchorAfter, reason, replay, after: HeldRow}>` | `paymentStartDate` berilsa — avval langar o'rnatiladi, keyin apply-sg (davrlar, MIGRATION, hold olinadi, bugungacha accrual). `expectedPlanHash` ≠ joriy reja → 409 `billing.held.planChanged`. O'sha kalit bilan takror → o'sha natija (`replay: true`), boshqa SG uchun → 409 `billing.held.idempotencyConflict`. 400 `billing.held.idempotencyKeyRequired` / `billing.held.reasonRequired` |

Qo'lda bajariladigan skriptlar: **V76** (eski qoida bilan saqlangan oxirgi davr oxiri → langar kuni panjarasi, faqat qisqartiradi,
qaytarilganlarga tegmaydi), **V77** (`billing_held_applications`, UNIQUE `idempotency_key`).

## Yangilanishlar (2026-10-04, buyurtmachi billing qoidalari R1–R5)

> To'liq: [billing-v2.md §14](../design/billing-v2.md). Javob shakllari o'zgarmagan (faqat `expected` da yangi `debt`); o'zgargani — ma'no.

| Endpoint / joy | O'zgarish |
|---|---|
| Qarzdor ta'rifi (hamma joyda: `GET /api/payments/debtors`, `/debtors/summary`, dashboard, analitika, KPI, imtihon ruxsati, Telegram eslatma) | **R1:** `due_date ≤ bugun` va to'liq to'lanmagan (chala ham) — qarzdor. `app.billing.grace-days` standarti **0** (ilgari 3), qoida `today − debt_since ≥ grace`. `PENDING` holati faqat grace > 0 da |
| `GET /api/payments/expected` | **R2:** har hisoblanadigan yozilma uchun bitta qator, sana > bugun, standart oraliq ertadan bugun+30 gacha. Qarzdor keyingi davri bilan ro'yxatda qoladi, `students[].debt` — joriy qarz (yangi maydon). Summa: qarzsizda §4.3, qarzdorda keyingi davr narxi |
| Accrual, snapshot `nextPaymentDate`, `expected` | **R3:** davr boshi guruh `end_date` ga teng yoki keyin bo'lsa — davr ochilmaydi, kutilmaydi. Oxirgi qisman davr — to'liq narx (o'zgarmagan) |
| `POST /api/groups/students`, lid konvertatsiyasi, import | **R5:** `paymentStartDate` berilmasa — `joinDate` (ilgari bugun) |
| `POST /api/payments` (sinovdagi o'quvchi) | **R5:** to'lovliga o'tkazishda langar = bugun (o'tkazilgan kun), `paymentDate` emas |
| Telegram qarz eslatmasi, direktor "bugun yangi qarzdor" | Qarzdor bo'lgan kun (grace 0 da — muddat kuni), keyin har 3 kunda |
| Mavjud langarlar (`payment_start_date ≠ join_date`) | Avtomatik o'zgartirilmaydi — [docs/ops/anchor-fix.md](../ops/anchor-fix.md) |
| Davr kalendari (accrual, preview, `nextPaymentDate`, `expected`) | **QAROR 1 (§14.7):** keyingi davr = langar kuni, oyda yo'q bo'lsa oy oxiri (29.09 → 29.10; ilgari 29–31 → oy oxiri). Keyingi davr — oxirgi yozilgan davr boshidan keyingi langar kuni; eski qoida bilan saqlangan oxir (29.09–30.10) yangi davr yozilganda qisqartiriladi (tuzatish: avval saqlangan oxir + 1 → 31.10 chiqardi). Mavjud oxirlar — V76 |
| Qarz sanasi (`debtSince`, `daysOverdue`) | Migratsiya qilingan SG da v1 PERIOD_CHARGE + MIGRATION neytral juftligi (yig'indi 0) FIFO sanasiga ta'sir qilmaydi — qarz v2 davri sanasidan (ilgari v1 debet sanasi chiqishi mumkin edi). Summa o'zgarmaydi |
| V75 | **QAROR 2:** `billing_periods.grace_until = due_date` (mavjud qatorlar, eski +3) — "o'z vaqtida to'lov" (dashboard, KPI) muddat kunigacha. Keyin yopilgan oylar uchun `POST /api/teachers/kpi/snapshots?month=` |

## Yangilanishlar (2026-10-04, belgilanmagan davomat; V74)

> Davomat qaysi darslarga majburiy — yagona `AttendanceDueService`. Dars: jadval (yoki EXTRA / MOVED ning yangi kuni),
> bayram va CANCELLED / MOVED (asl kun) emas; sana ≥ `max(group.start_date, guruhdagi eng erta join_date, oraliq boshi)`;
> shu kuni kamida bitta faol o'quvchi (qo'shilgan, `d < leave_date`, `d < frozen_from`). Ilgari faqat hafta kuni va
> 30 kun orqaga qaralardi — 29.09 da boshlangan guruh 05.09 dan "belgilanmagan" ko'rsatardi; bayram/istisno hisobga olinmasdi.

| Endpoint | O'zgarish |
|---|---|
| `GET /api/attendance/missing`, `/missing/my` | Javob shakli o'zgarmagan; kunlar yuqoridagi qoida bo'yicha. `from` berilmasa — bugun − 30 kun (lekin guruh boshlanishidan oldin emas). EXTRA / ko'chirilgan darslar ham kiradi |
| `GET /api/teacher/dashboard` → `todayLessons` | Bayram, bekor/ko'chirilgan dars, boshlanmagan yoki faol o'quvchisiz guruh — ro'yxatda yo'q; bugunga ko'chirilgan / EXTRA dars — bor |
| `GET /api/app/teacher/today` | O'tiladigan (PLANNED / EXTRA) dars shu qoidadan o'tmasa — ko'rsatilmaydi (CANCELLED / MOVED ma'lumot sifatida qoladi) |
| V74 (`teacher_kpi_monthly`) | UNIQUE (teacher_id, month_start) yo'q bo'lsa qo'shadi (dublikatlar NOTICE bilan, eng yangisi qoladi); V72 ham shu holatni qamraydi |

## Yangilanishlar (2026-10-04, o'quvchi holati yozilmalardan — V73)

> `students.status` endi yozilmalardan kelib chiqadi (`StudentStatusService`, har yozilma/ledger amalidan keyin):
> faol yozilma bor → `ACTIVE`; faqat muzlatilgan → `FROZEN`; ochiq yozilma qolmadi → oxirgi yopilgan yozilma sababi
> bo'yicha `GRADUATED` / `SUSPENDED` / `LEFT` (admin qo'ygan `ARCHIVED`/`FINISHED`/`SUSPENDED` saqlanadi). Mavjud
> qatorlar — V73 (qo'lda, idempotent).

| Endpoint | O'zgarish |
|---|---|
| `POST /api/groups/{g}/remove-student` | Holat `reason` matnidan emas: boshqa guruhda o'qiyotgan o'quvchi `reason: LEFT` bilan chiqsa ham `ACTIVE` qoladi; oxirgi guruhdan har qanday sabab (yoki faqat `reasonCode`) bilan chiqsa `LEFT` (`GRADUATED`/`SUSPENDED` — sabab shunday bo'lsa) |
| `DELETE /api/groups/{g}/students/{s}` | remove-student bilan bitta yo'l: oxirgi guruh bo'lsa `LEFT`, holat tarixi yoziladi (ilgari holat o'zgarmasdi) |
| `POST /api/groups/students` | LEFT/GRADUATED/FROZEN o'quvchi qayta qo'shilsa → `ACTIVE`, tarixda `reason: ENROLLED` |
| `DELETE /api/students/{id}` | Faol yozilmalar yopiladi (accrual, `exit_reason = LEFT`), muzlatilganlari yakunlanadi (`frozen_from` → null, ledger o'zgarmaydi) → `LEFT`. Ilgari faqat `status = LEFT` yozilardi, guruhlar ochiq qolardi |
| `PUT /api/students/{id}` | Guruh almashtirish eski yozilmani umumiy yopish yo'li bilan yopadi (`TRANSFERRED`); yuborilgan `status` yozilmalarga zid bo'lsa (masalan faol guruh bor, `LEFT`) qoida ustun. Holat o'zgarsa tarix (`PROFILE_UPDATE`) |
| `POST /api/students/{id}/transfer-group`, freeze/unfreeze | Mantiq o'zgarmagan; tarixdagi `fromStatus` endi amaldan oldingi holat (ilgari ba'zan `FROZEN → FROZEN`) |

## Yangilanishlar (2026-10-05, BANK to'lov usuli → TERMINAL — V78)

> Buyurtmachi qarori: BANK alohida to'lov turi emas — TERMINAL bank to'lovi ma'nosida. `PaymentMethod.BANK` enum'da
> faqat eski yozuvlarni o'qish uchun qoladi; V78 bazadagi BANK yozuvlarini TERMINAL ga o'tkazadi (audit_logs da bitta
> yozuv, `username = 'V78'`, `details_json` — jadval → soni va id lar). Invariant (prod-schema-check): BANK soni 0.

| Endpoint | O'zgarish |
|---|---|
| `POST /api/payments` (+ preview), `POST /api/cash-registers/{id}/income`, `/{id}/expense`, `POST /api/cash-registers/transfer`, `POST /api/payroll/{id}/pay`, `POST /api/expenses` va `POST /api/finance/expenses` (kassa bilan, `paymentMethodForCash`), refund payout, imtihon to'lovi | `paymentMethod` (yoki `paymentMethodForCash`, eski nom `BANK_TRANSFER` ham) = `BANK` → **400** `payment.method.bankNotAccepted` (uz/ru/en, `Accept-Language`): "BANK to'lov usuli endi qabul qilinmaydi — bank orqali to'lov uchun TERMINAL ni tanlang" |
| `GET /api/cash-registers/{id}/balance`, `/{id}/by-method`, `GET /api/cash-registers` | `byMethod[]` / `channels[]` — **5 qator** (CASH, CARD, TERMINAL, ONLINE, OTHER); `balanceByMethod` da `BANK` kaliti yo'q; eski BANK yozuvlari TERMINAL da (`methods` ro'yxatida `BANK` ham ko'rinadi) |
| `GET /api/cash-registers/{id}/transactions?channel=` | `channel=BANK` → **400**; `channel=TERMINAL` eski BANK qatorlarini ham qaytaradi. `paymentMethod=BANK` filtri (usul bo'yicha) o'zgarmagan — V78 dan keyin bo'sh |
| `GET /api/finance/report` | `incomeByMethod`, `expenseByMethod`, `cashFlowByMethod` — `BANK` kaliti yo'q, eski BANK → TERMINAL |


## Yangilanishlar (2026-10-05, to'lov sanasi qoidasi; to'lovni tahrirlash/bekor qilish — faqat SA)

> **Sana qoidasi** (`PaymentDatePolicy`, Toshkent "bugun"i): sana > bugun → **400** `payment.date.future` (hamma rollar);
> sana < bugun → faqat **SUPER_ADMIN**, boshqalarga **403** `payment.date.pastNotAllowed`; berilmasa — bugun.
> Qo'llanadi: `POST /api/payments` va `/preview` (`paymentDate`), `POST /api/cash-registers/{id}/income` va `/{id}/expense`
> (`transactionDate`), `POST /api/expenses` va `POST /api/finance/expenses` (`expenseDate`). Imtihon to'lovi
> (`POST /api/exams/{id}/registrations`), kassalar o'tkazmasi, `POST /api/payroll/{id}/pay` va
> `POST /api/students/{id}/refund-payout` sana qabul qilmaydi — har doim bugun.
> Mavjud kelajak sanali yozuvlar: `docs/ops/future-dated.sql` (read-only).
>
> **Tahrirlash / bekor qilish** — faqat SUPER_ADMIN: `SecurityConfig` (`PAYMENT_EDIT` matcher, umumiy qoidalardan oldin)
> va servisda ham; boshqalarga **403** `payment.edit.superAdminOnly` (uz/ru/en, `{code, message}` — CodedException
> shaklida). Sabab majburiy (3–500); har bekor qilish `audit_logs` ga (`PAYMENT_CANCEL`, kim, `details_json`:
> `status` eski → yangi, `cancelReason`). To'lov **yaratish** (bugungi sana bilan) rollari o'zgarmagan.
> `PUT/PATCH/DELETE /api/payments/**` va kassa tranzaksiyasini tahrirlash endpointlari hozir YO'Q — URL qoidasi
> kelajakdagilarini ham yopadi. `CashRegisterService.deleteExpense` endpointsiz (o'lik kod) — servisda SA tekshiruvi.

| Endpoint | Oldin | Keyin | Izoh |
|---|---|---|---|
| `POST /api/payments/{id}/cancel` | URL: SA, A, SH, SM, ACC; `@PreAuthorize` SA | **SA** (URL + `@PreAuthorize` + servis) | 403 kodi endi `payment.edit.superAdminOnly`; sabab 3–500; audit summary'da summa ham |
| `PUT` / `PATCH` / `DELETE /api/payments/**` | yo'q (URL: SA, A, SH, SM, ACC; DELETE: SA, A) | **SA** | endpoint yo'q — oldindan yopilgan |
| `POST /api/exams/{id}/registrations/{regId}/cancel` | SA, A, ACC | to'langan (`feeStatus = PAID`) — **SA** (servis); to'lovsiz — SA, A, ACC | URL bo'yicha ajratib bo'lmaydi; audit: `status`, `feeStatus` (PAID → REFUNDED), `cancelReason` |
| `POST /api/payroll/{id}/cancel` | URL: SA, A, ACC; `@PreAuthorize` SA; servis SA (`payroll.cancel.forbidden`) | **SA** (URL + servis) | 403 kodi endi `payment.edit.superAdminOnly`; audit: `status`, `cancelReason` |
| `PUT/PATCH/DELETE /api/cash-registers/transactions/**`, `/api/cash-registers/*/transactions/**` | yo'q | **SA** | endpoint yo'q — oldindan yopilgan |
| `POST /api/payments`, `/preview`; kassa kirim/chiqim; xarajat | SA, A, ACC | o'zgarmagan | o'tgan sana — faqat SA (403), kelajak — 400 |
| `POST /api/students/{id}/balance-adjust`, `/balance-transfer`, `/api/admin/repair/**` | SA | o'zgarmagan | allaqachon faqat SA |

## Yangilanishlar (2026-10-09, lid bosqichida vazifa majburiyligi — V79)

> amoCRM qoidasi: `lead_stages.requires_task = true` bosqichda turgan lidda kamida 1 ta **OCHIQ** vazifa bo'lishi shart.
> Faqat `kind = OPEN` bosqichlar — CONVERTED/REJECTED da bayroq yoqilgan bo'lsa ham e'tiborsiz. Qoida AMAL paytida
> tekshiriladi (eski lidlar retroaktiv bloklanmaydi, shu bosqichga qayta saqlash — masalan summa tahriri — ham erkin).
> Buzilsa **400** `lead.task.required` (uz/ru/en). `nextTask` amal bilan **bitta tranzaksiyada** yaratiladi.
>
> `nextTask` (yangi shakl, `NextTaskRequest`): `title` (majburiy, ≤ 255), `dueAt` (majburiy, kelajakda —
> `task.dueAt.future`), `assigneeId` (majburiy; SALES_MANAGER faqat o'zini, faol operator rollari), `comment?`
> (→ `description`), `type?` (standart CALL), `allDay?`.
>
> Avtomatik kirgan lidlar **bloklanmaydi**: boshlang'ich bosqich `requires_task` bo'lsa va ochiq vazifa bo'lmasa —
> "Yangi lid: bog'lanish" (CALL, `dueAt` = hozir + 15 daqiqa, `createdBy = null`), mas'ul — lid operatori.
> Meta lidi biriktirilmagan, mas'ul — `meta.task-assignee-user-id` (forma vazifasi bilan bir xil sozlama).
> Mas'ul topilmasa vazifa **yaratilmaydi** (`tasks.assigned_to` NOT NULL) — lid `taskMissing = true` bo'lib turadi.
> Qamrov: `POST /api/leads/public`, Meta webhook/backfill, Excel import (`/api/leads/import/execute`), shuningdek
> kanbandagi tez qo'shish `POST /api/leads`.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET/POST/PUT /api/lead-stages` | o'qish — STAFF; yozish — SA, A | `requiresTask` (boolean) — so'rovda ixtiyoriy (null — o'zgarmaydi, yaratishda `false`), javobda doim |
| `PATCH /api/leads/{id}/status` | SA, A, SH, SM | Tana: `{status, amount?, nextTask?}`. Yangi bosqich `requires_task` va lidda ochiq vazifa yo'q → `nextTask` shart (aks holda 400 `lead.task.required`); boshqa holatda berilsa ham yaratiladi |
| `PATCH /api/tasks/{id}/complete` | SA, A, SH, SM | Lidning OXIRGI ochiq vazifasi va bosqich `requires_task` → `nextTask` shart. `nextTask` eski shakli saqlangan (`type?, title?, dueAt, allDay?`) + yangi ixtiyoriy `assigneeId` (berilmasa — meros), `comment` |
| `PATCH /api/tasks/{id}/cancel` | SA, A, SH, SM (mas'ul yoki to'liq huquq) | **YANGI.** Tana ixtiyoriy: `{reason?, nextTask?}` → `status = CANCELLED`, `result = reason`. Oxirgi ochiq vazifa qoidasi `/complete` bilan bir xil. Javob — `TaskResponse` |
| `DELETE /api/tasks/{id}` | muallif yoki SA/A | Tana endi ixtiyoriy: `{nextTask?}` — OCHIQ va oxirgi vazifa o'chirilsa shart. Yopilgan (DONE/CANCELLED) vazifani o'chirish — erkin |
| `GET /api/leads`, `GET /api/leads/{id}`, status/yaratish javoblari (`LeadResponse`) | — | Yangi: `openTaskCount` (long), `taskMissing` (boolean: bosqich `requires_task` va `openTaskCount = 0`). `nextTaskDueAt` avvaldan bor |
| `GET /api/leads/stats/without-task` | SA, A, SH, SM (SM — faqat o'z lidlari) | **YANGI.** Query: `status?` (faqat ro'yxat filtri), `requiredOnly?` (faqat `requires_task` bosqichlar), `page`, `size` (≤ 100). Javob: `{total, requiredTotal, byStage: [{status, statusLabel, requiresTask, count}], leads: PageResponse<LeadResponse>}`. Vazifasiz = yopilmagan bosqich + ochiq vazifa yo'q (`/api/tasks/stats.noTask` bilan bir xil ta'rif); `byStage` — barcha OPEN bosqichlar voronka tartibida (0 lari bilan) |

## Yangilanishlar (2026-10-09, o'quvchi manbasi va manba statistikasi — V79)

> `students.source` (VARCHAR 30) + `students.source_note` (VARCHAR 255). Qiymatlar — lid manbalari bilan bir xil
> (`WEBSITE, INSTAGRAM, FACEBOOK, TELEGRAM, YOUTUBE, TARGET, SELF_CALL, FORMER_STUDENT, OFFLINE, LEAD`) +
> `REFERRAL, WALK_IN, OTHER` (`SourceCatalog`). Lid konvertatsiyasida `leads.source` AYNAN ko'chiriladi (katalogda
> bo'lmasa ham); qo'lda — ixtiyoriy, katalogdan tashqari qiymat → **400** `student.source.invalid`.
> Eski `marketingSource` (enum) tegilmagan. Eski o'quvchilar: `docs/ops/student-source-backfill.sql` (preview + UPDATE, qo'lda).

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `POST /api/students`, `PUT /api/students/{id}`, `POST /api/groups/{groupId}/students/create-and-add` | o'zgarmagan | Yangi ixtiyoriy `source`, `sourceNote` (≤ 255). Tahrirda `source: null` — o'zgarmaydi, `""` — tozalaydi |
| `POST /api/leads/{id}/convert` | o'zgarmagan | Yaratilgan o'quvchida `source = UPPER(lead.source)` |
| `GET /api/students` | o'zgarmagan | Yangi query `source` (vergul bilan bir nechta, registrsiz; `UNKNOWN` — manbasizlar). Berilsa `search`/`status`/o'qituvchi doirasi bilan birga qo'llanadi |
| `GET /api/students/**` javoblari (`StudentResponse`, `StudentDetailResponse`) | — | `source`, `sourceNote` |
| `GET /api/enums/student-sources` | STAFF | **YANGI.** `[{value, label}]` — label joriy tilda |
| `GET /api/analytics/sources` | SA, A | **YANGI.** Query: `from?`, `to?` (ISO sana; standart — oy boshi…bugun; ≤ 366 kun, aks holda 400 `analytics.period.invalid`), `groupBy` = `SOURCE` (standart) / `META_FORM` (400 `analytics.sources.groupBy.invalid`), `includeImported?` (standart false). Kogorta: `[from 00:00, to+1 00:00)` (Asia/Tashkent) da yaratilgan lidlar, hozirgacha. Javob: `{from, to, groupBy, includeImported, total, rows[]}`, qator: `{key, label, leads, visited, converted, firstPayments, revenue, conversionPercent}` — `visited` = `leads.visited_at` (VISITED qadami/birinchi davomat), `converted` = o'quvchi bor, `firstPayments` = PAID `cash_amount > 0` to'lovi bor, `revenue` = Σ `cash_amount` (bugungacha), `conversionPercent` = lid → birinchi to'lov (lid 0 bo'lsa null). `UNKNOWN` qatori ("Noma'lum" / META_FORM da "Meta formasiz") doim bor va oxirida; META_FORM da `label` — `meta_lead_forms.name` |
| `GET /api/analytics/students-by-source` | SA, A | **YANGI.** Faol o'quvchilar (kamida bitta `student_groups.is_active = true AND leave_date IS NULL`) `source` bo'yicha: `{asOf, total, rows: [{source, label, students, percent}]}`, `UNKNOWN` oxirida |

## Yangilanishlar (2026-10-09, profil — o'z hisobim)

> `/api/users/me`, `/me/avatar`, `/me/password` — **barcha xodim rollari** (SA, A, SH, SM, ACC, T); `SecurityConfig` da
> `/api/users/**` (SA/A) qoidasidan OLDIN. Foydalanuvchi faqat tokendan — boshqaning hisobiga yo'l yo'q.
> Eski `/api/auth/me`, `/api/auth/profile`, `/api/auth/profile/photo`, `/api/auth/change-password` o'zgarmagan.

| Endpoint | O'zgarish |
|---|---|
| `GET /api/users/me` | **YANGI.** `{id, fullName, firstName, lastName, username, role, phone, avatarUrl, createdAt, lastLoginAt, teacherId}` — `teacherId` bog'langan o'qituvchi profili (`teachers.user_id`) bo'lsa |
| `PUT /api/users/me` | **YANGI.** Qisman: `firstName?`, `lastName?` (≤ 100, bo'sh bo'lmasin), `phone?` (`PhoneDeserializer`: "+998 90 123 45 67" → `+998901234567`; `""` — olib tashlash). `username`/`role` yuborilsa ham e'tiborsiz. Audit: UPDATE User |
| `POST /api/users/me/avatar` | **YANGI.** Multipart `file` — mavjud rasm tekshiruvi (jpg/jpeg/png/webp/gif, sarlavha, o'lcham) + **≤ 2 MB** (aks holda 400 `user.avatar.tooLarge`). Javob `MyProfileResponse` (`avatarUrl` = `/api/files/...`) |
| `POST /api/users/me/password` | **YANGI.** `{currentPassword, newPassword}` (8–72). Noto'g'ri joriy → **400** `user.password.invalid`. Muvaffaqiyat: token versiyasi oshadi (eski access tokenlar 401), barcha refresh tokenlar bekor; javobda joriy sessiya uchun YANGI `AuthResponse` (`accessToken`, `refreshToken`). `@Audited` (UPDATE User, "Parol o'zgartirildi") |

## Yangilanishlar (2026-10-10, yangi lidlar uchun standart mas'ul; tasks.auto_created — V80)

> Sozlama `settings.leads.default_assignee_user_id` (mavjud kalit → matn jadvali). Kirgan lid mas'ulsiz bo'lsa unga
> biriktiriladi (`lead_assignments` da tarix, `assignedBy = null`); keyin boshlang'ich bosqich `requires_task` bo'lsa
> "Yangi lid: bog'lanish" vazifasi ham unga (V79 qoidasi — bosqich talab qilmasa vazifa yaratilmaydi).
> Mas'ul tanlash tartibi: **Meta** — `meta.task-assignee-user-id` → standart mas'ul; **`/api/leads/public`** va
> **kanban tez qo'shish** (`POST /api/leads`, operator tanlanmagan bo'lsa) — standart mas'ul. **Excel import o'zgarmagan.**
> Sozlama bo'sh, yoki sozlangan foydalanuvchi keyinroq nofaol / roli mos emas — avvalgi xulq (lid mas'ulsiz, vazifasiz).
>
> `tasks.auto_created` (V80): "Yangi lid: bog'lanish", Meta forma qo'ng'iroq vazifasi va tuzatish vazifasi — `true`.
> Lid mas'uli almashganda shu lidning OCHIQ `auto_created` vazifalari yangi mas'ulga o'tadi (qo'lda yaratilganlar va
> yopilganlar — joyida; biriktirish olib tashlansa — tegilmaydi).

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/settings/leads/default-assignee` | SA, A | **YANGI.** `{userId, fullName, role, active, valid}` — sozlanmagan bo'lsa `userId = null`; `valid = false` — foydalanuvchi endi nofaol/roli mos emas (biriktirilmaydi) |
| `PUT /api/settings/leads/default-assignee` | SA, A | **YANGI.** `{"userId": 12}` yoki `{"userId": null}` (tozalash). Faol `SALES_MANAGER` / `ADMIN` / `SUPER_ADMIN` bo'lmasa (yoki topilmasa) — **400** `lead.defaultAssignee.invalid`. Audit: UPDATE Settings |
| `POST /api/leads/public`, `POST /api/leads`, Meta webhook/backfill | — | Javobda `assignedUserId` standart mas'ul (Meta: avval `meta.task-assignee-user-id`) bo'lishi mumkin |
| `PATCH /api/leads/{id}/assign` | SA, A, SH (2026-10-11 dan — faqat SA, SH) | Yangi mas'ulga lidning OCHIQ `auto_created` vazifalari ham o'tadi; ASSIGN audit yozuvida `autoTasksReassigned` (vazifa id lari) |
| `TaskResponse` (barcha `/api/tasks/**`, `/api/leads/{id}/tasks`) | — | Yangi `autoCreated` (boolean) |
| `POST /api/admin/repair/leads-missing-tasks?dryRun=true\|false` | SA | **YANGI.** `dryRun` standart **true** (hech narsa yozilmaydi). Qamrov: `requires_task` bosqichdagi, ochiq vazifasi yo'q lidlar. Mas'uli bor → unga "Bog'lanish" (CALL, `auto_created = true`, `dueAt` = bugun 18:00, o'tgan bo'lsa ertaga 10:00 — Asia/Tashkent); mas'uli yo'q → standart mas'ul bo'lsa lid unga biriktirilib vazifa; bo'lmasa o'tkazib yuboriladi. Har lid alohida tranzaksiyada (ichida qayta tekshiriladi). Javob: `{dryRun, dueAt, total, created, assignedToDefault, skippedNoAssignee, skippedAlreadyOk, failed, byStage: [{status, statusLabel, total, created, assignedToDefault, skippedNoAssignee}], errors[]}` (`dryRun` da `created` — yaratiladigan). Audit: REPAIR Lead (faqat `dryRun=false`) |

## Yangilanishlar (2026-10-10, guruh tugash sanasi — R3 bilan bog'liq tuzatishlar)

> R3 (billing-v2 §14.3): `end_date` kuni yoki keyin boshlanadigan davr yozilmaydi. Prod'da guruhlar `end_date < start_date`
> bilan kiritilgan (07.01.2026 < 07.09.2026) — ularning yozilmalarida davrlar yozilmay, o'quvchilar qarzdorlarda ham,
> kutilayotganlarda ham chiqmagan. Kod: `billing/GroupEndDateService.java`, DTO `dto/response/GroupEndDateDtos.java`.
> Migratsiya yo'q.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `POST /api/groups`, `PUT /api/groups/{id}` | SA, A | **Validatsiya:** `endDate` berilsa `endDate > startDate`, aks holda **400** `group.endDate.beforeStart` (args: tugash, boshlanish `dd.MM.yyyy`). Holat ACTIVE/FORMING (PUT da `status` bo'sh — joriy holat) va `endDate < bugun` (Toshkent) → **400** `group.endDate.past`. `endDate = bugun` va `null` — ruxsat; COMPLETED/CANCELLED da o'tgan sana — ruxsat. Tahrirlashda tekshiruv har doim ishlaydi: buzilgan guruhni sanani to'g'rilamasdan saqlab bo'lmaydi |
| `PATCH /api/groups/{id}/status` | SA, A | ACTIVE/FORMING ga o'tkazishda guruh `endDate < bugun` → **400** `group.endDate.past`. COMPLETED/CANCELLED ga — har doim mumkin (noto'g'ri sanali guruhni ham yopish uchun) |
| `PUT /api/groups/{id}`, `PATCH /api/groups/{id}/status` | SA, A | **`endDate` yoki holat o'zgarsa — shu tranzaksiyada hisob tiklanadi:** guruhning har ochiq yozilmasi (o'quvchi → yozilma qulfi, id o'sishida) `AccrualService.accrueLocked` dan o'tadi — langardan (0 davrli yozilma ham) yoki oxirgi yozilgan davrdan bugungacha yetishmagan davrlar `PERIOD_CHARGE` bilan (`effective_date = period_start`, ko'pi bilan 24), snapshot (qarz, `debt_since`, keyingi to'lov) yangilanadi. `billing_hold` dagi yozilmaga davr yozilmaydi (avval held apply-sg). Qisqartirishda hech narsa o'chirilmaydi. Billing o'chiq bo'lsa — o'tkazib yuboriladi (kunlik job yozadi). Audit (UPDATE Group): `changes` da `endDate`, `status`, yozilgan bo'lsa `billingCatchUp` ("N yozilma, M davr, X so'm: sg#… sanalar"), summary "…; hisob tiklandi — M davr, X so'm". Javob shakli o'zgarmagan |
| `GET /api/groups/{id}/end-date-impact?endDate=YYYY-MM-DD` | SA, A | **YANGI.** Faqat o'qiydi. `endDate` berilmasa — tugash sanasisiz. Validatsiya create/update bilan bir xil (400 `group.endDate.beforeStart` / `group.endDate.past`); guruh yo'q → 404. Javob: `{groupId, groupName, status, startDate, currentEndDate, newEndDate, today, enrollments: [{studentGroupId, studentId, studentName, skipReason, periods: [{start, end, amount}], charge, balanceBefore, balanceAfter, debtAfter, debtSinceAfter, statusBefore, statusAfter, debtorBefore, debtorAfter, nextPaymentDateBefore, nextPaymentDateAfter, nextPaymentAmountAfter}], totals: {enrollments, affected, periods, amount, debtorsBefore, debtorsAfter, held}}`. Ochiq yozilmalar (faol yoki muzlatilgan). `skipReason`: `HOLD`, `FROZEN`, `TRIAL`, `PER_LESSON`, `NO_ANCHOR`, `GROUP_STATUS` yoki `null`. Davrlar — aynan accrual yozadiganlar (`AccrualService.planWithGroupEnd`); "oldin" — joriy `end_date` bilan jonli hisob (saqlangan snapshot emas); qarzdor = holat `OVERDUE`; qarzda `nextPaymentDateAfter` = `debtSinceAfter` |
| `GET /api/groups/attention` | SA, A | **YANGI.** Faqat o'qiydi. ACTIVE/FORMING guruhlar: `endDate ≤ bugun` yoki `endDate ≤ startDate`. Javob: `{today, groups, stoppedEnrollments, rows: [{groupId, groupName, status, startDate, endDate, endBeforeStart, openEnrollments, stoppedEnrollments, heldEnrollments, missedPeriods, missedAmount}]}`. `stoppedEnrollments` — R3 sababli to'xtagan (tugash sanasisiz bugungacha davr yozilardi, joriy sana bilan — yo'q); hold'dagilar alohida `heldEnrollments`. Dashboard'ga ulanmagan (u yerda ogohlantirish mexanizmi yo'q) |

## Yangilanishlar (2026-10-10, oxirgi davr darslar bo'yicha — V81)

> Buyurtmachi qoidasi: guruh davr o'rtasida tugasa (`period_start ≤ end_date < period_end`), oxirgi davr summasi
> `min(c, uzs(c / billing.lessons_per_month) × darslar)`; darslar — guruh jadvali bo'yicha `[period_start, end_date]`,
> bayram va bekor qilingan darslar chiqariladi, EXTRA qo'shiladi. Sozlama `settings.billing.lessons_per_month` (standart 12).
> Jadvalsiz guruh — to'liq `c`. PER_LESSON — tegilmaydi. Batafsil: [billing-v2.md §14.3.1](../design/billing-v2.md).
> Misol: c = 3 000 000, davr 26.10–25.11, tugash 10.11, 7 dars → **1 750 000** (7 × 250 000).
> Migratsiya V81: `billing_periods.prorated_lessons INT NULL`, `lesson_price NUMERIC(12,2) NULL` + sozlama qatori.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| Accrual (kunlik job, to'lov, guruhga qo'shish va h.k.), `POST /api/payments/preview` | — | Oxirgi davr `PERIOD_CHARGE` darslar bo'yicha; ledger izohi `"26.10.2026–25.11.2026 (7 dars × 250 000)"` |
| `GET /api/payments/expected` | SA, A, ACC | `amount` oxirgi davrda darslar bo'yicha (oldindan to'lov qoldig'i ayirilgan holda). Qatorda yangi **`proratedLessons`** (Integer) va **`lessonPrice`** — to'liq davrda `null` |
| Snapshot (`nextPaymentAmount` — o'quvchi kartasi, ro'yxatlar, Mini App) | — | Keyingi to'lov oxirgi davrga tushsa — darslar bo'yicha summa |
| `GET /api/students/{id}/balance-history` (va boshqa `BalanceHistoryItemDto`) | — | `billingPeriod` endi `{start, end, amount, proratedLessons, lessonPrice}` (oxirgi ikkisi to'liq davrda `null`) |
| `GET /api/groups/{id}/end-date-impact` | SA, A | `periods[]` da `lessons`, `lessonPrice`; har qatorda yangi **`recalculated[]`** — `{periodId, studentGroupId, start, end, oldAmount, newAmount, diff, oldLessons, newLessons, lessonPrice, chargeTxId}` (yozilgan oxirgi davr yangi sana bilan); `charge` va `balanceAfter` farqni ham o'z ichiga oladi; `totals.recalculated` |
| `PUT /api/groups/{id}`, `PATCH /api/groups/{id}/status` | SA, A | `end_date`/holat o'zgarganda (catch-up ichida, shu tranzaksiyada) yozilgan oxirgi davr qayta hisoblanadi: farq oshsa — qo'shimcha `PERIOD_CHARGE`, kamaysa — `PERIOD_REFUND` (balansga), `effective_date = period_start`, `related_tx_id` = asl charge; davr `amount`, `prorated_lessons`, `lesson_price` yangilanadi. Audit (UPDATE Group) `billingCatchUp`: `"… [sana eski→yangi]"`, summary "…, N qayta hisob, X so'm" |
| `POST /api/admin/repair/prorate-last-periods?dryRun=true\|false` | SA | **YANGI.** `dryRun` standart **true** (hech narsa yozilmaydi). Qamrov: CHARGED, migratsiyadan bo'lmagan davr ichiga guruh tugash sanasi tushadi yoki avval darslar bo'yicha hisoblangan; summasi qoidadan farq qiladi. `dryRun=false` — farqlar yuqoridagi mexanizm bilan, har yozilma alohida tranzaksiyada (qulf ostida qayta rejalanadi); takroriy chaqiruv — `periods: 0`. Billing o'chiq bo'lsa (`dryRun=false`) — 503 `billing.maintenance`. Javob: `{dryRun, candidates, enrollments, periods, totalDiff, failed, rows: [{studentGroupId, studentId, studentName, groupId, groupName, groupEndDate, periodId, periodStart, periodEnd, oldAmount, newAmount, diff, oldLessons, lessons, lessonPrice}], errors[]}`. Audit: REPAIR BillingPeriod (faqat `dryRun=false`) |

## Yangilanishlar (2026-10-10, oylik v3 — dars turi, chala to'lov, stavka, KPI pog'onalari — V82)

> Buyurtmachi qarorlari 2026-10-10, **oktyabr 2026 oyligidan** (`app.payroll.v3-from`; undan oldingi oylar — eski formula,
> `calculationDetails.version = 2`). Formulalar: [payroll-v2.md §14](../design/payroll-v2.md). Migratsiya V82
> (`payroll.teacher_id` NULL + egasi CHECK, `groups/courses/billing_periods.lesson_type`, `salary_rules.per_student_individual`,
> `employment_rate`, `salary_rule_kpi_tiers`). Individual guruhlarni belgilash — `docs/ops/group-lesson-type-backfill.sql`.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `POST /api/groups`, `PUT /api/groups/{id}` | SA, A | Yangi ixtiyoriy **`lessonType`**: `GROUP` \| `INDIVIDUAL` (registr muhim emas). Yaratishda berilmasa — kursniki, u ham bo'lmasa `GROUP`; tahrirda berilmasa o'zgarmaydi. Noto'g'ri → **400** `group.lessonType.invalid`. `GroupResponse.lessonType` (barcha guruh javoblari) |
| `POST /api/courses`, `PUT /api/courses/{id}` | SA, A | Yangi ixtiyoriy **`lessonType`** — yangi guruh uchun standart (bo'sh — `null`). Noto'g'ri → **400** `course.lessonType.invalid`. `CourseResponse.lessonType` |
| `POST/PUT /api/salary-rules` | SA | Yangi: **`perStudentIndividual`** (TEACHER; `perPayingStudent` — guruh o'quvchisi), **`employmentRate`** (0 < r ≤ 1, standart 1; boshqacha → **400** `salaryRule.employmentRate.invalid`), **`kpiTiers`** `[{threshold, bonus}]` (ADMIN; shart "faol > threshold", eng yuqori bajarilgani; takroriy chegara → **400** `salaryRule.kpiTiers.invalid`). `kpiTiers` berilmasa eski `kpiThreshold`/`kpiBonus` ("≥") bitta pog'ona `threshold − 1` ga aylanadi. Javobda `perStudentIndividual`, `employmentRate`, `kpiTiers`; `kpiThreshold`/`kpiBonus` — eski ko'rinish (eng past pog'ona + 1). TEACHER dan boshqa rolda `perStudentIndividual`, ADMIN dan boshqada `kpiTiers` → 400 `salaryRule.field.notApplicable` |
| `GET /api/payroll/calculate*`, `POST /api/payroll/generate`, `/{id}/recalculate`, `GET /api/payroll/{id}` | SA, A, ACC (avvalgidek) | Oktyabrdan `calculationDetails.version = 3`. TEACHER: qatorlar `PER_PAYING_STUDENT` (guruh), yangi **`PER_INDIVIDUAL_STUDENT`**; birlik — o'quvchi shu oyda to'lagan ulush (real pul: PAYMENT va guruh ko'chirishdagi TRANSFER_IN; chala to'lov qismi, qolgani to'langan oyda; darsbay — to'langan / (dars narxi × 12)). Individual o'quvchi bor, ulushi belgilanmagan → hisoblanmaydi, kod **`INDIVIDUAL_SHARE_MISSING`** (generate'da `skipped`). ADMIN/SOTUV: `FIXED` = fiksa × stavka (ta'til shundan), yangi o'quvchi bonusi stavkasiz, KPI pog'onalari; "faol" — oy oxirida ACTIVE + shu oy davri real to'lov bilan (to'liq/qisman, oldindan ham) qoplangan yoki darsbay shu oyda to'lagan. Har qatorda **`formula`** (masalan `"Guruh 23.4286 × 180 000"`, `"Fiksa 4 000 000 × 0.75"`, `"KPI: 520 > 500 → 1 000 000"`); `items.paidPeriods[]`: `lessonType, periodAmount, paidInMonth, paidTotal, unit, partial`; `items.lessonEnrollments[]`: `lessonType, paidInMonth, monthlyEquivalent`; `items.kpi`: `bonus, tiers`; `rule`: `perStudentIndividual, employmentRate, kpiTiers` |
| `POST /api/payroll/{id}/approve` | SA, A (avvalgidek) | DRAFT oy versiyasida bo'lmasa (oktyabrdan v2 qoralama) → **409** `payroll.recalculateRequired` — avval qayta hisoblash |
| Admin / sotuv oyligi (generate) | — | `payroll.teacher_id = NULL` bilan saqlanadi (V82; ilgari prod'da NOT NULL xatosi) |

## Yangilanishlar (2026-10-11, lid mas'uli — faqat SA va SALES_HEAD; ommaviy biriktirish)

> Buyurtmachi qarori 11.10.2026. Ruxsat ikki qatlamda bir xil: `SecurityConfig` (umumiy `/api/leads/**` qoidasidan oldin)
> va `@PreAuthorize`. Lidni ko'rish, tahrirlash, bosqich, izoh va boshqa lid ruxsatlari o'zgarmagan; `GET /api/leads/operators`
> — avvalgidek SA, A, SH. Lid yaratishda operator tanlash (`POST /api/leads`, `assignedUserId`) ham o'zgarmagan.

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `PATCH /api/leads/{id}/assign` | **SA, SH** | Ilgari SA, A, SH. Endi **ADMIN va SALES_MANAGER → 403** (biriktirish, almashtirish va olib tashlash — `{"userId": null}`). Mantiq o'zgarmagan |
| `POST /api/leads/bulk-assign` | SA, SH | **YANGI.** Body `{"leadIds": [..], "userId": 12}`. `leadIds` — 1–200 ta (takrorlar bitta sanaladi; bo'sh yoki > 200 → **400** `lead.bulkAssign.size`). `userId` majburiy (**400** `lead.bulkAssign.userRequired`); faol va operator roli — `GET /api/leads/operators` sharti (aks holda, yo'q bo'lsa ham **400** `lead.bulkAssign.userInvalid`). Har lid **alohida tranzaksiyada** aynan `PATCH .../assign` mantig'i bilan: tayinlash tarixi (`lead_assignments`), ochiq `auto_created` vazifalar ko'chishi, har lidga ASSIGN audit. Bosqich cheklovi yo'q (CONVERTED/REJECTED ham). Allaqachon shu xodimda — `skipped` (tegilmaydi, tarix/audit yo'q). Javob: `{requested, assigned, skipped, failed: [{leadId, reason}]}` — `reason`: `lead.notFound` yoki xato kodi; bitta lid xatosi qolganlarini to'xtatmaydi |

## Yangilanishlar (2026-10-16, o'quvchilar statistikasi, sinov muddati, Meta lid formati — V83)

| Endpoint | Rollar | O'zgarish |
|---|---|---|
| `GET /api/students/stats` | SA, A | Kalitlar: `total`, **`active`** (ACTIVE va ochiq sinov yozilmasi YO'Q — ilgari barcha ACTIVE), **`trial`** (ACTIVE va ochiq sinov yozilmasi bor: faol, muzlatilmagan, `is_trial`), **`trialOverdue`** (`trial` ichida, sinov yozilmasining `paymentStartDate < bugun`; yig'indiga kirmaydi), `frozen`, `left`, **`suspended`**, **`graduated`**, `finished`, **`archived`**, `byGender`, `bySource`. Invariant: `active + trial + frozen + left + suspended + graduated + finished + archived = total` |
| `GET /api/students` | avvalgidek | Yangi ixtiyoriy **`trial`** (boolean): `true` — ochiq sinov yozilmasi bor, `false` — yo'q. "Faol" kartasi = `status=ACTIVE&trial=false`, "Sinovda" = `status=ACTIVE&trial=true` (statistika bilan bir xil ta'rif). Berilmasa — avvalgidek |
| `GET /api/students/trial` | avvalgidek | Har qatorda yangi `studentGroupId`, `paymentStartDate`, **`trialOverdue`**; muddati o'tganlar tepada (eng eskisi birinchi), keyin `paymentStartDate` bo'yicha. Muzlatilgan sinov yozilmalari chiqmaydi |
| `GET /api/students/{id}` | avvalgidek | Yangi **`trialOverdue`** (boolean) — ochiq sinov yozilmasining `paymentStartDate` i o'tgan |
| `PUT /api/meta/forms/{formId}/mapping` (`crmField`) | SA, A | Yangi qiymat **`FORMAT`**: javob matnida `onlayn` / `online` / `онлайн` → lid `format = ONLINE`; `oflayn` / `offline` / `офлайн` / `markaz` / `o'quv markaz` → `OFFLINE` (katta-kichik harfsiz, `o'` / `o‘` / `oʻ` bir xil; ikkalasi ham bo'lsa — aniqlanmagan). Javob lid izohiga ham avvalgidek yoziladi |
| `PUT /api/meta/forms/{formId}` (forma sozlamalari), `GET /api/meta/forms*` | SA, A | Yangi **`formatOnlineKeywords`**, **`formatOfflineKeywords`** (vergul bilan, ≤ 500; bo'sh matn — standartga qaytish). Javobda shu ikki maydon (sozlanmagan bo'lsa standart ro'yxat) va `formatKeywordsDefault` |
| Meta lidi (webhook / backfill) | — | Format: FORMAT javobidan; tanilmasa — forma sozlamasidagi aniq `defaultStudyFormat` (faqat xaritalangan formada); aks holda **`null`** ("aniqlanmagan"). Ilgari OFFLINE taxmin qilinardi |
| `POST /api/leads/public` (sayt) | — | `format` berilmasa **`null`** (ilgari OFFLINE). Qo'lda (`POST /api/leads`) va Excel import — o'zgarmagan (OFFLINE standarti saqlangan) |

## 0. Qanday o'qish kerak

### 0.1 Endpointlar soni
| Bo'lim | Controller → yo'llar soni | Jami |
|---|---|---|
| 1. Auth, foydalanuvchilar, o'qituvchilar, o'quvchilar | Auth 7, User 12, Role 1, Teacher 18, TeacherDashboard 1, Student 25, Parent 9, Settings 1, Enum 3, Search 1 | 78 |
| 2. O'quv jarayoni | Group 13, Course 5, Classroom 5, Academic 25, Attendance 5, AttendanceUnlockRequest 6, Homework 9, Exam 13, Notice 10, Leave 8, Promotion 6, Contract 12 | 117 |
| 3. CRM, lidlar, analitika, tizim | Lead 21, LeadStage 5, LeadImport 4, Import 4, MetaAdmin 11, MetaWebhook 2, Marketing 1, Task 10, Dashboard 1, Analytics 8 (7 metod), AuditLog 3, AdminRepair 8 | 78 |
| 4. Moliya, fayllar, chat (REST) | Payment 11, Finance 3, Expense 2, CashRegister 12, Payroll 10, SalaryRule 4, BonusPenalty 10, File 2, Chat 11 | 65 |
| **Jami** | 43 controller | **338 yo'l / 337 metod** |
| WebSocket (STOMP) | 5 ta `@MessageMapping` va server topiklari | [backend-audit.md §7](backend-audit.md) |

### 0.2 Rol qisqartmalari
| Qisqartma | Rol |
|---|---|
| **SA** | SUPER_ADMIN |
| **A** | ADMIN |
| **SH** | SALES_HEAD (sotuv bo'limi rahbari) — effektiv ruxsatlari: [§0.2a](#02a-sales_head-sh-effektiv-ruxsatlari) |
| **SM** | SALES_MANAGER |
| **TG** | TARGETOLOG (V103) — faqat o'qish; ruxsatlari: "Yangilanishlar (2026-12-14, 4-qism)" bo'limi, `security/TargetologAccess.java` |
| **T** | TEACHER |
| **ACC** | ACCOUNTANT |
| **ST** | STUDENT |
| **P** | PARENT |

- Manba: `entity/enums/UserRole.java`.
- "Har qanday auth" yoki **AUTH** — eski hujjat atamasi. **2026-10-02 dan** `authenticated` qoidalarining hammasi **STAFF** = SA, A, SH, SM, T, ACC (`SecurityConfig.STAFF_ROLES`); ST/P login qila olmaydi (403 `auth.roleNotAllowed`). Batafsil — [phase5-audit.md §14](phase5-audit.md).
- **"Effektiv rollar"** = `config/SecurityConfig.java` dagi URL qoidasi ∩ `@PreAuthorize`. SecurityConfig'da birinchi mos kelgan qoida ishlaydi (qoidalar jadvali: backend-audit.md §2.1).
- RoleHierarchy yo'q: SA har joyda alohida sanaladi.
- TEACHER uchun egalik (o'z guruhi yoki o'z o'quvchisi) servisda `service/TeacherAccessService.java` orqali tekshiriladi:
  - `assertOwnsGroup` — `:82-92`
  - `assertOwnsStudent` — `:94-102`
  - `resolveTeacherScope` — `:66-71`

  Jadvallarda bu tekshiruv qayerda bor va qayerda yo'qligi ko'rsatilgan.

### 0.2a SALES_HEAD (SH) effektiv ruxsatlari

> Holat 2026-10-02 (`billing-v2`). Quyidagi jadvallardagi "Rollar" ustuni SH dan oldin yozilgan — SH uchun **shu jadval ustun**.
> Effektiv = `SecurityConfig` URL qoidasi ∩ `@PreAuthorize` ∩ servis tekshiruvi (`LeadAccessService`). SH `STAFF_ROLES` da.
> Testlar: `security/SalesHeadAccessTest`.

| Soha | Endpoint | SH | Izoh (SM bilan farq) |
|---|---|---|---|
| Lidlar | `GET /api/leads`, `/kanban-stats`, `/{id}`, `/{id}/comments`, `/notes`, `/tasks`, `/timeline`, `/history` | ✅ hamma lid | SM — faqat o'ziga biriktirilgan (begonasi — 404, 2026-12-07 dan) |
| | `POST /api/leads`, `PATCH /{id}/status`, `/amount`, `POST /{id}/comments`, `/notes` | ✅ hamma lid | `assignedUserId` — istalgan operator (SM — faqat o'zi) |
| | `PATCH /api/leads/{id}/assign`, `POST /api/leads/bulk-assign`, `GET /api/leads/operators` | ✅ | 2026-10-11: mas'ulni o'zgartirish faqat SA va **SH** (A, SM — 403); operatorlar ro'yxati — SA, A, SH. Ro'yxatda SA, A, **SH**, SM |
| | `GET /api/leads/stats` | ✅ | SM — 403 |
| | `POST /api/leads/{id}/convert` | ✅ hamma lid | SM — faqat o'z lidi |
| | `PUT /api/leads/notes/{id}` | faqat o'z izohi | hammaga bir xil (muallif) |
| | `DELETE /api/leads/notes/{id}` | faqat **o'z** izohi | begona izoh — faqat SA/A (2026-10-02 dan; avval SH ham o'chirardi) |
| | `GET /api/leads/export` | ✅ hammasi (2026-12-07 dan) | SM — faqat o'z lidlari |
| Lid importi | `/api/leads/import/**`, `/api/import/**` | ❌ 403 | SA/A (partiyani o'chirish — SA) |
| Lid bosqichlari | `GET /api/lead-stages` | ✅ | barcha xodimlar |
| | `POST/PUT/DELETE /api/lead-stages/**`, `PATCH /reorder` | ❌ 403 | SA/A |
| Meta | `/api/meta/**` | ❌ 403 | SA/A |
| Vazifalar | `GET /api/tasks`, `/my`, `/stats`, `/{id}` | ✅ jamoa vazifalari | SM — faqat o'ziga biriktirilgan |
| | `POST /api/tasks` (`assignedTo` — boshqa xodim), `PATCH /{id}`, `/complete`, `/postpone`, `/reassign` | ✅ | SM boshqaga yoza olmaydi. Mas'ul: SA, A, SH, SM (faol) |
| | `DELETE /api/tasks/{id}` | faqat **o'zi yaratgan** | begona vazifa — faqat SA/A (2026-10-02 dan; avval SH ham o'chirardi) |
| Dashboard | `GET /api/dashboard/director` | ✅ faqat `funnel`, `operators` | qolgan bo'limlar `null` + `meta.hiddenSections` |
| | `/director/funnel/leads`, `/director/operators`, `/operators/{userId}/leads`, `/operators/{userId}/tasks`, `/director/trend?metric=funnel.*\|operators.*` | ✅ | operatorlar: ADMIN, **SH**, SM |
| | `/director/collections/**`, `/debtors`, `/attendance/**`, `/trials/**`, `/retention/**` | ❌ 403 `dashboard.section.forbidden` | |
| | `/api/dashboard/stats`, `/api/analytics/**` | ❌ 403 | SA/A |
| E'lonlar | `GET /api/notices`, `/active`, `/latest`, `/unread-count`, `/{id}`; `POST /read-all`, `/{id}/read` | ✅ | lenta — `targetRoles` da SALES_HEAD bo'lgan yoki hammaga e'lonlar |
| | `POST/PUT/DELETE /api/notices` | ❌ 403 | SA/A. `targetRoles` da `SALES_HEAD` qabul qilinadi |
| Ta'til | `POST /api/leaves`, `GET /my`, `/summary` (o'zi), `/{id}` (o'zi), `POST /{id}/cancel` (o'z PENDING) | ✅ | barcha xodimlar kabi |
| | `GET /api/leaves`, `/pending/count`, `approve`, `reject`, `/affected-lessons`, `/deduction-preview` | ❌ 403 | SA/A |
| Chat | `/api/chat/**`, WebSocket | ✅ | a'zolik bo'yicha (`ChatAccessService`) |
| Oylik | `/api/payroll/**`, `/api/salary-rules/**` | ❌ 403 | SH — oylik **oluvchi**: qoida `role: SALES_HEAD` (`fixedSalary`, `perNewStudent`), hisob SM kabi |
| Bonus/jarima | `/api/bonus-penalties/**` | ❌ 403 | SH — `targetType: STAFF` bonus **oluvchisi** (SA/A/ACC yozadi) |
| Foydalanuvchilar | `/api/users/**` | ❌ 403 | SA/A (SH ni A yaratadi) |

### 0.3 Umumiy konventsiyalar
**Autentifikatsiya:** `Authorization: Bearer <accessToken>` sarlavhasi. Token faqat `sub/iat/exp` saqlaydi, ichida rol yo'q. Rolni login javobidan yoki `GET /api/auth/me` dan oling.

**Envelope:** `ApiResponse<T>` = `{ success: boolean, message: string|null, data: T, meta?: any }` (`dto/response/ApiResponse.java:4-28`).
- `meta` faqat `GET /api/payments` da keladi.
- Istisnolar (envelope'siz): `GET /api/teachers/{id}/kpi`, `GET /api/teachers/me/kpi`, `GET /api/timetable/by-room`, barcha eksport va shablon endpointlari (`byte[]`), `GET /api/files/{name}`, Meta webhook (`text/plain`).

**Sahifalash** — uch xil shakl:
- **`PageResponse<T>`** = `{content, pageNumber, pageSize, totalElements, totalPages, last}` (`dto/response/PageResponse.java:5-12`) — ko'pchilik endpointlarda.
- **Spring `Page<T>`** (`PageImpl` to'g'ridan-to'g'ri, Boot 3.2) = `{content, pageable:{pageNumber,pageSize,offset,paged,unpaged,sort}, totalElements, totalPages, last, first, size, number, numberOfElements, sort, empty}`. Qayerda: `GET /api/payments`, `/api/expenses`, `/api/finance/expenses`, `/api/cash-registers/{id}/transactions`.
- **Maxsus shakllar:** lid timeline `{items, page: PageInfo, openTasks}`, chat tarixi — kursorli `List`.
- `page` 0 dan boshlanadi. **`sort` parametri hech qayerda yo'q.** `size` uchun yuqori chegara odatda yo'q. Default `size` 20, ba'zi joylarda 50. Manfiy `page` → 400.

**Sana va vaqt** (Jackson sozlanmagan, Boot defaultlari):
- `LocalDate` → `"2026-09-29"`
- `LocalDateTime` → `"2026-09-29T10:15:30.123"` (zonasiz)
- `LocalTime` → `"HH:mm:ss"` (TAXMIN)
- `Instant` → `"...Z"`
- Query parametrlar: `@DateTimeFormat(ISO.DATE)` bor joyda noto'g'ri format 400 qaytaradi. `String` + `LocalDate.parse` joylarda esa **500** (payments, cash-registers, bonus summary).

**Pul:** `BigDecimal` JSON'da **number** bo'lib chiqadi, valyuta UZS. Frontendda float yaxlitlashiga e'tibor bering. Ko'rsatish uchun `Intl.NumberFormat` ishlating; kerak bo'lsa decimal kutubxona oling.

**Enumlar:** JSON'da `name()` sifatida keladi (`@JsonValue` yo'q). `/api/enums` faqat payment-methods, task-types va task-statuses ni `{value,label,icon}` ko'rinishida beradi. Barcha enum qiymatlari: backend-audit.md §5.2.
- `PaymentMethod` legacy aliaslari (`PLASTIC`, `ONLINE`, `BANK_TRANSFER`) faqat `String` maydonlarda va filtrlarda qabul qilinadi. Body'dagi enum maydonida ular 400 beradi (`entity/enums/PaymentMethod.java:36-40`).

**Telefon:** `@JsonDeserialize(PhoneDeserializer)` bor maydonlar kanonik `+998XXXXXXXXX` ga keltiriladi (`config/PhoneDeserializer.java:26-33`, `util/PhoneUtils.java:31-50`). Istalgan formatda yuborish mumkin.

**Multipart:**
- Maydon nomi hamma joyda `file`.
- Limit: fayl 4MB, so'rov 8MB (`application.yml:7-8`). Oshsa 400 (413 emas).

**Xatolar** — uch xil shakl (batafsil: backend-audit.md §4.2):
| Holat | Shakl |
|---|---|
| 400 / 404 / 409 | `ErrorResponse {timestamp, status, error, message, validationErrors?}` |
| 401 / 403 / 404-route / 405 | `ApiResponse {success:false, message}` |
| 500 | `{timestamp, status, error, message, path}` |

Majburiy query param yuborilmasa **500** qaytadi.

**Til:** `Accept-Language` sarlavhasi: `uz` (default), `ru`, `en`. To'liq tarjima qilinadigani faqat validatsiya xabarlari.

**HTTP semantikasi:**
- Create odatda 201 (istisnolar jadvallarda ko'rsatilgan).
- DELETE → 200 + `ApiResponse<Void>`.
- Ko'p DELETE aslida soft-delete (`isActive=false` yoki `status` o'zgaradi). Qaysi biri qaysi ekani jadvallarda "Izoh" ustunida.

---

## 1. Auth, foydalanuvchilar, o'qituvchilar, o'quvchilar

### Auth — `controller/AuthController.java`

- Base path: `/api/auth` (`AuthController.java:28`). Class-level `@PreAuthorize`: yo'q.
- SecurityConfig: `/api/auth/login`, `/api/auth/refresh`, `/api/auth/logout` → `permitAll` (`config/SecurityConfig.java:73-77`); qolganlari → `anyRequest().authenticated()` (`SecurityConfig.java:199`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | /api/auth/login | AuthController#login (`AuthController.java:37`) | public | body `LoginRequest` (@Valid) | `ApiResponse<AuthResponse>` 200, message "Login successful" | yo'q | Xato parol → 401 `ApiResponse` (`GlobalExceptionHandler.java:74-82`). Foydalanuvchining BARCHA eski refresh tokenlari o'chiriladi (`AuthService.java:80`) → bitta faol sessiya. `lastLogin` yangilanadi. Audit LOGIN/LOGIN_FAILED. |
| POST | /api/auth/refresh | AuthController#refresh (`:43`) | public | body `RefreshTokenRequest` (@Valid) | `ApiResponse<AuthResponse>` 200, "Token refreshed" | yo'q | Rotation: o'sha DB yozuvida token qiymati yangilanadi, eski refresh token endi ishlamaydi (`AuthService.java:137-140`). Noto'g'ri/revoked → 401; muddati o'tgan → revoke + 401 (`:122-130`). Nofaol user → 401 (UsernameNotFoundException → AuthenticationException handler). |
| POST | /api/auth/logout | AuthController#logout (`:50`) | public | body `RefreshTokenRequest` (@Valid, `refreshToken` majburiy) | `ApiResponse<Void>` 200, "Logged out", data=null | yo'q | Faqat refresh tokenni revoke qiladi (`AuthService.java:156-162`); topilmasa ham 200. Access token server tomonda bekor qilinmaydi (stateless) — muddati tugaguncha ishlaydi. |
| GET | /api/auth/me | AuthController#getCurrentUser (`:57`) | Har qanday auth | — | `ApiResponse<UserResponse>` | yo'q | `AuthService.getCurrentUser` (`AuthService.java:164-181`). |
| PUT | /api/auth/profile | AuthController#updateProfile (`:64`) | Har qanday auth | body `UpdateUserRequest` (**@Valid YO'Q**) | `ApiResponse<UserResponse>`, "Profile updated" | yo'q | Faqat firstName/lastName/email/phone o'zgaradi; `role`/`isActive` e'tiborsiz (`:70-73`). Validatsiya va unikallik tekshiruvi ishlamaydi (Muammolar #A3). |
| POST | /api/auth/profile/photo | AuthController#uploadProfilePhoto (`:91`) | Har qanday auth | multipart `file` (required) | `ApiResponse<UserResponse>`, "Rasm saqlandi" | yo'q | Fayl nomi `<uuid>_profile_<userId>.jpg`, `photoUrl` qaytadi. Xato → 400 "Rasm yuklashda xatolik: …" (`:105-110`). |
| PUT | /api/auth/change-password | AuthController#changeOwnPassword (`:113`) | Har qanday auth | body `ChangePasswordRequest` (@Valid) | `ApiResponse<Void>`, "Password changed" | yo'q | **`currentPassword` tekshirilmaydi**, refresh tokenlar revoke qilinmaydi (`:117-121`) — Muammolar #A1. |

#### Auth batafsil (frontend shartnomasi)

- **Login request** `LoginRequest` (`dto/request/LoginRequest.java:7-12`): `username: String` @NotBlank; `password: String` @NotBlank.
- **Login/Refresh response** `AuthResponse` (`dto/response/AuthResponse.java:5-15`):
  - `accessToken: String` (JWT HS256)
  - `refreshToken: String` (UUID v4 matni, JWT EMAS — `AuthService.java:79`, `:137`)
  - `tokenType: String` = `"Bearer"`
  - `userId: Long`, `username: String`, `firstName: String`, `lastName: String`
  - `role: UserRole` (enum string)
  - `expiresIn: Long` = har doim `86400` (qattiq yozilgan, `AuthService.java:99`, `:151`) — **haqiqiy muddatga mos EMAS**, qarang Muammolar #A2.
- **Refresh request / Logout request** `RefreshTokenRequest` (`dto/request/RefreshTokenRequest.java:7-11`): `refreshToken: String` @NotBlank.
- **Tokenlar qayerda**: ikkalasi ham faqat **JSON body** da. Cookie ishlatilmaydi (Set-Cookie yo'q). CORS `allowCredentials(true)` yoqilgan (`SecurityConfig.java:235`), lekin kerak emas. `exposedHeaders: Authorization, Content-Type` (`:234`).
- **Muddatlar**: access token = `jwt.expiration: 28800000` ms = **8 soat** (`application.yml:58`; izohda xato "24 hours"); refresh token = `jwt.refresh-expiration: 604800000` ms = **7 kun** (`application.yml:59`, `AuthService.java:85`, `:139`).
- **RefreshToken entity** (`entity/RefreshToken.java:15-42`, jadval `refresh_tokens`): `id: Long`, `token: String` (unique, len 500), `user: User` (ManyToOne LAZY, `user_id`), `expiresAt: LocalDateTime`, `isRevoked: Boolean` (default false), `createdAt: LocalDateTime` (@PrePersist). Repository: `findByTokenAndIsRevokedFalse`, `deleteByUserId`, `revokeAllByUserId`, `findExpiredTokens` (`repository/RefreshTokenRepository.java:17-32`).
- **Sessiya bekor qilish**: login → user'ning barcha refresh tokenlari DELETE (`AuthService.java:80`); admin parol tiklashi (`UserService.java:346`) va userni nofaol qilish (`UserService.java:397-399`) → `revokeAllByUserId`.
- **401 oqimi**: token yo'q/yaroqsiz/muddati o'tgan → filtr xatoni yutadi (`JwtAuthenticationFilter.java:58-60`) → entry point `401 {success:false, message:"Avtorizatsiya talab qilinadi"}` (`SecurityConfig.java:202-208`). Ruxsat yo'q → `403 {success:false, message:"Ruxsat yo'q"}` (`:209-215`). Frontend: 401 da bir marta `/api/auth/refresh`, u ham 401 bo'lsa → login sahifasi.
- **`/me`**: `GET /api/auth/me` → `UserResponse` (pastda).

#### DTO tafsilotlari (Auth)

- `ChangePasswordRequest` (`dto/request/ChangePasswordRequest.java:7-11`): `newPassword: String` @NotBlank (uzunlik cheklovi YO'Q); `currentPassword: String` (ixtiyoriy, **ishlatilmaydi**).
- `UpdateUserRequest` (`dto/request/UpdateUserRequest.java:16-37`) — qisman yangilash:
  - `firstName: String` @Size(max=100)
  - `lastName: String` @Size(max=100)
  - `email: String` @Email, @Size(max=255)
  - `phone: String` @Pattern(`^$|^\+998\d{9}$|^\d{9}$`) + `@JsonDeserialize(PhoneDeserializer)`
  - `role: UserRole`
  - `isActive: Boolean`
- `UserResponse` (`dto/response/UserResponse.java:6-18`): `id: Long`, `username: String`, `email: String`, `firstName: String`, `lastName: String`, `phone: String`, `role: UserRole`, `isActive: Boolean`, `lastLogin: LocalDateTime`, `createdAt: LocalDateTime`, `photoUrl: String`.

---

### Users — `controller/UserController.java`

- Base path: `/api/users` (`UserController.java:35`). Class-level `@PreAuthorize`: yo'q (har metodda alohida).
- SecurityConfig: `/api/users/**` → SA, A (`SecurityConfig.java:151-152`; `/**` `/api/users` ning o'zini ham qamraydi).
- **Istisno (2026-10-03):** `/api/users/me/onboarding`, `/api/users/me/onboarding/**` → barcha STAFF rollar (qoida `/api/users/**` va `DELETE /api/**` dan oldin). Controller — `controller/UserOnboardingController.java`, servis — `service/UserOnboardingService.java`; foydalanuvchi id si so'rovdan emas, SecurityContext'dan olinadi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | /api/users | UserController#createUser | SA, A | body `CreateUserRequest` (@Valid; `password` 8–72) | `ApiResponse<UserResponse>` **201** | yo'q | **2026-10-02:** band login (registrsiz) → **409** `user.username.taken` (avvalgi "200 ALREADY_EXISTS" olib tashlandi, U-06). Rol STUDENT/PARENT → 403 `user.role.notAllowed`; ADMIN/SA rolini faqat SA beradi → 403 `user.role.adminGrant`. |
| GET | /api/users/username-preview | #previewUsername (`:66`) | SA, A | query `firstName: String` (ixt.), `lastName: String` (ixt.) | `ApiResponse<UsernamePreviewResponse>` | yo'q | "Nigina Yunusova" → `N.Yunusova`, band bo'lsa `N.Yunusova2` (`UserService.java:208-230`). |
| POST | /api/users/{id}/reset-password | #resetPassword (`:76`) | SA, A | path `id: Long` | `ApiResponse<PasswordResetResponse>` "Parol tiklandi" | yo'q | Vaqtinchalik parol FAQAT shu javobda. O'zini tiklash → 400; A → SA ni tiklasa → 403 (`UserService.java:335-340`). Sessiyalar revoke. |
| PATCH | /api/users/{id}/status | #setStatus (`:84`) | SA, A | path `id`; body `UserStatusRequest` (@Valid) | `ApiResponse<UserResponse>` | yo'q | O'zini/SA ni nofaol qilish taqiqlangan (`UserService.java:380-387`). Nofaol → refresh tokenlar revoke, Teacher profili sinxron. |
| POST | /api/users/create-for-teacher/{teacherId} | #createForTeacher | SA, A | path `teacherId`; body `CreateUserRequest` (`password` majburiy, 8–72) | `ApiResponse<UserResponse>` **201** | yo'q | Band login → 409 `user.username.taken`; profilda login bor → 409 `teacher.user.alreadyLinked`; mavjud userga bog'lash YO'Q (U-01). |
| POST | /api/users/create-for-student/{studentId} | #createForStudent | SA, A | — | doim **403** `user.role.notAllowed` | yo'q | Q1: STUDENT/PARENT logini yo'q. |
| GET | /api/users | #getAllUsers | SA, A | query (hammasi ixtiyoriy): `page: int` (0 dan), `size: int`=20 (1..200), `q: string` (login/ism/familiya/telefon/email, registrsiz; `%`/`_` oddiy belgi), `role: UserRole` (takrorlanadi), `active: boolean` | `page` **yo'q** → `ApiResponse<UserResponse[]>` (eski shakl, id bo'yicha); `page` **bor** → `ApiResponse<PageResponse<UserResponse>>` (familiya, ism bo'yicha) | ixtiyoriy | U-10 (2026-10-02). Noto'g'ri `role` → 400. |
| GET | /api/users/{id} | #getUserById (`:168`) | SA, A | path `id: Long` | `ApiResponse<UserResponse>` | yo'q | 404 `ErrorResponse`. |
| PUT | /api/users/{id} | #updateUser (`:176`) | SA, A | path `id`; body `UpdateUserRequest` (@Valid) | `ApiResponse<UserResponse>` "User updated" | yo'q | `@Audited` (`:178-180`). Email/telefon unikalligi tekshiriladi (`UserService.java:164`). Rol o'zgarsa Teacher profili sinxron. |
| PUT | /api/users/{id}/password | #changePassword (`:189`) | SA, A | path `id`; body `ChangePasswordRequest` (@Valid) | `ApiResponse<Void>` "Password changed" | yo'q | SA himoyasi va sessiya revoke YO'Q (Muammolar #U1). |
| POST | /api/users/{id}/photo | #uploadUserPhoto (`:201`) | SA, A | path `id`; multipart `file` | `ApiResponse<UserResponse>` "Rasm saqlandi" | yo'q | |
| DELETE | /api/users/{id} | #deleteUser (`:222`) | **SA** (SecurityConfig:151 SA,A ∩ @PreAuthorize SA `:223`) | path `id` | `ApiResponse<Void>` 200 | yo'q | Soft-delete = `setActive(id,false)` (`:230`). |
| GET | /api/users/me/onboarding | UserOnboardingController#list | **barcha STAFF** | — | `ApiResponse<OnboardingItemResponse[]>` — `[{key: string, seenAt: LocalDateTime}]`, `key` bo'yicha | yo'q | **2026-10-03, V67.** Faqat joriy foydalanuvchi yozuvlari. |
| PUT | /api/users/me/onboarding/{key} | UserOnboardingController#markSeen | **barcha STAFF** | path `key`: 1–80 belgi, `^[a-z0-9]+([._-][a-z0-9]+)*$` (masalan `dashboard.intro`, `leads.kanban-v2`) | `ApiResponse<OnboardingItemResponse>` 200 | yo'q | Idempotent (`INSERT … ON CONFLICT DO NOTHING`), birinchi `seenAt` (Asia/Tashkent) saqlanadi. 400 `onboarding.key.invalid` (katta harf, bo'sh joy, kirill, ketma-ket/chetdagi `. _ -`, > 80); 409 `onboarding.limit` — 200 ta kalitdan keyin yangisi (mavjudini qayta belgilash mumkin). Bazada ham CHECK `ck_user_onboarding_key`. |
| DELETE | /api/users/me/onboarding | UserOnboardingController#reset | **barcha STAFF** | — | `ApiResponse<{deleted: int}>` 200 | yo'q | Joriy foydalanuvchining barcha belgilari o'chadi ("turlarni qayta ko'rish"). Boshqa foydalanuvchiniki uchun yo'l yo'q. |

#### DTO tafsilotlari (Users)

- `CreateUserRequest` (`dto/request/CreateUserRequest.java:14-46`):
  - `firstName: String` @NotBlank @Size(max=100)
  - `lastName: String` @NotBlank @Size(max=100)
  - `username: String` @Size(max=100) — bo'sh bo'lsa avtomatik
  - `password: String` @NotBlank @Size(min=8, max=72) — `PasswordPolicy` (Q20)
  - `phone: String` @Pattern(`^$|^\+998\d{9}$|^\d{9}$`) + `PhoneDeserializer`
  - `email: String` @Email @Size(max=255)
  - `role: UserRole` @NotNull
  - `isActive: Boolean` = true (default)
- `UserStatusRequest` (`dto/request/UserStatusRequest.java:8-11`): `active: Boolean` @NotNull.
- `UsernamePreviewResponse` (`dto/response/UsernamePreviewResponse.java:13-17`): `username: String`, `available: boolean`.
- `PasswordResetResponse` (`dto/response/PasswordResetResponse.java:13-16`): `username: String`, `temporaryPassword: String`.
- `UpdateUserRequest`, `ChangePasswordRequest`, `UserResponse` — Auth bo'limida.

---

### Roles — `controller/RoleController.java`

- Base path `/api/roles` (`RoleController.java:17`). `@PreAuthorize` yo'q.
- SecurityConfig: `/api/roles/**` → SA, A (`SecurityConfig.java:155-156`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/roles | RoleController#getRoles (`:20`) | SA, A | — | `ApiResponse<List<{value:string,label:string}>>` (`Map<String,String>`) | yo'q | 7 ta rol, uzbekcha label (`:33-43`): SUPER_ADMIN "Super Admin", ADMIN "Admin", SALES_MANAGER "Sotuv menejeri", TEACHER "O'qituvchi", ACCOUNTANT "Buxgalter", STUDENT "O'quvchi", PARENT "Ota-ona". |

---

### Teachers — `controller/TeacherController.java`

- Base path `/api/teachers` (`TeacherController.java:28`). Class-level `@PreAuthorize`: yo'q.
- SecurityConfig: faqat `/api/teachers/me/**` → TEACHER (`SecurityConfig.java:173-174`); `DELETE /api/**` → SA, A (`:196-197`); qolgan hamma narsa → `anyRequest().authenticated()` (`:199`). Ya'ni `@PreAuthorize` qo'yilmagan metodlar **har qanday auth** foydalanuvchiga ochiq.
- `{id:\d+}` regex `/search`, `/stats`, `/export`, `/kpi/ranking`, `/me/...` bilan to'qnashuvni oldini oladi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/teachers | #getAllTeachers | SA, A, ACC | query: `activeOnly: boolean`=true, `page: int` (ixt.), `size: int`=20 (1..200), `q: string` (ism/familiya/telefon/kod/fan), `status: ACTIVE\|INACTIVE\|ON_LEAVE` (takrorlanadi; berilsa `activeOnly` e'tiborsiz) | `page` yo'q → `ApiResponse<TeacherResponse[]>` (eski shakl); `page` bor → `ApiResponse<PageResponse<TeacherResponse>>` (familiya, ism) | ixtiyoriy | T-06 (2026-10-02). Noto'g'ri `status` → 400. `groups` batch bilan yuklanadi. |
| GET | /api/teachers/me/kpi | #myKpi (`:44`) | T | query `period: String`="monthly" (`monthly`/`daily`, boshqasi → monthly), `from: LocalDate` ISO (ixt.), `to: LocalDate` ISO (ixt.), **`month: YYYY-MM`** (ixt.; berilsa from/to o'rniga, 2026-10-04) | **`TeacherKpiDto` (ApiResponse O'RALMAGAN)** | yo'q | Default: `to`=bugun, `from`=oyning 1-kuni (`service/TeacherKpiService.java:237-250`). |
| GET | /api/teachers/kpi/ranking | #getKpiRanking (`:59`) | SA, A | `period`="monthly", `from`, `to` (ISO, ixt.), **`month: YYYY-MM`** (ixt.) | `ApiResponse<TeacherKpiRankingResponse>` (+ `month`, `source`) | yo'q | Faqat faol o'qituvchilar. `month`: joriy oy — jonli, yopilgan — `teacher_kpi_monthly` snapshot'idan (2026-10-04). |
| POST | /api/teachers/kpi/snapshots | #recomputeKpiSnapshot | **SA** | query `month: YYYY-MM` (majburiy) | `ApiResponse<{month, rows}>` | yo'q | Yopilgan oy snapshot'ini qayta hisoblash; joriy/kelajak oy → 400 (2026-10-04). |
| GET | /api/teachers/{id} | #getTeacherById (`:73`) | **Har qanday auth** | path `id: Long` (\d+) | `ApiResponse<TeacherResponse>` | yo'q | |
| GET | /api/teachers/{id}/kpi | #getKpi (`:78`) | **Har qanday auth** (SecurityConfig:199; @PreAuthorize YO'Q; servisda egalik tekshiruvi YO'Q — `service/TeacherService.java:275-276`) | path `id`; `period`="monthly", `from`, `to`, **`month: YYYY-MM`** (ixt.) | **`TeacherKpiDto` (O'RALMAGAN)** | yo'q | TEACHER boshqa o'qituvchining KPI va moliyaviy ma'lumotini (balance/bonus/advance/penalty) ko'ra oladi — Muammolar #T1. |
| GET | /api/teachers/{id}/kpi/trend | #getKpiTrend (`:92`) | **Har qanday auth** | path `id`; `months: Integer` (default 12, 1..12, `TeacherService.java:53`, `:500-504`), `period`="monthly", `from`, `to` | `ApiResponse<List<TeacherKpiTrendPointDto>>` | yo'q | `from`/`to` berilsa `months` e'tiborsiz. `daily` da max 31 kun (`TeacherService.java:55`, `:555-563`). |
| GET | /api/teachers/me/kpi/trend | #myKpiTrend (`:106`) | T | `months`, `period`, `from`, `to` (yuqoridagidek) | `ApiResponse<List<TeacherKpiTrendPointDto>>` | yo'q | User'ga Teacher profili bog'lanmagan bo'lsa 404 (TAXMIN, `findTeacherByUserId`). |
| GET | /api/teachers/{id}/kpi/daily | #getKpiDaily (`:122`) | **Har qanday auth** | path `id`; `year: Integer`, `month: Integer` (1..12), `from`, `to` (ISO) | `ApiResponse<List<TeacherKpiTrendPointDto>>` | yo'q | `from`+`to` yoki `year`+`month` juft bo'lishi shart, aks holda 400; hech biri bo'lmasa joriy oy (`TeacherService.java:524-551`). |
| GET | /api/teachers/me/kpi/daily | #myKpiDaily (`:136`) | T | yuqoridagidek | `ApiResponse<List<TeacherKpiTrendPointDto>>` | yo'q | |
| POST | /api/teachers | #createTeacher (`:151`) | SA, A | body `TeacherRequest` (@Valid) | `ApiResponse<TeacherResponse>` **201** "Teacher created" | yo'q | |
| PUT | /api/teachers/{id} | #updateTeacher | SA, A | path `id`; body `TeacherRequest` — **qisman** (@Valid yo'q) | `ApiResponse<TeacherResponse>` | yo'q | **T-01:** yuborilmagan (`null`) maydon o'zgarmaydi; matnli ixtiyoriy maydon `""` → tozalanadi; `firstName/lastName/phone` yuborilsa bo'sh bo'lmasin (400). `status: INACTIVE` + faol guruhlar → **409** `teacher.hasActiveGroups` (T-03, butun PUT bekor). |
| DELETE | /api/teachers/{id} | #deleteTeacher | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft: INACTIVE + user bloklanadi. ACTIVE/FORMING guruhlari bo'lsa **409** `teacher.hasActiveGroups`, `data = {teacherId, groups:[{id, groupName, status}]}` (T-03) — avval guruhlar boshqa o'qituvchiga o'tkaziladi. `PATCH /api/users/{id}/status` (login bloklash) bu tekshiruvsiz. |
| GET | /api/teachers/search | #searchTeachers (`:172`) | **Har qanday auth** | query `q: String` (**required**), `page: int`=0, `size: int`=20 | `ApiResponse<PageResponse<TeacherResponse>>` | PageResponse, createdAt DESC (`TeacherService.java:148-157`) | `q` yo'q bo'lsa → 500 (Muammolar #G2). |
| GET | /api/teachers/stats | #getStats (`:180`) | SA, A | — | `ApiResponse<{total:long, active:long, byStatus:{[status:string]:long}}>` | yo'q | `TeacherService.java:159-169`. |
| POST | /api/teachers/{id}/photo | #uploadPhoto (`:186`) | SA, A | path `id` (\d+); multipart `file` | `ApiResponse<TeacherResponse>` "Rasm saqlandi" | yo'q | |
| POST | /api/teachers/import | #importTeachersFromFile (`:204`) | SA, A | multipart `file` (required=false, bo'sh → 400) | `ApiResponse<ImportResult>` "Import tugadi" | yo'q | `/api/import/teachers` bilan dublikat (`controller/ImportController.java:46`). |
| POST | /api/teachers/sync-from-users | #syncFromUsers (`:220`) | **SA** | — | `ApiResponse<{total:int, created:int, linked:int, updated:int, errors:string[]}>` | yo'q | Idempotent (`service/TeacherProfileSyncService.java:33`, `:60-64`). |
| POST | /api/teachers/{userId}/ensure-profile | #ensureProfile | **SA** | path `userId` — **User** id | `ApiResponse<{linkedCount, createdCount, skippedCount, items[{type, teacherId, userId, username, action: CREATED\|LINKED\|EXISTS, reason}]}>` | yo'q | **T-07:** SKIPPED → **409**, `code`: `teacher.profile.roleNotTeacher` \| `contactTaken` \| `notCreated` \| `failed`; `data` = item (`teacherId, userId, reason, code`). |
| GET | /api/teachers/export | #exportTeachers (`:228`) | SA, A | — | `ResponseEntity<byte[]>` `text/csv`, `Content-Disposition: attachment; filename="teachers.csv"` | yo'q | Ustunlar: ID,UUID,First Name,Last Name,Phone,Email,Subject,Status,Hire Date,Created At (`TeacherService.java:175`). Blob sifatida yuklash. |

#### DTO tafsilotlari (Teachers)

- `TeacherRequest` (`dto/request/TeacherRequest.java:13-56`):
  - `firstName: String` @NotBlank; `lastName: String` @NotBlank
  - `phone: String` @NotBlank + `PhoneDeserializer` (**@Pattern YO'Q**)
  - `email: String` (validatsiyasiz); `subjectSpecialization: String`; `monthlySalary: BigDecimal`; `hireDate: LocalDate`; `notes: String`; `userId: Long`
  - `gender: String`; `dateOfBirth: LocalDate`; `fatherName`, `motherName`, `address`, `permanentAddress`, `passportInfo: String`
  - `qualification`, `workExperience: String`; `joiningDate: LocalDate`
  - `status: String` — erkin matn; ma'lum qiymatlar `ACTIVE`, `INACTIVE`, `ON_LEAVE` (`entity/Teacher.java:23-25`)
  - `basicSalary: BigDecimal`; `medicalLeaves`, `casualLeaves`, `maternityLeaves`, `sickLeaves: Integer`
  - `photoUrl: String`; `groupIds: List<Long>` (guruhlarga o'qituvchi biriktiradi)
- `TeacherResponse` (`dto/response/TeacherResponse.java:15-60`): `id: Long`, `userId: Long`, `uuid: UUID`, `firstName`, `lastName`, `phone`, `email`, `subjectSpecialization: String`, `monthlySalary: BigDecimal`, `hireDate: LocalDate`, `isActive: Boolean`, `notes: String`, `activeGroupsCount: int`, `teacherCode: String`, `gender: String`, `dateOfBirth: LocalDate`, `fatherName`, `motherName`, `address`, `permanentAddress`, `passportInfo`, `qualification`, `workExperience: String`, `joiningDate: LocalDate`, `status: String`, `basicSalary: BigDecimal`, `medicalLeaves`, `casualLeaves`, `maternityLeaves`, `sickLeaves: Integer`, `photoUrl: String`, `groups: List<TeacherResponse.GroupSummary>`, `createdAt: LocalDateTime`.
  - `TeacherResponse.GroupSummary` (`:55-59`): `id: Long`, `groupName: String`, `courseName: String`.
- `TeacherKpiDto` (`dto/response/TeacherKpiDto.java:9-28`): `teacherId: Long`, `teacherName: String`, `balance`, `bonus`, `advance`, `penalty: BigDecimal`, `studentProgress: double`, `groups: List<TeacherKpiGroupDto>`, `conversion: TeacherKpiConversionDto`, `teacherAttendance: TeacherKpiAttendanceDto`, `studentAttendance: TeacherKpiStudentAttendanceDto`, `satisfaction: TeacherKpiSatisfactionDto`, `current: TeacherKpiScoresDto`, `trend: List<TeacherKpiTrendPointDto>`, `period: String` ("monthly"|"daily"), `month: String` ("YYYY-MM" — `?month=` bilan so'ralganda, aks holda null).
  - `TeacherKpiGroupDto` (`TeacherKpiGroupDto.java:6-13`): `groupId: Long`, `groupName: String`, `studentCount: long`, `roomName: String`, `capacity: Integer`, `freeSeats: Integer`.
  - `TeacherKpiConversionDto` (`:6-10`): `newStudents: long`, `paidStudents: long`, `conversionRate: double`.
  - `TeacherKpiAttendanceDto` (`:8-13`): `plannedLessons`, `conductedLessons`, `missedLessons: long`, `penaltyAmount: BigDecimal`.
  - `TeacherKpiStudentAttendanceDto` (`:6-11`): `presentRate`, `absentUnexcusedRate`, `absentExcusedRate`, `notMarkedRate: double`.
  - `TeacherKpiSatisfactionDto` (`:6-12`): `veryUnhappy`, `unhappy`, `neutral`, `satisfied`, `verySatisfied: int`.
  - `TeacherKpiScoresDto`: `attendanceRate`, `paymentRate`, `onTimePaymentRate`, `retentionRate`, `overallScore: Double` (har biri maxraj 0 bo'lsa null = ma'lumot yetarli emas), `insufficientData: Boolean`, `month: String`, `source: String` (`LIVE`/`SNAPSHOT`), `computedAt: LocalDateTime`, xom sonlar `attendancePresent`, `attendanceTotal`, `periodsDecided`, `periodsPaid`, `periodsOnTime`, `periodsPending`, `openAtEnd`, `graduated`, `churned: Long`. Ta'riflar — "Yangilanishlar (2026-10-04)".
  - `TeacherKpiTrendPointDto` (`:12-17`): `label: String` (monthly `"2026-07"`, daily `"2026-07-15"`), `overallScore: Double`, `insufficientData: Boolean`.
- `TeacherKpiRankingResponse` (`dto/response/TeacherKpiRankingResponse.java:16-23`): `period: String`, `from: LocalDate`, `to: LocalDate`, `teachers: List<TeacherKpiRankingItemDto>` (default []).
  - `TeacherKpiRankingItemDto` (`:12-25`): `rank: int`, `teacherId: Long`, `teacherName`, `photoUrl: String`, `groupCount`, `studentCount: int`, `attendanceRate`, `paymentRate`, `onTimePaymentRate`, `retentionRate`, `overallScore: Double`, `insufficientData: Boolean`.
- `ImportResult` (`dto/response/ImportResult.java:15-34`): `totalRows`, `imported`, `validRows`, `skipped: int`, `errors: List<ImportIssue>`, `warnings: List<ImportIssue>`; `ImportIssue`: `row: int`, `reason: String`.

---

### Teacher dashboard — `controller/TeacherDashboardController.java`

- Base path `/api/teacher` (birlikda!) (`TeacherDashboardController.java:17`).
- SecurityConfig: `/api/teacher/**` → TEACHER (`SecurityConfig.java:175-176`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/teacher/dashboard | #getTeacherDashboard (`:23`) | T | — | `ApiResponse<Map<String,Object>>` | yo'q | Shakl pastda. Teacher profili topilmasa 404 (TAXMIN). |

Javob shakli (`service/TeacherService.java:192-267`), DTO yo'q — Map:
```
{
  teacherId: Long, teacherName: String, totalGroups: int,
  groups: [{ id, groupName, courseName|null, studentCount: long,
             scheduleDays: [{ dayOfWeek: String, startTime: String|"" , endTime: String|"" }] }],
  todayLessons: [{ groupId, groupName, startTime, endTime, roomNumber: String|"", studentCount }],   // startTime bo'yicha tartiblangan
  totalStudents: long,
  salary?: BigDecimal, salaryStatus?: String    // faqat joriy oy payroll bo'lsa (kalit umuman bo'lmasligi mumkin)
}
```
`dayOfWeek`, `startTime`, `endTime` — String (`entity/GroupScheduleDay.java:26-32`); `todayDay` `MONDAY…SUNDAY` bilan case-insensitive solishtiriladi (`TeacherService.java:228-234`). Faqat `GroupStatus.ACTIVE` guruhlar.

---

### Students — `controller/StudentController.java`

- Base path `/api/students` (`StudentController.java:28`). Class-level `@PreAuthorize`: yo'q.
- SecurityConfig (tartib bo'yicha): `POST /api/students/*/transfer-group` → SA, A (`SecurityConfig.java:114-115`); `GET /api/students, /api/students/**` → SA, A, SM, ACC, T (`:160-161`); `/api/students/**` (qolgan metodlar, DELETE ham) → SA, A, SM, ACC (`:162-163`). `:196` dagi DELETE qoidasigacha yetib bormaydi.
- TEACHER uchun servis darajasida cheklov faqat `GET /api/students` (`service/StudentService.java:68-80`) va `GET /api/students/{id}` (`StudentService.java:108`) da bor.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/students | #getAllStudents (`:36`) | SA, A, SM, ACC, T | query `page: int`=0, `size: int`=20, `search: String` (ixt.), `status: StudentStatus` (ixt.) | `ApiResponse<PageResponse<StudentResponse>>` | PageResponse, createdAt DESC (`StudentService.java:65`) | `search` berilsa `status` **e'tiborsiz** (`StudentService.java:71-83`). T faqat o'z guruhlaridagi faol o'quvchilarni ko'radi. Noto'g'ri `status` → 400. |
| GET | /api/students/{id}/groups | #getStudentGroupHistory (`:46`) | SA, A, SM, ACC, T | path `id: Long` | `ApiResponse<List<StudentDetailResponse.GroupSummary>>` | yo'q | joinDate DESC. T uchun egalik tekshiruvi yo'q. |
| GET | /api/students/archived | #getArchivedStudents (`:52`) | SA, A | — | `ApiResponse<List<StudentResponse>>` | yo'q | "Arxiv yoki muzlatilgan + balans signali" (`StudentService.java:114-118`). |
| GET | /api/students/frozen | #getFrozenStudents (`:58`) | SA, A, ACC | — | `ApiResponse<List<FrozenStudentResponse>>` | yo'q | Har muzlatilgan yozilma alohida (`enrollments[]`), qoldiq ledger'dan (2026-10-04). |
| GET | /api/students/{id} | #getStudentById (`:64`) | SA, A, SM, ACC, T | path `id` (\d+) | `ApiResponse<StudentDetailResponse>` | yo'q | T — faqat o'z o'quvchisi (`assertOwnsStudent`). |
| POST | /api/students/{id}/freeze/preview | #previewFreeze (`:69`) | SA, A | path `id`; body `FreezeStudentRequest` (**ixtiyoriy**, bo'sh body ruxsat) | `ApiResponse<FreezeStudentResponse>` | yo'q | Bazaga yozmaydi. |
| POST | /api/students/{id}/freeze | #freezeStudent (`:81`) | SA, A | path `id`; body `FreezeStudentRequest` (ixt.) | `ApiResponse<FreezeStudentResponse>` "O'quvchi muzlatildi" | yo'q | Allaqachon FROZEN → 400. |
| POST | /api/students/{id}/unfreeze | #unfreezeStudent (`:93`) | SA, A | path `id`; body `UnfreezeStudentRequest` (@Valid) | `ApiResponse<StudentDetailResponse>` "Muzlatishdan chiqarildi" | yo'q | |
| GET | /api/students/{id}/balance-history | #getBalanceHistory (`:102`) | SA, A | path `id`; query `groupId: Long` (ixt.), `from: LocalDate` ISO, `to: LocalDate` ISO (ixt.) | `ApiResponse<List<BalanceHistoryItemDto>>` | yo'q | |
| POST | /api/students/{id}/balance-adjust | #adjustBalance (`:113`) | **SA** | path `id`; body `BalanceAdjustRequest` (@Valid) | `ApiResponse<BalanceHistoryItemDto>` "Balans tuzatildi" | yo'q | |
| POST | /api/students | #createStudent (`:122`) | SA, A | body `StudentRequest` (@Valid) | `ApiResponse<StudentResponse>` **201** "Student created" | yo'q | `admissionNumber`/`admissionDate` bo'sh bo'lsa avtomatik (`StudentService.java:140-151`). |
| PUT | /api/students/{id} | #updateStudent (`:130`) | SA, A | path `id`; body `StudentRequest` (@Valid) | `ApiResponse<StudentResponse>` "Student updated" | yo'q | To'liq PUT (barcha @NotBlank kerak). |
| POST | /api/students/{id}/transfer-group | #transferGroup (`:137`) | SA, A | path `id`; body `TransferGroupRequest` (@Valid) | `ApiResponse<StudentDetailResponse>` "Guruh o'zgartirildi" | yo'q | |
| PATCH | /api/students/{id}/payment-start-date | #updatePaymentStartDate (`:146`) | SA, A, ACC | path `id`; body `PaymentStartDateRequest` (@Valid) | `ApiResponse<StudentDetailResponse>` | yo'q | |
| DELETE | /api/students/{id} | #deleteStudent (`:156`) | SA, A (SecurityConfig:162 ∩ `:157`) | path `id` | `ApiResponse<Void>` "Student deactivated" | yo'q | Soft: status=LEFT (`StudentService.java:534-538`). |
| GET | /api/students/search | #searchStudents (`:163`) | SA, A, SM, ACC, T | query `q: String` (**required**), `page`=0, `size`=20 | `ApiResponse<PageResponse<StudentResponse>>` | PageResponse, createdAt DESC | `GET /api/students?search=` bilan deyarli dublikat, lekin T uchun **cheklovsiz** (Muammolar #S1). |
| POST | /api/students/import | #importStudentsFromFile (`:171`) | SA, A | multipart `file` (required=false, bo'sh → 400) | `ApiResponse<ImportResult>` "Import tugadi" | yo'q | `/api/import/students` bilan dublikat (`ImportController.java:34`). |
| POST | /api/students/import/validate | #validateStudentImportFile (`:184`) | SA, A | multipart `file` | `ApiResponse<ImportResult>` "Tekshiruv tugadi" | yo'q | Dry-run. |
| GET | /api/students/import/template | #downloadStudentImportTemplate (`:196`) | SA, A | — | `ResponseEntity<byte[]>` xlsx, `attachment; filename="oquvchilar_shablon.xlsx"` | yo'q | |
| GET | /api/students/export | #exportStudents (`:208`) | SA, A | — | `ResponseEntity<byte[]>` `text/csv`, `students.csv` | yo'q | Ustunlar: ID,UUID,First Name,Last Name,Phone,Admission Number,Gender,Status,Marketing Source,Created At (`StudentService.java:598`). |
| POST | /api/students/{id}/photo | #uploadPhoto (`:218`) | SA, A | path `id` (\d+); multipart `file` | `ApiResponse<StudentResponse>` "Rasm saqlandi" | yo'q | |
| GET | /api/students/stats | #getStats (`:236`) | SA, A | — | `ApiResponse<{total, active, frozen, finished, left: long, byGender:{[g]:long}, bySource:{[MarketingSource]:long}}>` | yo'q | `StudentService.java:574-592`. |
| GET | /api/students/left | #getLeftStudents (`:243`) | SA, A, SM, ACC, T | — | `ApiResponse<List<LeftStudentResponse>>` | **yo'q** (hammasi) | LEFT + GRADUATED; oxirgi yopilgan guruh, `leaveDate`, `exitReason` bilan (2026-10-04). |
| GET | /api/students/trial | #getTrialStudents (`:251`) | SA, A, SM, ACC, T | — | `ApiResponse<List<{studentId, studentName, phone, groupId, groupName, joinDate: LocalDate, lessonsAttended}>>` | yo'q | Faol TRIAL enrollmentlar (`StudentService.java:898-915`). |
| GET | /api/students/{id}/history | #getHistory (`:258`) | SA, A, SM, ACC, T | path `id` | `ApiResponse<List<{id, fromStatus: String, toStatus: String, reason, notes, changedAt: LocalDateTime}>>` | yo'q | changedAt DESC (`StudentService.java:919-935`). |

#### DTO tafsilotlari (Students)

- `StudentRequest` (`dto/request/StudentRequest.java:19-66`):
  - `firstName: String` @NotBlank; `lastName: String` @NotBlank
  - `phone: String` @NotBlank + `PhoneDeserializer` (@Pattern YO'Q)
  - `status: String` @NotBlank — `StudentStatus` nomi, registr farqsiz; noto'g'ri qiymat **jimgina ACTIVE** bo'ladi (`StudentService.java:635-641`)
  - `marketingSource: String` @NotBlank — `MarketingSource` nomi; noto'g'ri → jimgina `OTHER` (`StudentService.java:628-634`)
  - `admissionNumber: String`; `admissionDate: LocalDate`; `groupId: Long`
  - `studyFormat: StudyFormat` (ONLINE|OFFLINE; faqat `groupId` bilan ma'noli)
  - `courseId: Long`; `parentPhone: String` + `PhoneDeserializer`; `address`, `notes: String`; `birthDate: LocalDate`; `gender: String`; `referralStudentId: Long`; `photoUrl: String`
  - `parents: List<StudentParentRequest>`
- `StudentParentRequest` (`dto/request/StudentParentRequest.java:8-25`): `fullName: String` (ustun), `firstName`, `lastName: String`, `phone: String` + `PhoneDeserializer`, `relation: String` (FATHER|MOTHER|OTHER), `address: String`, `isPrimary: Boolean`. Validatsiya yo'q.
- `FreezeStudentRequest` (`dto/request/FreezeStudentRequest.java:6-11`): `groupId: Long` (null = barcha faol guruhlar), `reason: String`, `note: String`.
- `UnfreezeStudentRequest` (`dto/request/UnfreezeStudentRequest.java:9-19`): `groupId: Long` @NotNull; `paymentStartDate: LocalDate` (ixt., default bugun).
- `BalanceAdjustRequest` (`dto/request/BalanceAdjustRequest.java:10-17`): `groupId: Long` @NotNull; `amount: BigDecimal` @NotNull (manfiy bo'lishi mumkin — TAXMIN); `note: String` @NotBlank.
- `TransferGroupRequest` (`dto/request/TransferGroupRequest.java:8-23`): `fromGroupId: Long` (ixt.); `toGroupId: Long` @NotNull; `studyFormat: StudyFormat` (ixt., berilmasa eski yozuvdan); `reason`, `note: String`.
- `PaymentStartDateRequest` (`dto/request/PaymentStartDateRequest.java:9-14`): `paymentStartDate: LocalDate` @NotNull; `isTrial: Boolean` (true=TRIAL, false=to'lovli, null=o'zgarmaydi).
- `StudentResponse` (`dto/response/StudentResponse.java:18-45`): `id: Long`, `uuid: UUID`, `firstName`, `lastName`, `phone`, `parentPhone: String`, `birthDate: LocalDate`, `gender: String`, `marketingSource: MarketingSource`, `status: StudentStatus`, `notes`, `address`, `photoUrl`, `admissionNumber: String`, `admissionDate: LocalDate`, `referralStudentId: Long`, `currentGroupId: Long`, `currentGroupName: String`, `studyFormat: StudyFormat`, `paymentStatus: PaymentStatus`, `paymentStartDate`, `nextPaymentDate: LocalDate`, `monthlyFee`, `balance: BigDecimal`, `createdAt: LocalDateTime`.
- `StudentDetailResponse` (`dto/response/StudentDetailResponse.java:21-99`): `StudentResponse` ning barcha maydonlari (`:22-46`, `createdAt` bilan) + `activeGroups: List<GroupSummary>`, `paymentHistory: List<PaymentSummary>`, `attendanceSummary: Map<String,Integer>`, `parents: List<StudentParentInfo>`.
  - `GroupSummary` (`:58-70`): `groupId: Long`, `groupName`, `courseName`, `teacherName: String`, `paymentStatus: String` (enum emas!), `joinDate`, `leaveDate: LocalDate`, `isActive: Boolean`, `monthlyPrice: BigDecimal`, `studyFormat: StudyFormat`.
  - `PaymentSummary` (`:76-85`): `id: Long`, `receiptNumber: String`, `amount: BigDecimal`, `formattedAmount: String`, `paymentDate: LocalDate`, `paymentMethod: PaymentMethod`, `groupName: String`, `status: PaymentStatus`.
  - `StudentParentInfo` (`:91-98`): `parentId: Long`, `fullName`, `phone`, `address`, `relation: String`, `isPrimary: Boolean`.
- `FrozenStudentResponse`: `studentId: Long`, `fullName`, `phone: String`, `studentStatus`, `frozenDate: LocalDate` (eng oxirgi `frozenFrom`), `balance: BigDecimal` (Σ muzlatilgan yozilmalar ledger qoldig'i, ishorali), `lastGroupId: Long`, `lastGroupName: String`, `totalRemaining`, `totalDebt: BigDecimal`, `enrollments: [{studentGroupId, groupId, groupName, frozenFrom, balance, remainingAmount = max(0, balance), debt = max(0, −balance), note}]`.
- `LeftStudentResponse`: `id`, `firstName`, `lastName`, `fullName`, `phone`, `parentPhone`, `status`, `lastGroupId`, `lastGroupName`, `lastStudentGroupId`, `lastTeacherId: Long`, `lastTeacherName: String`, `leaveDate: LocalDate`, `exitReason: String`, `exitReasonCode: ExitReasonCode`, `exitReasonLabel: String`, `exitNotes`, `balance`, `debt: BigDecimal`, `updatedAt` (2026-11-11).
- `FreezeStudentResponse` (`dto/response/FreezeStudentResponse.java:16-39`): `studentId: Long`, `totalBalance: BigDecimal`, `groups: List<FrozenGroupBreakdown>`; `FrozenGroupBreakdown`: `groupId: Long`, `groupName: String`, `lessonsAttended: Integer`, `lessonsUsed: int` (alias), `lessonPrice`, `used`, `paid`, `balance: BigDecimal`.
- `BalanceHistoryItemDto` (`dto/response/BalanceHistoryItemDto.java:16-26`): `date: LocalDateTime`, `type: BalanceTransactionType`, `typeLabel: String`, `amount`, `balanceAfter: BigDecimal`, `note: String`, `groupId: Long`, `groupName`, `createdBy: String`.
- Enumlar:
  - `StudentStatus` (`entity/enums/StudentStatus.java:3-11`): ACTIVE, FROZEN, FINISHED, LEFT, GRADUATED, SUSPENDED, ARCHIVED.
  - `StudyFormat` (`entity/enums/StudyFormat.java:12-15`): ONLINE, OFFLINE.
  - `MarketingSource` (`entity/enums/MarketingSource.java:4-15`): INSTAGRAM, TELEGRAM, YOUTUBE, FACEBOOK, TARGET, SELF_CALL, FORMER_STUDENT, REFERRAL, WALK_IN, OFFLINE, LEAD, OTHER.
  - `PaymentStatus` (`entity/enums/PaymentStatus.java:8-16`): PAID, PENDING, OVERDUE, PARTIAL, CANCELLED, TRIAL, SUSPENDED, ARCHIVED, FROZEN.
  - `PaymentMethod` (`entity/enums/PaymentMethod.java:15-23`): CASH, CARD, CLICK, PAYME, UZUM, TERMINAL, BANK (faqat eski yozuvlar; yangi yozuvda 400 `payment.method.bankNotAccepted`, 2026-10-05), CASH_AND_CARD, OTHER.
  - `BalanceTransactionType` (`entity/enums/BalanceTransactionType.java:5-16`): LESSON_CHARGE, LESSON_REFUND, PAYMENT, PERIOD_CHARGE, PERIOD_REFUND, FREEZE, UNFREEZE, MANUAL_ADJUST.
- `ImportResult` — Teachers bo'limida.

---

### Parents — `controller/ParentController.java`

- Base path `/api/parents` (`ParentController.java:16`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig: `/api/parents/**` → SA, A, ACC (`SecurityConfig.java:149-150`) — barcha metodlar uchun.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/parents | #getAllParents (`:22`) | SA, A, ACC | query `page: int`=0, `size: int`=20 | `ApiResponse<PageResponse<ParentResponse>>` | PageResponse, faqat `isActive=true`, createdAt DESC (`service/ParentService.java:33-37`) | Qidiruv yo'q. |
| GET | /api/parents/{id} | #getParentById (`:29`) | SA, A, ACC | path `id: Long` | `ApiResponse<ParentResponse>` | yo'q | Nofaollarni ham qaytaradi. |
| POST | /api/parents | #createParent (`:34`) | SA, A | body `ParentRequest` (@Valid) | `ApiResponse<ParentResponse>` **201** "Parent created" | yo'q | `relation` default "OTHER" (`ParentService.java:51`). `studentId` berilsa bog'lanadi (TAXMIN). |
| PUT | /api/parents/{id} | #updateParent (`:41`) | SA, A | path `id`; body `ParentRequest` (@Valid) | `ApiResponse<ParentResponse>` "Parent updated" | yo'q | |
| DELETE | /api/parents/{id} | #deleteParent (`:48`) | SA, A (SecurityConfig:149 ∩ `:49`) | path `id` | `ApiResponse<Void>` "Parent deactivated" | yo'q | Soft: isActive=false (`ParentService.java:87-91`). |
| GET | /api/parents/student/{studentId} | #getParentsByStudent (`:55`) | SA, A, ACC | path `studentId: Long` | `ApiResponse<List<ParentResponse>>` | yo'q | |
| POST | /api/parents/{id}/link/{studentId} | #linkToStudentByPath (`:60`) | SA, A | path `id`, `studentId` | `ApiResponse<Void>` "Parent linked to student" | yo'q | Allaqachon bog'langan → 400. |
| POST | /api/parents/{id}/students | #linkToStudent (`:68`) | SA, A | path `id`; body `Map<String,Object>`: `{studentId: number (majburiy), relation?: string, isPrimary?: boolean}` | `ApiResponse<Void>` | yo'q | DTO/validatsiya yo'q; `studentId` yo'q → NPE → 500 (`ParentService.java:103`). |
| DELETE | /api/parents/{id}/students/{studentId} | #unlinkFromStudent (`:76`) | SA, A | path `id`, `studentId` | `ApiResponse<Void>` "Parent unlinked from student" | yo'q | StudentParent yozuvi **jismoniy** o'chiriladi (`ParentService.java:131`). |

#### DTO tafsilotlari (Parents)

- `ParentRequest` (`dto/request/ParentRequest.java:9-26`): `fullName: String` @NotBlank; `phone: String` @NotBlank + `PhoneDeserializer`; `address: String`; `relation: String` (FATHER|MOTHER|OTHER, erkin matn); `studentId: Long`.
- `ParentResponse` (`dto/response/ParentResponse.java:12-36`): `id: Long`, `fullName`, `phone`, `address`, `relation: String`, `studentId: Long`, `studentName: String`, `isActive: Boolean`, `linkedStudents: List<LinkedStudentResponse>`, `createdAt: LocalDateTime`. (`telegramChatId` javobda YO'Q.)
  - `LinkedStudentResponse` (`:28-35`): `studentId: Long`, `firstName`, `lastName`, `phone`, `relation: String`, `isPrimary: Boolean`.

---

### Settings — `controller/SettingsController.java`

- Base path `/api/settings` (`SettingsController.java:12`).
- SecurityConfig: `GET /api/settings/academic-year` → permitAll (`SecurityConfig.java:90`); boshqa GET → authenticated (`:91`); boshqa metodlar → SA, A (`:92`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/settings/academic-year | #getAcademicYear (`:15`) | **public** | — | `ApiResponse<String>` masalan `"2026 / 2027"` | yo'q | Sentabrdan boshlab yangi yil (`:18-24`); server sanasi bo'yicha, bazada sozlanmaydi. |

---

### Enums — `controller/EnumController.java`

- Base path `/api/enums` (`EnumController.java:23`). SecurityConfig: maxsus qoida yo'q → `anyRequest().authenticated()` (`SecurityConfig.java:199`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/enums/payment-methods | #getPaymentMethods (`:27`) | Har qanday auth | — | `ApiResponse<List<EnumOptionDto>>` | yo'q | 9 ta, `icon` emoji bilan (`entity/enums/PaymentMethod.java:15-23`). |
| GET | /api/enums/task-types | #getTaskTypes (`:39`) | Har qanday auth | — | `ApiResponse<List<EnumOptionDto>>` | yo'q | CALL, MEETING, MESSAGE, OTHER (`entity/enums/TaskType.java:14-17`). |
| GET | /api/enums/task-statuses | #getTaskStatuses (`:51`) | Har qanday auth | — | `ApiResponse<List<EnumOptionDto>>` | yo'q | OPEN, DONE, CANCELLED (`entity/enums/TaskStatus.java:15-17`); `icon: null`. |

- `EnumOptionDto` (`dto/response/EnumOptionDto.java:13-17`): `value: String`, `label: String`, `icon: String|null` (NON_NULL yo'q → `"icon": null` chiqadi).

---

### Global search — `controller/SearchController.java`

- Base path `/api/search` (`SearchController.java:24`); class-level `@Transactional(readOnly=true)` (`:26`).
- SecurityConfig: `/api/search/**` → authenticated (`SecurityConfig.java:193`); metodda `@PreAuthorize("isAuthenticated()")` (`:34`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | /api/search | #globalSearch (`:33`) | **Har qanday auth** (ST, P ham) | query `q: String` (**required**; <2 belgi → bo'sh `{}`) | `ApiResponse<Map<String,Object>>` | yo'q; har turdan max 5 | Shakl pastda. |

Javob shakli (`SearchController.java:43-102`):
```
{
  students: [{ id, type:"student", name, subtitle: phone, url:"/students/student-details/{id}", photoUrl }],
  teachers: [{ id, type:"teacher", name, subtitle: subjectSpecialization, url:"/teachers/teacher-details/{id}", photoUrl }],
  groups:   [{ id, type:"group",   name: groupName, subtitle: courseName|null, url:"/groups/{id}" }],   // photoUrl kaliti YO'Q
  total: int
}
```
`q` < 2 belgi bo'lsa `data: {}` — kalitlarsiz (`:36-38`).

---


## 2. O'quv jarayoni (guruh, akademik, davomat, imtihon, e'lon, ta'til, shartnoma)

> Bo'lim eslatmasi: `POST /api/timetable` `daysOfWeek` bor-yo'qligiga qarab ro'yxat yoki bitta obyekt qaytaradi (`ResponseEntity<?>`). Contract'da `pageNumber` `Page` dan olinadi, boshqa joylarda so'rovdagi qiymatdan.

### Guruhlar — `controller/GroupController.java`

- Base path: `/api/groups` (`controller/GroupController.java:24`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig qoidalari:
  - GET `/api/groups/**` → SA, A, ACC, T (`config/SecurityConfig.java:106-107`).
  - POST/PUT/PATCH uchun maxsus qoida yo'q, `anyRequest().authenticated()` ishlaydi (`:199`).
  - DELETE → SA, A (`:196-197`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/groups` | `getAllGroups` (`GroupController.java:31-36`) | SA, A, ACC, T | query `status: GroupStatus` (ixtiyoriy; enum, **katta harf, case-sensitive**) | `ApiResponse<List<GroupResponse>>` | yo'q | TEACHER faqat o'z guruhlarini ko'radi (`service/GroupService.java:67-72`). Ro'yxatda `studentGroups`/`students` to'ldirilmaydi (`toResponse(g,false,…)`, `GroupService.java:80`). Noto'g'ri enum → 400 (TypeMismatch). |
| GET | `/api/groups/{id}/schedule` | `getSchedule` (`:38-43`) | SA, A, ACC, T | path `id: Long` | `ApiResponse<List<GroupResponse.ScheduleDayResponse>>` | yo'q | TEACHER uchun egalik tekshiruvi bor (`GroupService.java:92-96`). |
| GET | `/api/groups/{id}/lesson-days` | `getLessonDays` (`:45-49`) | SA, A, ACC, T | path `id: Long` | `ApiResponse<GroupLessonDaysResponse>` | yo'q | Avval `GroupScheduleDay`, u bo'sh bo'lsa `Timetable` dan olinadi. Kun katta harfda, vaqt `"HH:mm"` (`GroupService.java:99-138`). |
| GET | `/api/groups/{id}/suspended-students` | `getSuspendedStudents` (`:51-56`) | SA, A | path `id: Long` | `ApiResponse<List<SuspendedStudentResponse>>` | yo'q | URL qoidasi ACC/T ga ruxsat beradi, lekin `@PreAuthorize` ularni rad etadi. |
| GET | `/api/groups/{id}` | `getGroupById` (`:58-62`) | SA, A, ACC, T | path `id: Long` | `ApiResponse<GroupResponse>` | yo'q | `studentGroups` va `students` (alias) to'ldiriladi. TEACHER uchun egalik tekshiruvi bor (`GroupService.java:85-89`). |
| POST | `/api/groups` | `createGroup` (`:64-69`) | SA, A | body `GroupRequest` (@Valid) | **201** `ApiResponse<GroupResponse>`, message "Group created" | yo'q | `status` berilmasa ACTIVE (`GroupService.java:219-221`). |
| PUT | `/api/groups/{id}` | `updateGroup` (`:71-76`) | SA, A | path `id`; body `GroupRequest` (@Valid) | `ApiResponse<GroupResponse>` | yo'q | **To'liq almashtirish**: `teacherId: null` yuborilsa o'qituvchi olib tashlanadi (`GroupService.java:263-268`). `status` bo'sh bo'lsa joriy status saqlanadi (`:258-261`). `scheduleDays`/`schedules` ikkalasi ham null bo'lsa jadval o'zgarmaydi (`:273-279`). |
| PATCH | `/api/groups/{id}/status` | `updateStatus` (`:78-85`) | SA, A | path `id`; **query** `status: String` (majburiy; case-insensitive) | `ApiResponse<GroupResponse>`, message "Status yangilandi" | yo'q | Noto'g'ri qiymat → 400 (`GroupService.java:653-662`). Param umuman bo'lmasa → 500 (TAXMIN). 2026-10-10: ACTIVE/FORMING ga `endDate < bugun` bilan → 400 `group.endDate.past`; holat o'zgarsa hisob tiklanadi (yuqoridagi "guruh tugash sanasi" bo'limi). |
| GET | `/api/groups/{id}/end-date-impact` | `getEndDateImpact` | SA, A | path `id`; query `endDate` (ISO, ixtiyoriy) | `ApiResponse<GroupEndDateDtos.Impact>` | yo'q | 2026-10-10, yangi. Faqat o'qiydi. Batafsil — "guruh tugash sanasi" bo'limi. |
| GET | `/api/groups/attention` | `getAttention` | SA, A | — | `ApiResponse<GroupEndDateDtos.Attention>` | yo'q | 2026-10-10, yangi. `end_date` o'tgan/noto'g'ri ACTIVE/FORMING guruhlar va R3 sababli to'xtagan yozilmalar. |
| DELETE | `/api/groups/{id}` | `deleteGroup` (`:87-92`) | SA, A | path `id` | `ApiResponse<Void>` (`data:null`), message "Group cancelled" | yo'q | **Soft**: status CANCELLED ga o'tadi (`GroupService.java:510-514`). |
| POST | `/api/groups/students` | `addStudentToGroup` (`:94-102`) | SA, A | body `StudentGroupRequest` (@Valid) | **201** `ApiResponse<String>`, `data:"OK"` | yo'q | Guruh to'lgan bo'lsa yoki o'quvchi allaqachon a'zo bo'lsa → 400 (`GroupService.java:527,533`). |
| DELETE | `/api/groups/{groupId}/students/{studentId}` | `removeStudentFromGroup` (`:104-110`) | SA, A | path `groupId`, `studentId` | `ApiResponse<Void>` | yo'q | Faqat `isActive=false` va `leaveDate` o'rnatiladi, keyin payment schedule tozalanadi (`GroupService.java:600-608`). Student statusi o'zgarmaydi. |
| POST | `/api/groups/{groupId}/remove-student` | `removeStudentWithReason` (`:112-122`) | SA, A | path `groupId`; body `RemoveStudentRequest` (**@Valid yo'q**) | `ApiResponse<String>`, `data:"OK"` | yo'q | `reason` bo'yicha student statusi o'zgaradi: GRADUATED/LEFT/SUSPENDED, TRANSFERRED bo'lsa o'zgarmaydi. Status tarixi yoziladi (`GroupService.java:613-650`). |
| POST | `/api/groups/{groupId}/students/create-and-add` | `createAndAddStudent` (`:124-132`) | SA, A | path `groupId`; body `StudentCreateAndAddRequest` (@Valid) | **201** `ApiResponse<StudentResponse>` | yo'q | `StudentService.createAndAddStudentToGroup`. |

**DTO tafsilotlari**

`GroupRequest` (`dto/request/GroupRequest.java:12-55`):
- `groupName: String` — `@NotBlank` (:13-14)
- `courseId: Long` — `@NotNull` (:15-16)
- `teacherId: Long` (:17)
- `room: String` (:18)
- `classroomId: Long` (:20)
- `maxStudents: Integer = 20` — `@Min(1)` (:21-22)
- `startDate: LocalDate` — `@NotNull` (:23-24)
- `endDate: LocalDate` (:25)
- `notes: String` (:26)
- `status: String` — FORMING/ACTIVE/COMPLETED/CANCELLED, case-insensitive (:27-32)
- `schedules: List<ScheduleRequest>` — legacy (:34)
- `scheduleDays: List<ScheduleDayRequest>` (:35)
- `ScheduleDayRequest` va `ScheduleRequest` bir xil tuzilgan (:37-54): `{dayOfWeek: String, startTime: String, endTime: String, roomId: Long, roomNumber: String}`

`RemoveStudentRequest` (`dto/request/RemoveStudentRequest.java:6-11`):
- `studentId: Long`
- `reason: String` — GRADUATED | LEFT | TRANSFERRED | SUSPENDED | OTHER
- `notes: String`
- Validatsiya yo'q.

`StudentGroupRequest` (`dto/request/StudentGroupRequest.java:12-34`):
- `studentId: Long` — `@NotNull`
- `groupId: Long` — `@NotNull`
- `joinDate: LocalDate`
- `isTrial: Boolean = false`
- `paymentStartDate: LocalDate`
- `monthlyFee: BigDecimal`
- `discountPercentage: BigDecimal`
- `monthlyPriceOverride: BigDecimal` — legacy
- `paymentType: PaymentType` — MONTHLY | PER_LESSON (`entity/enums/PaymentType.java:3`)
- `lessonPrice: BigDecimal`
- `studyFormat: StudyFormat` — ONLINE | OFFLINE (`entity/enums/StudyFormat.java:12`)
- `notes: String`

`StudentCreateAndAddRequest` (`dto/request/StudentCreateAndAddRequest.java:14-42`):
- `firstName: String` — `@NotBlank`
- `lastName: String` — `@NotBlank`
- `phone: String` — `@NotBlank`, `@JsonDeserialize(using=PhoneDeserializer)` (:22-24)
- `gender: String`
- `marketingSource: String` — bu yerda String, lekin `StudentResponse` da enum
- `parentPhone: String` — `@JsonDeserialize(PhoneDeserializer)` (:29-30)
- `paymentStartDate: LocalDate` — `@NotNull`
- `monthlyFee: BigDecimal`
- `paymentType: PaymentType`
- `lessonPrice: BigDecimal`
- `isTrial: Boolean = false`

`GroupResponse` (`dto/response/GroupResponse.java:16-77`):
- Maydonlar: `id: Long`, `uuid: UUID`, `groupName: String`, `courseId: Long`, `courseName: String`, `teacherId: Long`, `teacherName: String`, `room: String`, `classroomId: Long`, `classroomName: String`, `monthlyFee: BigDecimal` (course.monthlyPrice), `coursePrice: BigDecimal`, `maxStudents: Integer`, `currentStudents: Integer`, `startDate: LocalDate`, `endDate: LocalDate`, `notes: String`, `status: GroupStatus` (FORMING | ACTIVE | COMPLETED | CANCELLED, `entity/enums/GroupStatus.java:2`), `schedules: List<ScheduleResponse>`, `scheduleDays: List<ScheduleDayResponse>`, `studentGroups: List<StudentSummary>`, `students: List<StudentSummary>` (alias), `createdAt: LocalDateTime`.
- `StudentSummary` (:49-63): `{studentId: Long, fullName: String, studentName: String (alias), phone: String, joinedAt: LocalDate, joinDate: LocalDate (alias), paymentStatus: String, paymentStartDate: LocalDate, nextPaymentDate: LocalDate, monthlyFee: BigDecimal, status: String}`
- `ScheduleDayResponse` (:69-76): `{id: Long, dayOfWeek: String, startTime: String, endTime: String, roomNumber: String, roomId: Long}` — vaqt satr ko'rinishida, qanday saqlangan bo'lsa shunday qaytadi.

`ScheduleResponse` (`dto/response/ScheduleResponse.java:6-13`):
- `{id: Long, dayOfWeek: java.time.DayOfWeek, startTime: LocalTime, endTime: LocalTime, roomId: Long, roomNumber: String}`
- Diqqat: `scheduleDays` dagi ma'lumotning o'zi, lekin boshqa turlarda keladi.

`GroupLessonDaysResponse` (`dto/response/GroupLessonDaysResponse.java:14-29`):
- `{groupId: Long, groupName: String, days: List<LessonDayItem>}`
- `LessonDayItem`: `{dayOfWeek: String, startTime: String "HH:mm", endTime: String, roomName: String}`

`SuspendedStudentResponse` (`dto/response/SuspendedStudentResponse.java:11-19`):
- `{studentId: Long, studentName: String, groupId: Long, groupName: String, suspendedAt: LocalDateTime, suspensionReason: String, daysSinceSuspended: Long}`

`StudentResponse` (`dto/response/StudentResponse.java:18-45`):
- Maydonlar: `id: Long`, `uuid: UUID`, `firstName: String`, `lastName: String`, `phone: String`, `parentPhone: String`, `birthDate: LocalDate`, `gender: String`, `marketingSource: MarketingSource`, `status: StudentStatus`, `notes: String`, `address: String`, `photoUrl: String`, `admissionNumber: String`, `admissionDate: LocalDate`, `referralStudentId: Long`, `currentGroupId: Long`, `currentGroupName: String`, `studyFormat: StudyFormat`, `paymentStatus: PaymentStatus`, `paymentStartDate: LocalDate`, `nextPaymentDate: LocalDate`, `monthlyFee: BigDecimal`, `balance: BigDecimal`, `createdAt: LocalDateTime`.
- Enum qiymatlari:
  - `MarketingSource` (`entity/enums/MarketingSource.java:3`): INSTAGRAM, TELEGRAM, YOUTUBE, FACEBOOK, TARGET, SELF_CALL, FORMER_STUDENT, REFERRAL, WALK_IN, OFFLINE, LEAD, OTHER
  - `StudentStatus` (`entity/enums/StudentStatus.java:3`): ACTIVE, FROZEN, FINISHED, LEFT, GRADUATED, SUSPENDED, ARCHIVED
  - `PaymentStatus` (`entity/enums/PaymentStatus.java:7`): PAID, PENDING, OVERDUE, PARTIAL, CANCELLED, TRIAL, SUSPENDED, ARCHIVED, FROZEN

---

### Kurslar — `controller/CourseController.java`

- Base path: `/api/courses` (`CourseController.java:13`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig qoidalari:
  - GET `/api/courses/**` → SA, A, T (`SecurityConfig.java:108-109`).
  - POST/PUT → `:199` (authenticated).
  - DELETE → `:196`.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/courses` | `getAllCourses` (`:18-23`) | SA, A, T | query `activeOnly: boolean` (default `true`) | `ApiResponse<List<CourseResponse>>` | yo'q | ACCOUNTANT kira olmaydi. |
| GET | `/api/courses/{id}` | `getCourseById` (`:25-29`) | SA, A, T | path `id` | `ApiResponse<CourseResponse>` | yo'q | |
| POST | `/api/courses` | `createCourse` (`:31-36`) | SA, A | body `CourseRequest` (@Valid) | **201** `ApiResponse<CourseResponse>` | yo'q | |
| PUT | `/api/courses/{id}` | `updateCourse` (`:38-42`) | SA, A | path `id`; body `CourseRequest` (@Valid) | `ApiResponse<CourseResponse>` | yo'q | |
| DELETE | `/api/courses/{id}` | `deleteCourse` (`:44-49`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | **Soft**: `isActive=false` (`service/CourseService.java:70-74`). |

**DTO**

`CourseRequest` (`dto/request/CourseRequest.java:6-14`):
- `courseName: String` — `@NotBlank`
- `description: String`
- `durationMonths: Integer` — `@NotNull`, `@Min(1)`
- `lessonsCount: Integer` — `@NotNull`, `@Min(1)`
- `monthlyPrice: BigDecimal` — `@NotNull`, `@DecimalMin("0.0")`
- `lessonPrice: BigDecimal` — `@DecimalMin("0.0")`, ixtiyoriy

`CourseResponse` (`dto/response/CourseResponse.java:7-18`):
- `{id: Long, uuid: UUID, courseName: String, description: String, durationMonths: Integer, lessonsCount: Integer, monthlyPrice: BigDecimal, lessonPrice: BigDecimal, isActive: Boolean, createdAt: LocalDateTime}`

---

### Xonalar — `controller/ClassroomController.java`

- Base path: `/api/classrooms` (`ClassroomController.java:17`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig qoidalari:
  - GET `/api/classrooms` va `/api/classrooms/**` → SA, A, T (`SecurityConfig.java:104-105`).
  - Boshqa metodlar → SA, A (`:179-180`).
  - DELETE ham `:179` ga tushadi, chunki u `:196` dan oldin turadi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/classrooms` | `getAll` (`:23-27`) | SA, A, T | — | `ApiResponse<List<ClassroomResponse>>` | yo'q | Nofaol xonalar ham qaytadi, roomNumber bo'yicha tartiblangan (`service/ClassroomService.java:23-27`). |
| GET | `/api/classrooms/{id}` | `getById` (`:29-33`) | SA, A, T | path `id` | `ApiResponse<ClassroomResponse>` | yo'q | |
| POST | `/api/classrooms` | `create` (`:35-42`) | SA, A | body `ClassroomRequest` (@Valid) | **201** `ApiResponse<ClassroomResponse>`, message "Xona qo'shildi" | yo'q | |
| PUT | `/api/classrooms/{id}` | `update` (`:44-52`) | SA, A | path `id`; body `ClassroomRequest` (**@Valid yo'q**) | `ApiResponse<ClassroomResponse>` | yo'q | `roomNumber` bo'sh bo'lsa ham qabul qilinadi. |
| DELETE | `/api/classrooms/{id}` | `delete` (`:54-59`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | **Hard delete** (`ClassroomService.java:79-84`). FK bo'lsa 500 bo'lishi mumkin (TAXMIN). |

**DTO**

`ClassroomRequest` (`dto/request/ClassroomRequest.java:7-15`):
- `roomNumber: String` — `@NotBlank`
- `capacity: Integer`
- `roomType: String` — THEORY | PRACTICE | LAB | OTHER; enum emas, oddiy satr
- `description: String`
- `isActive: Boolean`

`ClassroomResponse` (`dto/response/ClassroomResponse.java:11-19`):
- `{id: Long, roomNumber: String, capacity: Integer, roomType: String, description: String, isActive: Boolean, createdAt: LocalDateTime}`

---

### Akademik (Classes / Sections / Subjects / Timetable) — `controller/AcademicController.java`

- Class-level `@RequestMapping` yo'q, har bir metod to'liq yo'lni o'zi yozadi (`AcademicController.java:14-16`). Class-level `@PreAuthorize` ham yo'q.
- Barcha operatsiyalar `service/AcademicService.java` ga tushadi.

#### A) Classes — `/api/classes`

SecurityConfig'da `/api/classes` uchun alohida qoida yo'q:
- GET/POST/PUT → `anyRequest().authenticated()` (`SecurityConfig.java:199`)
- DELETE → `:196`

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/classes` | `getAllClasses` (`:22-27`) | **AUTH** (hamma rol) | query `page: int=0`, `size: int=20` | `ApiResponse<PageResponse<ClassResponse>>` | PageResponse, `createdAt DESC`, faqat `isActive=true` (`AcademicService.java:46-54`) | `@PreAuthorize` yo'q |
| GET | `/api/classes/{id}` | `getClassById` (`:29-32`) | **AUTH** | path `id` | `ApiResponse<ClassResponse>` | yo'q | `@PreAuthorize` yo'q |
| POST | `/api/classes` | `createClass` (`:34-39`) | SA, A | body `ClassRequest` (@Valid) | **201** `ApiResponse<ClassResponse>` | yo'q | |
| PUT | `/api/classes/{id}` | `updateClass` (`:41-46`) | SA, A | path `id`; body `ClassRequest` (@Valid) | `ApiResponse<ClassResponse>` | yo'q | |
| DELETE | `/api/classes/{id}` | `deleteClass` (`:48-53`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft: `isActive=false` (`AcademicService.java:80-84`) |

#### B) Sections — `/api/sections`

SecurityConfig qoidalari Classes bilan bir xil (`:199`, DELETE `:196`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/sections` | `getAllSections` (`:57-62`) | **AUTH** | query `page=0`, `size=20` | `ApiResponse<PageResponse<SectionResponse>>` | PageResponse, `createdAt DESC` (`AcademicService.java:89`) | |
| GET | `/api/sections/{id}` | `getSectionById` (`:64-67`) | **AUTH** | path `id` | `ApiResponse<SectionResponse>` | yo'q | |
| POST | `/api/sections` | `createSection` (`:69-74`) | SA, A | body `SectionRequest` (@Valid) | **201** `ApiResponse<SectionResponse>` | yo'q | |
| PUT | `/api/sections/{id}` | `updateSection` (`:76-81`) | SA, A | path `id`; body `SectionRequest` (@Valid) | `ApiResponse<SectionResponse>` | yo'q | |
| DELETE | `/api/sections/{id}` | `deleteSection` (`:83-88`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft (`AcademicService.java:129-133`) |

#### C) Subjects — `/api/subjects`

SecurityConfig qoidalari Classes bilan bir xil.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/subjects` | `getAllSubjects` (`:92-97`) | **AUTH** | query `page=0`, `size=20` | `ApiResponse<PageResponse<SubjectResponse>>` | PageResponse (`AcademicService.java:138`) | |
| GET | `/api/subjects/{id}` | `getSubjectById` (`:99-102`) | **AUTH** | path `id` | `ApiResponse<SubjectResponse>` | yo'q | |
| POST | `/api/subjects` | `createSubject` (`:104-109`) | SA, A | body `SubjectRequest` (@Valid) | **201** `ApiResponse<SubjectResponse>` | yo'q | |
| PUT | `/api/subjects/{id}` | `updateSubject` (`:111-116`) | SA, A | path `id`; body `SubjectRequest` (@Valid) | `ApiResponse<SubjectResponse>` | yo'q | |
| DELETE | `/api/subjects/{id}` | `deleteSubject` (`:118-123`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft (`AcademicService.java:176-180`) |

#### D) Timetable — `/api/timetable`

SecurityConfig qoidalari:
- GET `/api/timetable/grid` → SA, A, T (`SecurityConfig.java:100-101`).
- GET `/api/timetable/**` → SA, A, T (`:102-103`). Bu qoida `/api/timetable` ning o'zini ham qamraydi (PathPattern'da `/**` nol segmentni ham qabul qiladi).
- POST/PUT → `:199` (authenticated).
- DELETE → `:196`.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/timetable` | `getAllTimetable` (`:127-133`) | SA, A, T | query `page=0`, `size=20` | `ApiResponse<PageResponse<TimetableResponse>>` | PageResponse, `createdAt DESC` (`AcademicService.java:185-199`) | TEACHER uchun `findByTeacherScope` bilan filtrlanadi. 2026-11-19: standart holda faqat ACTIVE/FORMING va `end_date` o'tmagan guruhlar; `includeClosed=true` (SA, A) — hammasi (yuqoridagi Yangilanishlar). |
| GET | `/api/timetable/group/{groupId}` | `getTimetableByGroup` (`:135-139`) | SA, A, T | path `groupId` | `ApiResponse<List<TimetableResponse>>` | yo'q | TEACHER uchun `assertOwnsGroup` (`AcademicService.java:216-220`). |
| GET | `/api/timetable/by-room` | `getByRoom` (`:141-145`) | SA, A, T | query `dayOfWeek: String` (majburiy; MONDAY..SUNDAY, case-insensitive) | **`RoomTimetableDto` — ApiResponse envelope YO'Q** | yo'q | Noto'g'ri kun → 400 (`AcademicService.java:675-684`). TEACHER faqat o'z darslarini ko'radi (`:392-399`). |
| GET | `/api/timetable/grid` | `getTimetableGrid` (`:147-152`) | SA, A, T | query `dayOfWeek: String` (majburiy) | `ApiResponse<TimetableGridResponse>` | yo'q | Faqat faol xonalar. Qat'iy qiymatlar: `startTime:"08:00"`, `endTime:"22:00"`, `slotMinutes:30`. `color` groupId bo'yicha palitradan olinadi (`AcademicService.java:273-313`). |
| GET | `/api/timetable/{id}` | `getTimetableById` (`:154-158`) | SA, A, T | path `id` | `ApiResponse<TimetableResponse>` | yo'q | TEACHER o'z darsi bo'lmasa → 403 (`AcademicService.java:401-410`). |
| GET | `/api/timetable/class/{classId}` | `getTimetableByClass` (`:160-164`) | SA, A, T | path `classId` | `ApiResponse<List<TimetableResponse>>` | yo'q | TEACHER uchun natija filtrlanadi, 403 qaytmaydi (`:209-214`). |
| GET | `/api/timetable/teacher/{teacherId}` | `getTimetableByTeacher` (`:166-170`) | SA, A, T | path `teacherId` | `ApiResponse<List<TimetableResponse>>` | yo'q | TEACHER boshqa teacherId so'rasa → 403 (`:223-231`). |
| POST | `/api/timetable` | `createTimetable` (`:172-184`) | SA, A | body `TimetableRequest` (@Valid) | **201**, `ResponseEntity<?>`: `daysOfWeek` bo'sh bo'lmasa `ApiResponse<List<TimetableResponse>>` ("Timetable entries created"), aks holda `ApiResponse<TimetableResponse>` ("Timetable entry created") | yo'q | **Javob shakli polimorf.** Xona/o'qituvchi to'qnashuvi yoki start ≥ end bo'lsa → 400 (`AcademicService.java:534-561`). `dayOfWeek` ham, `daysOfWeek` ham berilmasa → 400 (`:629-631`). |
| PUT | `/api/timetable/{id}` | `updateTimetable` (`:186-191`) | SA, A | path `id`; body `TimetableRequest` (@Valid) | `ApiResponse<TimetableResponse>` | yo'q | Faqat bitta `dayOfWeek` ishlatiladi, `daysOfWeek` e'tiborsiz qoldiriladi. `dayOfWeek` bo'sh bo'lsa → 400 (`AcademicService.java:517`). Null ID lar mavjud bog'lanishni o'chirmaydi (`:521-530`). |
| DELETE | `/api/timetable/{id}` | `deleteTimetable` (`:193-198`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | **Hard delete** (`AcademicService.java:353-355`). |

Yo'l tartibi: `/grid` va `/by-room` literal segmentlar bo'lgani uchun `/{id}` dan ustun turadi (Spring MVC'da literal naqsh aniqroq hisoblanadi).

**DTO (Academic)**

`ClassRequest` (`dto/request/ClassRequest.java:7-11`):
- `className: String` — `@NotBlank`
- `classCode: String`

`SectionRequest` (`dto/request/SectionRequest.java:7-14`):
- `sectionName: String` — `@NotBlank`
- `classId: Long`
- `teacherId: Long`
- `room: String`
- `maxStudents: Integer`

`SubjectRequest` (`dto/request/SubjectRequest.java:7-13`):
- `subjectName: String` — `@NotBlank`
- `subjectCode: String`
- `classId: Long`
- `teacherId: Long`

`TimetableRequest` (`dto/request/TimetableRequest.java:10-35`):
- `groupId: Long`
- `classId: Long`
- `sectionId: Long`
- `subjectId: Long`
- `teacherId: Long`
- `classroomId: Long`
- `dayOfWeek: String` — eski format, bitta kun
- `daysOfWeek: List<String>` — yangi format, bir necha kun
- `startTime: LocalTime` — `@NotNull`; `"HH:mm"` yoki `"HH:mm:ss"`
- `endTime: LocalTime` — `@NotNull`
- `academicYear: String`
- `roomNumber: String` — `classroomId` bo'lmasa, xona raqam bo'yicha qidiriladi

`ClassResponse` (`dto/response/ClassResponse.java:7-13`):
- `{id: Long, className: String, classCode: String, isActive: Boolean, createdAt: LocalDateTime}`

`SectionResponse` (`dto/response/SectionResponse.java:7-18`):
- `{id: Long, sectionName: String, classId: Long, className: String, teacherId: Long, teacherName: String, room: String, maxStudents: Integer, isActive: Boolean, createdAt: LocalDateTime}`

`SubjectResponse` (`dto/response/SubjectResponse.java:7-17`):
- `{id: Long, subjectName: String, subjectCode: String, classId: Long, className: String, teacherId: Long, teacherName: String, isActive: Boolean, createdAt: LocalDateTime}`

`TimetableResponse` (`dto/response/TimetableResponse.java:8-28`):
- Maydonlar: `id: Long`, `groupId: Long`, `groupName: String`, `classId: Long`, `className: String`, `sectionId: Long`, `sectionName: String`, `subjectId: Long`, `subjectName: String`, `teacherId: Long`, `teacherName: String`, `classroomId: Long`, `roomName: String`, `roomNumber: String`, `dayOfWeek: String`, `startTime: LocalTime`, `endTime: LocalTime`, `academicYear: String`, `createdAt: LocalDateTime`.

`RoomTimetableDto` (`dto/response/RoomTimetableDto.java:8-11`):
- `{classrooms: List<ClassroomBriefDto>, lessons: List<RoomLessonDto>}`
- `ClassroomBriefDto` (`dto/response/ClassroomBriefDto.java:10-14`): `{id: Long, name: String, capacity: Integer}`
- `RoomLessonDto` (`dto/response/RoomLessonDto.java:6-19`): `{id: Long, classroomId: Long, groupId: Long, groupName: String, teacherId: Long, teacherName: String, startTime: String "HH:mm", endTime: String, studentCount: long, capacity: Integer, freeSeats: Integer, courseColor: String}`. `courseColor` hech qachon to'ldirilmaydi, doim `null` (`AcademicService.java:238-266`).

`TimetableGridResponse` (`dto/response/TimetableGridResponse.java:15-52`):
- `{dayOfWeek: String, startTime: String, endTime: String, slotMinutes: int, rooms: List<TimetableGridRoomDto>, entries: List<TimetableGridEntryDto>}`
- `TimetableGridRoomDto`: `{id: Long, name: String, capacity: Integer}`
- `TimetableGridEntryDto`: `{id: Long, roomId: Long, groupId: Long, groupName: String, courseName: String, teacherName: String, startTime: String "HH:mm", endTime: String, color: String "#rrggbb"}`

---

### Davomat — `controller/AttendanceController.java`

- Base path: `/api/attendance` (`AttendanceController.java:17`).
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','TEACHER')")` (`:19`).
- SecurityConfig: `/api/attendance/**` → SA, A, T (`SecurityConfig.java:165-166`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/attendance/mark` | `markAttendance` (`:23-28`) | SA, A, T | body `AttendanceRequest` (@Valid) | **200** (201 emas) `ApiResponse<List<AttendanceResponse>>`, message "Attendance marked" | yo'q | Upsert, kalit: (student, group, sana). To'liq qoidalar quyidagi oqimda. |
| GET | `/api/attendance/missing/my` | `getMyMissingAttendance` (`:30-37`) | **faqat T** (metod `@PreAuthorize` class darajasidagisini bekor qiladi, `:31`) | query `from: LocalDate` (ISO, ixtiyoriy), `to: LocalDate` (ixtiyoriy) | `ApiResponse<TeacherMissingAttendanceResponse>` | yo'q | Default oraliq: bugun−30 kun … bugun. `to` kelajakda bo'lsa bugungacha qisqartiriladi (`service/AttendanceService.java:220-227`). Faqat `missingCount>0` bo'lgan guruhlar qaytadi. |
| GET | `/api/attendance/missing` | `getMissingAttendance` (`:39-46`) | SA, A, T | query `groupId: Long` (**majburiy**), `from`, `to` (ixtiyoriy) | `ApiResponse<MissingAttendanceResponse>` | yo'q | TEACHER uchun `assertOwnsGroup` (`AttendanceService.java:194-199`). |
| GET | `/api/attendance/group/{groupId}` | `getGroupAttendance` (`:48-54`) | SA, A, T | path `groupId`; query `date: LocalDate` (ixtiyoriy, default bugun) | `ApiResponse<List<AttendanceResponse>>` | yo'q | Shu kunga davomat bo'lmasa, faol a'zolar "bo'sh shablon" sifatida qaytadi: `id:null`, `status:null`, `notes:""`, `groupName:null` (`AttendanceService.java:376-399`). |
| GET | `/api/attendance/student/{studentId}` | `getStudentAttendance` (`:56-61`) | SA, A, T | path `studentId` | `ApiResponse<List<AttendanceResponse>>` | yo'q (to'liq tarix, sana DESC) | TEACHER uchun `assertOwnsStudent`. Tekshiruvdan o'tgach o'quvchining **barcha** guruhlardagi davomati qaytadi (`AttendanceService.java:401-406`). |

**DTO**

`AttendanceRequest` (`dto/request/AttendanceRequest.java:8-20`):
- `groupId: Long` — `@NotNull`
- `date: LocalDate` — `@NotNull`
- `attendances: List<StudentAttendanceItem>` — `@NotNull`. Bo'sh ro'yxat ham qabul qilinadi; elementlarga `@Valid` qo'yilmagan.
- `StudentAttendanceItem`:
  - `studentId: Long`
  - `status: AttendanceStatus` — PRESENT | ABSENT | EXCUSED | LATE (`entity/enums/AttendanceStatus.java:2`); null bo'lsa PRESENT
  - `notes: String`
  - `excused: Boolean`
  - `excuseReason: String`

`AttendanceResponse` (`dto/response/AttendanceResponse.java:7-19`):
- `{id: Long, studentId: Long, studentName: String, groupId: Long, groupName: String, attendanceDate: LocalDate, status: AttendanceStatus, notes: String, excused: Boolean, excuseReason: String, createdAt: LocalDateTime}`

`MissingAttendanceResponse` (`dto/response/MissingAttendanceResponse.java:15-30`):
- `{groupId: Long, groupName: String, missingDates: List<MissingDateItem>, missingCount: int}`
- `MissingDateItem`: `{date: LocalDate, dayOfWeek: String (MONDAY…), startTime: String "HH:mm"}`

`TeacherMissingAttendanceResponse` (`dto/response/TeacherMissingAttendanceResponse.java:14-17`):
- `{totalMissing: int, groups: List<MissingAttendanceResponse>}`

---

### Davomat qulfini ochish so'rovlari — `controller/AttendanceUnlockRequestController.java`

- Base path: `/api/attendance/unlock-requests` (`AttendanceUnlockRequestController.java:20`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig: `/api/attendance/**` → SA, A, T (`SecurityConfig.java:165-166`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/attendance/unlock-requests` | `createRequest` (`:26-32`) | **T** | body `AttendanceUnlockCreateDto` (@Valid) | **201** `ApiResponse<AttendanceUnlockResponseDto>`, "Unlock request submitted" | yo'q | Guruh teacherga tegishli bo'lishi shart. Shu teacher+guruh+sana uchun PENDING so'rov allaqachon bo'lsa → 400 "So'rov allaqachon yuborilgan" (`service/AttendanceUnlockRequestService.java:40-64`). |
| GET | `/api/attendance/unlock-requests` | `getRequests` (`:35-44`) | SA, A | query `status: String` (default `"PENDING"`; PENDING/APPROVED/REJECTED, case-insensitive; noto'g'risi → 400), `groupId: Long` (ixtiyoriy), `date: LocalDate` (ixtiyoriy) | `ApiResponse<List<AttendanceUnlockResponseDto>>` | yo'q (`createdAt DESC`) | "Barcha statuslar" rejimi yo'q: `status` har doim filtr sifatida qo'llanadi (`AttendanceUnlockRequestService.java:71-78, 180-189`). |
| GET | `/api/attendance/unlock-requests/my` | `getMyRequests` (`:52-59`) | **T** | query `groupId`, `date` (ixtiyoriy) | `ApiResponse<List<AttendanceUnlockResponseDto>>` | yo'q | Filtr bo'lmasa teacherning barcha so'rovlari, hamma statuslar bilan qaytadi (`:89-98`). |
| PATCH | `/api/attendance/unlock-requests/{id}/approve` | `approveRequest` (`:61-67`) | SA, A | path `id`; body `AttendanceUnlockApproveDto` (**ixtiyoriy**, `required=false`) | `ApiResponse<AttendanceUnlockResponseDto>`, "Request approved" | yo'q | Faqat PENDING holatdagi so'rovni tasdiqlash mumkin, aks holda 400. `penaltyAmount>0` bo'lsa o'qituvchiga `BonusPenalty(PENALTY)` yaratiladi (`:101-132`). |
| PATCH | `/api/attendance/unlock-requests/{id}/reject` | `rejectRequest` (`:69-73`) | SA, A | path `id`; body yo'q | `ApiResponse<AttendanceUnlockResponseDto>`, "Request rejected" | yo'q | Faqat PENDING holatdagi so'rovni rad etish mumkin (`:135-151`). |
| GET | `/api/attendance/unlock-requests/count` | `getPendingCount` (`:75-79`) | SA, A | — | `ApiResponse<Long>`, `data` = PENDING soni | yo'q | Qaytadigan qiymat raqam, ob'ekt emas. `/api/notices/unread-count` bilan solishtiring. |

**DTO**

`AttendanceUnlockCreateDto` (`dto/request/AttendanceUnlockCreateDto.java:8-16`):
- `groupId: Long` — `@NotNull`
- `attendanceDate: LocalDate` — `@NotNull`
- `note: String` — javobda `teacherNote` nomi bilan qaytadi

`AttendanceUnlockApproveDto` (`dto/request/AttendanceUnlockApproveDto.java:7-10`):
- `penaltyAmount: BigDecimal`
- `penaltyReason: String`
- Validatsiya yo'q.

`AttendanceUnlockResponseDto` (`dto/response/AttendanceUnlockResponseDto.java:15-28`):
- `{id: Long, teacherId: Long, teacherName: String, groupId: Long, groupName: String, attendanceDate: LocalDate, status: UnlockRequestStatus, teacherNote: String, reviewedById: Long, reviewedByName: String, reviewedAt: LocalDateTime, createdAt: LocalDateTime}`
- `UnlockRequestStatus` = PENDING | APPROVED | REJECTED (`entity/enums/UnlockRequestStatus.java:3-7`).
- Javobda `penaltyAmount` yo'q, ya'ni jarima bu DTO orqali ko'rinmaydi.

#### Davomat qulfi va ochish oqimi (endpointlar darajasida)

1. **Qulf qoidasi.** Qoida `POST /api/attendance/mark` ichida ishlaydi (`service/AttendanceService.java:56-80`).
   - Avval guruh topiladi. TEACHER bo'lsa `assertOwnsGroup` tekshiriladi, ya'ni **TEACHER faqat o'z guruhiga davomat yoza oladi**, boshqa guruh uchun 403 "Bu guruh sizga tegishli emas" (`TeacherAccessService.java:82-92`).
   - `assertGroupHasLessonOnDate`: shu hafta kunida guruhning `GroupScheduleDay` yoki `Timetable` yozuvi bo'lishi kerak, aks holda 400 "Bu kunda guruhda dars yo'q". Bu tekshiruv admin uchun ham ishlaydi (`:170-191`).
   - Qulf: `date < bugun` va foydalanuvchi admin (SA/A) bo'lmasa, `existsByTeacherIdAndGroupIdAndAttendanceDateAndStatus(..., APPROVED)` talab qilinadi. U bo'lmasa `ForbiddenException` → 403 "Bu kun uchun ruxsat kerak. Admindan so'rang." (`:70-80`).
   - Bugungi kun hech qanday ruxsatsiz ochiq. Admin (SA/A) har qanday o'tgan kunni ruxsatsiz yoza oladi.
   - Kelajakdagi sanalar **bloklanmagan**: dars kuni bo'lsa, TEACHER ertangi davomatni ham yoza oladi (`:70` faqat `isBefore(today)` ni tekshiradi).
   - Har bir element bo'yicha: status ABSENT, EXCUSED yoki LATE bo'lsa `notes` yoki `excuseReason` majburiy, aks holda 400 "Sabab kiritilishi shart" (`:84-92`). `status=ABSENT` va `excused=true` kelsa status EXCUSED ga aylantiriladi (`:116-124`).
   - Qo'shimcha ta'sirlar:
     - PER_LESSON balans: LESSON_CHARGE yoki LESSON_REFUND yoziladi (`:332-367`).
     - `studentPaymentLifecycleService` chaqiriladi.
     - ABSENT bo'lsa ota-onaga Telegram xabari yuboriladi (`:139-164`).
     - Audit yozuvi qoldiriladi (`:53-55`).
2. **So'rov.** TEACHER `POST /unlock-requests` `{groupId, attendanceDate, note}` yuboradi va status PENDING bo'ladi.
3. **Ko'rish.**
   - Admin `GET /unlock-requests?status=PENDING` va `GET /unlock-requests/count` (badge) dan foydalanadi.
   - TEACHER `GET /unlock-requests/my?groupId=&date=` orqali o'z so'rovining statusini tekshiradi. Kontroller izohida frontend aynan shu guruh va kunni so'rashi kerakligi aytilgan (`AttendanceUnlockRequestController.java:46-51`).
4. **Qaror.**
   - Admin `PATCH /{id}/approve` qiladi (ixtiyoriy `{penaltyAmount, penaltyReason}`): status APPROVED, `reviewedBy/At` yoziladi, ixtiyoriy jarima o'qituvchiga qo'shiladi.
   - Yoki admin `PATCH /{id}/reject` qiladi: status REJECTED.
   - Ikkala holatda ham so'rov PENDING bo'lmasa → 400.
5. **Foydalanish.** APPROVED bo'lgach TEACHER o'sha (guruh, sana) uchun `POST /api/attendance/mark` ni qayta chaqiradi.
   - Ruxsat **iste'mol qilinmaydi va muddati tugamaydi**: APPROVED holati abadiy qoladi va o'sha kunni istalgancha qayta tahrirlash mumkin (qarang: Muammolar).
6. **Holatlar diagrammasi:** `PENDING → APPROVED` yoki `PENDING → REJECTED`. Oxirgi holatdan qaytish yo'q; REJECTED dan keyin yangi so'rov yaratish mumkin.

---

### Uy vazifalari — `controller/HomeworkController.java`

- Base path: `/api/homework` (**birlik shaklida**, `HomeworkController.java:16`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig: `/api/homework/**` → SA, A, T (`SecurityConfig.java:167-168`). Bu qoida `:196` DELETE qoidasidan oldin turadi, lekin `@PreAuthorize` DELETE'ni baribir SA/A bilan cheklaydi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/homework` | `getAllHomeworks` (`:22-28`) | SA, A, T | query `page=0`, `size=20` | `ApiResponse<PageResponse<HomeworkResponse>>` | PageResponse, `createdAt DESC`, faqat faollar | TEACHER faqat o'zinikini ko'radi (`service/HomeworkService.java:33-43`). |
| GET | `/api/homework/group/{groupId}` | `getHomeworkByGroup` (`:30-37`) | SA, A, T | path `groupId`; query `page=0`, `size=`**`50`** | `ApiResponse<PageResponse<HomeworkResponse>>` | PageResponse | `assertOwnsGroup`. |
| GET | `/api/homework/{id}` | `getHomeworkById` (`:39-43`) | SA, A, T | path `id` | `ApiResponse<HomeworkResponse>` | yo'q | TEACHER uchun: vazifa uniki yoki uning guruhiga tegishli bo'lishi kerak (`:138-149`). |
| POST | `/api/homework` | `createHomework` (`:45-50`) | SA, A, T | body `HomeworkRequest` (@Valid) | **201** `ApiResponse<HomeworkResponse>` | yo'q | TEACHER bo'lsa `teacher` majburan joriy o'qituvchiga o'rnatiladi. `assignedDate` bo'sh bo'lsa bugungi sana (`:60-72`). |
| PUT | `/api/homework/{id}` | `updateHomework` (`:52-57`) | SA, A, T | path `id`; body `HomeworkRequest` (@Valid) | `ApiResponse<HomeworkResponse>` | yo'q | TEACHER `teacherId` orqali vazifani boshqa o'qituvchiga o'tkazishi mumkin (`:166-168`). |
| DELETE | `/api/homework/{id}` | `deleteHomework` (`:59-64`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft: `isActive=false`. |
| GET | `/api/homework/{id}/submissions` | `getSubmissions` (`:66-70`) | SA, A, T | path `id` | `ApiResponse<List<HomeworkSubmissionResponse>>` | yo'q | Kirish huquqi tekshiriladi. |
| POST | `/api/homework/{id}/submissions` | `addSubmission` (`:72-78`) | SA, A, T (`@PreAuthorize("isAuthenticated()")`, lekin URL qoidasi `:167` cheklaydi) | path `id`; body `HomeworkSubmissionRequest` (@Valid) | **201** `ApiResponse<HomeworkSubmissionResponse>` | yo'q | Egalik **tekshirilmaydi** (`:100-121`). Takroriy topshiriq → 409. `status` default "SUBMITTED". |
| PUT | `/api/homework/submissions/{submissionId}` | `updateSubmission` (`:80-86`) | SA, A, T | path `submissionId`; body `HomeworkSubmissionRequest` (@Valid; `studentId` majburiy, lekin ishlatilmaydi) | `ApiResponse<HomeworkSubmissionResponse>` | yo'q | Egalik **tekshirilmaydi** (`:123-131`). Faqat `marksObtained`, `remarks` va `status` yangilanadi. |

**DTO**

`HomeworkRequest` (`dto/request/HomeworkRequest.java:11-23`):
- `title: String` — `@NotBlank`
- `description: String`
- `subjectId: Long`
- `classId: Long`
- `groupId: Long`
- `teacherId: Long`
- `assignedDate: LocalDate`
- `dueDate: LocalDate` — `@NotNull`
- `marks: BigDecimal`

`HomeworkSubmissionRequest` (`dto/request/HomeworkSubmissionRequest.java:10-18`):
- `studentId: Long` — `@NotNull`
- `submittedAt: LocalDateTime`
- `fileUrl: String`
- `remarks: String`
- `marksObtained: BigDecimal`
- `status: String` — erkin satr

`HomeworkResponse` (`dto/response/HomeworkResponse.java:11-29`):
- `{id: Long, uuid: UUID, title: String, description: String, subjectId: Long, subjectName: String, classId: Long, className: String, groupId: Long, groupName: String, teacherId: Long, teacherName: String, assignedDate: LocalDate, dueDate: LocalDate, marks: BigDecimal, isActive: Boolean, createdAt: LocalDateTime}`

`HomeworkSubmissionResponse` (`dto/response/HomeworkSubmissionResponse.java:9-21`):
- `{id: Long, homeworkId: Long, homeworkTitle: String, studentId: Long, studentName: String, submittedAt: LocalDateTime, fileUrl: String, remarks: String, marksObtained: BigDecimal, status: String, createdAt: LocalDateTime}`

---

### Imtihonlar — `controller/ExamController.java`

- Base path: `/api/exams` (`ExamController.java:17`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig qoidalari:
  - GET `/api/exams`, `/api/exams/{id}`, `/api/exams/{id}/eligible-students` → SA, A, ACC, T; boshqa GET (`/results` va h.k.) `/api/exams/**` → SA, A, T (2026-10-02).
  - POST `/api/exams/**` → SA, A, T (`:169-170`).
  - PUT `/api/exams/**` → SA, A, T (`:171-172`).
  - DELETE → `:196`.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/exams` | `getAllExams` (`:23-29`) | SA, A, ACC, T | query `groupId`, `from`, `to`, `status` (ACTIVE/UPCOMING/PAST/INACTIVE), `page=0`, `size=20` | `ApiResponse<PageResponse<ExamResponse>>` | PageResponse, `createdAt DESC`, faqat faollar | TEACHER uchun filtrlanadi (`service/ExamService.java:49-63`). |
| POST | `/api/exams/{id}/register-student` | `registerStudent` (`:31-39`) | SA, A, T | path `id`; **query** `studentId: Long` (majburiy) | **201** `ApiResponse<ExamRegistrationResponse>`, "Ro'yxatdan o'tdi" | yo'q | Egalik tekshirilmaydi. Takroriy ro'yxat → 409 (`ExamService.java:293-300`). |
| GET | `/api/exams/{id}/eligible-students` | `getEligibleStudents` (`:41-45`) | SA, A, ACC, T | path `id` | `ApiResponse<List<StudentResponse>>` | yo'q | Tizimdagi **barcha** o'quvchilar ichidan tanlanadi: `present ≥ 8` va faol guruhda `paymentStatus="PAID"` (`ExamService.java:272-290, :32`). Teacher scope yo'q. |
| POST | `/api/exams/{id}/calculate-payment` | `calculatePayment` (`:47-54`) | SA, A, T (`isAuthenticated()`, lekin URL `:169` cheklaydi) | path `id`; **query** `studentId: Long` | `ApiResponse<Map<String,Object>>` | yo'q | Faqat preview, yozuv qilinmaydi. Map kalitlari quyida. |
| GET | `/api/exams/{id}` | `getExamById` (`:56-60`) | SA, A, ACC, T | path `id` | `ApiResponse<ExamResponse>` | yo'q | `assertExamAccess` (`ExamService.java:396-407`). |
| POST | `/api/exams` | `createExam` (`:62-67`) | SA, A, T | body `ExamRequest` (@Valid) | **201** `ApiResponse<ExamResponse>` | yo'q | `groupId` berilgan bo'lsa guruh o'quvchilari avtomatik ro'yxatga olinadi (`ExamService.java:73-87`). |
| PUT | `/api/exams/{id}` | `updateExam` (`:69-74`) | SA, A, T | path `id`; body `ExamRequest` (@Valid) | `ApiResponse<ExamResponse>` | yo'q | |
| DELETE | `/api/exams/{id}` | `deleteExam` (`:76-81`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Soft: `isActive=false`. |
| GET | `/api/exams/{id}/results` | `getResultsByExam` (`:83-87`) | SA, A, T | path `id` | `ApiResponse<List<ExamResultResponse>>` | yo'q | Har bir ro'yxatdagi o'quvchi uchun natija qaytadi; natijasi yo'q o'quvchi uchun "bo'sh" yozuv qaytadi (`ExamService.java:109-136`). |
| POST | `/api/exams/{id}/results` | `addResult` (`:89-95`) | SA, A, T | path `id`; body `ExamResultRequest` (@Valid, lekin DTO'da annotatsiya yo'q) | **201** `ApiResponse<ExamResultResponse>` | yo'q | `studentId` majburiy (servisda tekshiriladi, → 400). Takror → 409. `isPassed` serverda hisoblanadi (`:146-170`). |
| PUT | `/api/exams/{examId}/results/{resultId}` | `updateResult` (`:97-105`) | SA, A, T | path `examId`, `resultId`; body `ExamResultRequest` (**@Valid yo'q**) | `ApiResponse<ExamResultResponse>` | yo'q | `editNote` majburiy (→ 400). Natija shu examga tegishli bo'lmasa → 400. `editNote` "eski → yangi, sabab: …" formatida saqlanadi (`:177-211`). |
| PUT | `/api/exams/results/{resultId}` | `updateResultLegacy` (`:107-113`) | SA, A, T | path `resultId`; body `ExamResultRequest` | `ApiResponse<ExamResultResponse>` | yo'q | **@deprecated** (javadoc, `:107`). `@Deprecated` annotatsiyasi qo'yilmagan. |
| GET | `/api/exams/students/{studentId}/results` | `getResultsByStudent` (`:115-119`) | SA, A, T | path `studentId` | `ApiResponse<List<ExamResultResponse>>` | yo'q | `assertOwnsStudent`. |

`calculate-payment` `data` kalitlari (`ExamService.java:221-269`, LinkedHashMap):
- Doim bor: `examDate: LocalDate`, `examName: String`.
- To'lov tarixi va imtihon sanasi bo'lsa: `lastPaidUntil: LocalDate`.
- Qarzdorlik bo'lsa: `unpaidDays: long`, `monthlyPrice: BigDecimal`, `dailyRate: double`, `amountDue: BigDecimal`, `message: String`.
- Qarzdorlik bo'lmasa: `amountDue: 0`, `message: "To'lov kerak emas"`.
- To'lov tarixi yo'q bo'lsa: faqat `message: "To'lov tarixi topilmadi"`.

**DTO**

`ExamRequest` (`dto/request/ExamRequest.java:11-26`):
- `examName: String` — `@NotBlank`
- `examType: String` — erkin satr
- `classId: Long`
- `groupId: Long`
- `subjectId: Long`
- `examDate: LocalDate`
- `startTime: LocalTime`
- `endTime: LocalTime`
- `totalMarks: BigDecimal`
- `passMarks: BigDecimal`
- `academicYear: String`

`ExamResultRequest` (`dto/request/ExamResultRequest.java:8-45`):
- `studentId: Long` — POST'da majburiy (servisda tekshiriladi)
- `marksObtained: BigDecimal` — eski nom
- `score: BigDecimal` — yangi alias, ustun turadi (`resolveScore`, :32-37)
- `grade: String`
- `remarks: String` — eski nom
- `notes: String` — yangi alias, ustun turadi (`resolveNotes`, :39-44)
- `editNote: String` — PUT'da majburiy
- `isPassed: Boolean` — deprecated, e'tiborsiz qoldiriladi

`ExamResponse` (`dto/response/ExamResponse.java:12-31`):
- `{id: Long, uuid: UUID, examName: String, examType: String, classId: Long, className: String, groupId: Long, groupName: String, subjectId: Long, subjectName: String, examDate: LocalDate, startTime: LocalTime, endTime: LocalTime, totalMarks: BigDecimal, passMarks: BigDecimal, academicYear: String, isActive: Boolean, createdAt: LocalDateTime}`

`ExamRegistrationResponse` (`dto/response/ExamRegistrationResponse.java:12-23`):
- `{id: Long, examId: Long, studentId: Long, studentName: String, paymentStatus: String ("PAID" | "PENDING"), amountDue: BigDecimal, amountPaid: BigDecimal, registrationDate: LocalDate, status: String ("REGISTERED"), notes: String}`

`ExamResultResponse` (`dto/response/ExamResultResponse.java:10-40`):
- `{id: Long, examId: Long, examName: String, studentId: Long, studentName: String, marksObtained: BigDecimal, totalMarks: BigDecimal, passMarks: BigDecimal, grade: String, remarks: String, isPassed: Boolean, editNote: String, editedAt: LocalDateTime, editedBy: String, createdAt: LocalDateTime}`
- Jackson aliaslari (`@JsonProperty` getterlar): `score` (= marksObtained, :18-21), `notes` (= remarks, :26-29), `passed` (= isPassed, :32-35).
- JSON'da ikkala nom ham keladi: `marksObtained` va `score`, `remarks` va `notes`, `isPassed` va `passed`.

---

### E'lonlar — `controller/NoticeController.java`

- Base path: `/api/notices` (`NoticeController.java:18`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig qoidalari:
  - GET `/api/notices/**` → AUTH (`SecurityConfig.java:112`).
  - POST `/api/notices/read-all` va `/api/notices/*/read` → AUTH (`:183-184`).
  - Boshqa POST → SA, A (`:185-186`).
  - PUT → SA, A (`:187-188`).
  - DELETE → `:196`.
- `{id}` naqshi regex bilan cheklangan: `{id:\d+}`.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/notices` | `getAllNotices` | STAFF | query `page=0`, `size=20` (1..100) | `ApiResponse<PageResponse<NoticeResponse>>` | PageResponse | SA/A — hamma e'lonlar (`createdAt DESC`); boshqa xodim — faqat o'z roliga ko'rinadigan faol e'lonlar (N-01, N-02). |
| GET | `/api/notices/active` | `getActive` | STAFF | query `limit` (1..50, default 50) | `ApiResponse<List<NoticeResponse>>` | yo'q | Bell lentasi — faol va **joriy rolga** ko'rinadigan (N-01; SA/A ham o'z roli bo'yicha). |
| GET | `/api/notices/latest` | `getLatest` | STAFF | query `limit` (default 5) | `ApiResponse<List<NoticeResponse>>` | yo'q | `/active` bilan bir xil. |
| GET | `/api/notices/unread-count` | `getUnreadCount` | STAFF | — | `ApiResponse<{count}>` | yo'q | Joriy rolga ko'rinadigan o'qilmaganlar (N-01). |
| POST | `/api/notices/read-all` | `markAllRead` | STAFF | — | `ApiResponse<Void>` | yo'q | Faqat o'ziga ko'rinadigan faol e'lonlar. |
| POST | `/api/notices/{id}/read` | `markRead` | STAFF | path `id` | `ApiResponse<Void>` | yo'q | Ko'rinmaydigan e'lon → 404. |
| GET | `/api/notices/{id}` | `getNoticeById` | STAFF | path `id` | `ApiResponse<NoticeResponse>` | yo'q | SA/A — istalgan; boshqalar — faqat ko'rinadigan faol e'lon, aks holda 404. |
| POST | `/api/notices` | `createNotice` | SA, A | body `NoticeRequest` (@Valid) | **201** `ApiResponse<NoticeResponse>` | yo'q | Auditoriya: `targetRoles` (`[]` — hamma) yoki eski `targetRole` / `publishedTo` (ALL, TEACHERS, STUDENTS, PARENTS); noma'lum → 400 `notice.audience.invalid`. |
| PUT | `/api/notices/{id}` | `updateNotice` | SA, A | path `id`; body `NoticeRequest` (@Valid) | `ApiResponse<NoticeResponse>` | yo'q | Auditoriya maydonlari (`targetRoles`/`targetRole`/`publishedTo`) yuborilmasa — **o'zgarmaydi** (avval `targetRole` NULL bo'lardi). `expiresAt` hali ham har doim qayta yoziladi. |
| DELETE | `/api/notices/{id}` | `deleteNotice` (`:89-95`) | SA, A | path `id` | `ApiResponse<Void>`, message i18n `notice.deleted` | yo'q | **Hard delete**, `notice_reads` ham o'chiriladi (`NoticeService.java:140-146`). |

**DTO**

`NoticeRequest` (`dto/request/NoticeRequest.java:10-28`):
- `title: String` — `@NotBlank`
- `content: String` — `@NotBlank`
- `noticeDate: LocalDate`
- `targetRoles: UserRole[]` — auditoriya (N-01, 2026-10-02); `[]` — hamma; berilmasa eski maydonlar o'qiladi
- `publishedTo: String` — **deprecated**: ALL | TEACHERS | STUDENTS | PARENTS
- `noticeType: String`
- `targetRole: String` — **deprecated** (bitta rol)
- `isActive: Boolean`
- `isPublished: Boolean`
- `publishedAt: LocalDateTime`
- `expiresAt: LocalDateTime` — ustun turadi
- `expiryDate: LocalDate` — `expiresAt` bo'lmasa kun oxiri (23:59:59) ga aylantiriladi
- `createdById: Long`

`NoticeResponse` (`dto/response/NoticeResponse.java:13-32`):
- **2026-10-02:** + `targetRoles: string[]` (effektiv auditoriya; eski yozuvlarda `publishedTo`/`targetRole` dan hisoblanadi), `audienceAll: boolean`. Yangi yozuvlarda `publishedTo` = `ALL` yoki `ROLES`, `targetRole` = null.
- `{id: Long, uuid: UUID, title: String, content: String, noticeDate: LocalDate, publishedTo: String, noticeType: String, targetRole: String, isActive: Boolean, isPublished: Boolean, publishedAt: LocalDateTime, expiresAt: LocalDateTime, expiryDate: LocalDate, isExpired: Boolean, isRead: Boolean, createdByName: String, createdAt: LocalDateTime}`
- `createdByName` aslida username qaytaradi, to'liq ism emas (`NoticeService.java:229`).

---

### Ta'tillar (Leave) — `controller/LeaveController.java`

- Base path: `/api/leaves` (`LeaveController.java:16`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig'da `/api/leaves` uchun qoida **yo'q**:
  - GET/POST/PATCH → `anyRequest().authenticated()` (`SecurityConfig.java:199`).
  - DELETE → `:196`.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/leaves` | `getAllLeaves` (`:22-29`) | SA, A | query `page=0`, `size=20`, `status: String` (ixtiyoriy; aniq satr bo'yicha taqqoslanadi) | `ApiResponse<PageResponse<LeaveResponse>>` | PageResponse, `createdAt DESC` | |
| GET | `/api/leaves/teacher/{teacherId}` | `getLeavesByTeacher` (`:31-38`) | SA, A | path `teacherId`; query `page=0`, `size=`**`50`** | `ApiResponse<PageResponse<LeaveResponse>>` | PageResponse | Teacher'ning `user` i orqali qidiriladi. `user` bo'lmasa bo'sh sahifa qaytadi (`service/LeaveService.java:41-52`). |
| GET | `/api/leaves/pending` | `getPendingLeaves` (`:40-44`) | SA, A | — | `ApiResponse<List<LeaveResponse>>` | yo'q | |
| GET | `/api/leaves/{id}` | `getLeaveById` (`:46-49`) | **AUTH (har kim)** | path `id` | `ApiResponse<LeaveResponse>` | yo'q | `@PreAuthorize` va egalik tekshiruvi yo'q. |
| GET | `/api/leaves/{id}/deduction-preview` | `deductionPreview` | SA, A | path `id` | `ApiResponse<List<LeaveDeductionMonth>>` = `[{month, year, workDays, unpaidDays, fixedSalary, amount}]` | yo'q | 2026-10-02. Ta'til haqsiz deb hisoblanadi (holatidan qat'i nazar); formula `SalaryCalculationService.leaveDeductionAmount` (payroll bilan bitta). |
| GET | `/api/leaves/user/{userId}` | `getLeavesByUser` (`:51-57`) | **AUTH (har kim)** | path `userId`; query `page=0`, `size=20` | `ApiResponse<PageResponse<LeaveResponse>>` | PageResponse | Ixtiyoriy `userId` ni so'rash mumkin. |
| POST | `/api/leaves` | `submitLeave` (`:59-63`) | **AUTH (har kim)** | body `LeaveSubmitRequest` (@Valid) | **201** `ApiResponse<LeaveResponse>` | yo'q | `teacherId` amalda **majburiy** (`teacherRepository.findById(request.getTeacherId())`, `LeaveService.java:66-67`). `requester` ni so'rovdan olish mumkin, ya'ni boshqa foydalanuvchi nomidan ham ariza berish mumkin. Status "PENDING". |
| PATCH | `/api/leaves/{id}/status` | `updateStatus` (`:65-71`) | SA, A | path `id`; body `Map<String,Object>`: `{status: String (majburiy), reason?: String, approvedById?: Long}` | `ApiResponse<LeaveResponse>` | yo'q | `status` validatsiyasiz saqlanadi. `status` bo'lmasa NPE → 500. REJECTED bo'lsa `reason` matnga qo'shiladi. Tasdiqlovchi joriy foydalanuvchi emas, `approvedById` dan olinadi (`LeaveService.java:111-129`). |
| DELETE | `/api/leaves/{id}` | `deleteLeave` (`:73-78`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Hard delete. |

**DTO**

`LeaveSubmitRequest` (`dto/request/LeaveSubmitRequest.java:10-27`):
- `requesterId: Long`
- `teacherId: Long` — amalda majburiy
- `leaveType: String` — `@NotBlank`; frontend qiymatlari: sick/casual/medical/maternity/other (TAXMIN)
- `fromDate: LocalDate` — `@NotNull`
- `toDate: LocalDate` — `@NotNull`; `from ≤ to` tekshirilmaydi
- `reason: String`

`LeaveResponse` (`dto/response/LeaveResponse.java:10-25`):
- `{id: Long, uuid: UUID, requesterId: Long, requesterName: String (username), teacherName: String, leaveType: String, fromDate: LocalDate, toDate: LocalDate, reason: String, status: String (PENDING | APPROVED | REJECTED — enum emas), approvedById: Long, approvedByName: String (username), approvedAt: LocalDateTime, createdAt: LocalDateTime}`

---

### Ko'chirishlar (Promotion) — `controller/PromotionController.java`

- Base path: `/api/promotions` (`PromotionController.java:18`). Class-level `@PreAuthorize` yo'q.
- SecurityConfig: `/api/promotions/**` → SA, A (`SecurityConfig.java:147-148`). Bu barcha metodlarni, shu jumladan annotatsiyasiz GET'larni ham qamraydi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/promotions` | `getAllPromotions` (`:25-30`) | SA, A (URL orqali) | query `page=0`, `size=20` | `ApiResponse<PageResponse<PromotionResponse>>` | PageResponse | `@PreAuthorize` yo'q |
| GET | `/api/promotions/{id}` | `getPromotionById` (`:32-35`) | SA, A | path `id` | `ApiResponse<PromotionResponse>` | yo'q | |
| GET | `/api/promotions/student/{studentId}` | `getByStudent` (`:37-40`) | SA, A | path `studentId` | `ApiResponse<List<PromotionResponse>>` | yo'q | |
| POST | `/api/promotions` | `createPromotion` (`:42-47`) | SA, A | body `PromotionRequest` (@Valid) | **201** `ApiResponse<PromotionResponse>`, "Student promoted" | yo'q | Class/section asosidagi eski model. |
| POST | `/api/promotions/bulk-promote` | `bulkPromote` (`:49-60`) | SA, A | body `BulkPromoteRequest` (@Valid) | `ApiResponse<Map<String,Object>>`: `{count: int, message: String}` (`service/PromotionService.java:113-114, 162-163`) | yo'q | Manba guruhning barcha faol a'zolari yopiladi (exitReason TRANSFERRED) va maqsad guruhda yangi StudentGroup yaratiladi (`joinDate = targetYear-targetMonth-01`, `paymentStatus` PENDING). **Har qanday xato 500 + `ApiResponse.error("Bulk promotion failed: "+msg)`** ga aylanadi, 404/400 ham (`PromotionController.java:52-59`). |
| DELETE | `/api/promotions/{id}` | `deletePromotion` (`:62-67`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | |

**DTO**

`PromotionRequest` (`dto/request/PromotionRequest.java:9-21`):
- `studentId: Long` — `@NotNull`
- `fromClassId: Long`
- `toClassId: Long`
- `fromSectionId: Long`
- `toSectionId: Long`
- `fromAcademicYear: String`
- `toAcademicYear: String`
- `promotionDate: LocalDate`
- `promotedById: Long`
- `remarks: String`

`BulkPromoteRequest` (`dto/request/BulkPromoteRequest.java:9-29`):
- `sourceGroupId: Long` — `@NotNull`
- `targetGroupId: Long` — `@NotNull`
- `sourceMonth: int` — `@Min(1) @Max(12)`
- `sourceYear: int` — validatsiya yo'q, default 0
- `targetMonth: int` — `@Min(1) @Max(12)`
- `targetYear: int` — validatsiya yo'q; 0 bo'lsa `LocalDate.of(0, …)` hosil bo'ladi
- `remarks: String`

`PromotionResponse` (`dto/response/PromotionResponse.java:9-27`):
- `{id: Long, studentId: Long, studentName: String, fromClassId: Long, fromClassName: String, toClassId: Long, toClassName: String, fromSectionId: Long, fromSectionName: String, toSectionId: Long, toSectionName: String, fromAcademicYear: String, toAcademicYear: String, promotionDate: LocalDate, promotedByName: String, remarks: String, createdAt: LocalDateTime}`
- `sourceMonth`/`targetMonth` va guruh ma'lumotlari bu javobga kirmaydi.

---

### Shartnomalar — `controller/ContractController.java`

- Base path: `/api` (`ContractController.java:23`). Ichida ikkita resurs bor: `/contract-templates` va `/contracts`.
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")` (`:25`).
- SecurityConfig'da alohida qoida yo'q: `:199` (authenticated), DELETE → `:196`. Effektiv rollar hamma joyda SA, A.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/contract-templates` | `getAllTemplates` (`:30-33`) | SA, A | — | `ApiResponse<List<ContractTemplateDto>>` | yo'q | |
| GET | `/api/contract-templates/{id}` | `getTemplate` (`:35-38`) | SA, A | path `id` | `ApiResponse<ContractTemplateDto>` | yo'q | |
| POST | `/api/contract-templates` | `createTemplate` (`:40-45`) | SA, A | body `ContractTemplateCreateDto` (@Valid, lekin DTO'da annotatsiya **yo'q**) | **201** `ApiResponse<ContractTemplateDto>` | yo'q | `isDefault=true` bo'lsa boshqa shablonlarning default belgisi olib tashlanadi (`service/ContractService.java:58-65`). |
| PUT | `/api/contract-templates/{id}` | `updateTemplate` (`:47-53`) | SA, A | path `id`; body `ContractTemplateCreateDto` | `ApiResponse<ContractTemplateDto>` | yo'q | |
| DELETE | `/api/contract-templates/{id}` | `deleteTemplate` (`:55-59`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Hard delete. |
| GET | `/api/contracts` | `getAllContracts` (`:61-71`) | SA, A | query `studentId: Long?`, `status: String?` (DRAFT/SIGNED/ACCEPTED; noto'g'ri qiymat **jimgina e'tiborsiz qoldiriladi**, `ContractService.java:306-315`), `q: String?` (ism/telefon/raqam, `%`/`_` oddiy belgi), `from`/`to: LocalDate?` (shartnoma sanasi), `page=0`, `size=20` | `ApiResponse<PageResponse<ContractDto>>` | PageResponse; sort qat'iy: `contractDate DESC, createdAt DESC` (`ContractController.java:67-68`) | |
| GET | `/api/contracts/student/{studentId}` | `getByStudent` (`:73-76`) | SA, A | path `studentId` | `ApiResponse<List<ContractDto>>` | yo'q | |
| GET | `/api/contracts/{id}` | `getContract` (`:78-81`) | SA, A | path `id` | `ApiResponse<ContractDto>` | yo'q | |
| POST | `/api/contracts/generate` | `generateContract` (`:83-88`) | SA, A | body `ContractCreateDto` | **201** `ApiResponse<ContractDto>` | yo'q | `studentId` null → 400. `templateId` null bo'lsa default shablon olinadi. Shablon `{{studentName}}`, `{{groupName}}`, `{{monthlyFee}}` kabi placeholderlar bilan to'ldiriladi. Status DRAFT (`ContractService.java:111-133, 183-217`). |
| PATCH | `/api/contracts/{id}/accept-offer` | `acceptOffer` (`:90-94`) | SA, A | path `id` | `ApiResponse<ContractDto>` | yo'q | Faqat `type=OFFER` uchun ishlaydi, aks holda 400. Status ACCEPTED ga o'tadi (`:136-145`). |
| PATCH | `/api/contracts/{id}/sign` | `markSigned` (`:96-100`) | SA, A | path `id` | `ApiResponse<ContractDto>` | yo'q | Status SIGNED ga o'tadi, holat tekshiruvi yo'q (`:148-152`). |
| DELETE | `/api/contracts/{id}` | `deleteContract` (`:102-106`) | SA, A | path `id` | `ApiResponse<Void>` | yo'q | Hard delete. |

**DTO**

`ContractTemplateCreateDto` (`dto/request/ContractTemplateCreateDto.java:7-12`):
- `title: String`
- `type: ContractType` — OFFLINE | OFFER (`entity/enums/ContractType.java:3`)
- `content: String`
- `isDefault: Boolean`
- Validatsiya yo'q.

`ContractCreateDto` (`dto/request/ContractCreateDto.java:6-10`):
- `studentId: Long` — servisda majburiy
- `templateId: Long` — ixtiyoriy

`ContractTemplateDto` (`dto/response/ContractTemplateDto.java:15-23`):
- `{id: Long, uuid: String, title: String, type: ContractType, content: String, isDefault: boolean (primitiv!), createdAt: LocalDateTime}`

`ContractDto` (`dto/response/ContractDto.java:17-32`):
- `{id: Long, uuid: String, contractNumber: String, studentId: Long, studentName: String, templateId: Long, templateTitle: String, type: ContractType, renderedContent: String, status: ContractStatus, offerAccepted: boolean, acceptedAt: LocalDateTime, contractDate: LocalDate, createdAt: LocalDateTime}`
- `ContractStatus` = DRAFT | SIGNED | ACCEPTED (`entity/enums/ContractStatus.java:3`).

---


## 3. CRM: lidlar, bosqichlar, import, Meta, vazifalar, dashboard, analitika, audit, admin-repair

### Lidlar — `controller/LeadController.java`

- Base path: `/api/leads` (`controller/LeadController.java:51`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','SALES_MANAGER')")` (`controller/LeadController.java:53`)
- SecurityConfig: `POST /api/leads/public` → `permitAll` (`config/SecurityConfig.java:86`); `/api/leads/**` → SUPER_ADMIN, ADMIN, SALES_MANAGER (`config/SecurityConfig.java:134-135`). DELETE uchun ham shu qoida birinchi mos keladi (`:196` gacha yetmaydi).
- Qamrov: SALES_MANAGER faqat o'ziga biriktirilgan lidlarni ko'radi/o'zgartiradi — `LeadAccessService` orqali servisda (`controller/LeadController.java:41-44`, `service/LeadService.java:210-214`).

| METHOD | path | Controller#metod (fayl:qator) | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/leads/public` | `createPublicLead` (`LeadController.java:61`) | ANONIM (permitAll: `SecurityConfig.java:86` + `@PreAuthorize("permitAll()")` `:62`) | body: `LeadRequest` (@Valid) | `ApiResponse<LeadResponse>`, **201**, message "Ariza qabul qilindi" | yo'q | Sayt formasi. status har doim `Lead.DEFAULT_STATUS` (NEW), format default "OFFLINE", source default "WEBSITE", ikkalasi `toUpperCase()` (`service/LeadService.java:112-130`). Rate-limit/captcha/dublikat tekshiruvi YO'Q — Muammolar ga qarang |
| POST | `/api/leads` | `createLead` (`:75`) | SA, ADMIN, SM | body: `LeadCreateRequest` (@Valid) | `ApiResponse<LeadResponse>`, **201**, "Lid yaratildi" | yo'q | Kanban "tez qo'shish". `status` berilsa faol bosqich kodi bo'lishi shart (`requireActiveCode`), aks holda NEW. `assignedUserId` berilmasa: SM o'ziga oladi, ADMIN/SA da null. SM boshqaga biriktira olmaydi → 403 (`service/LeadService.java:147-203`). Telefon dublikati tekshirilmaydi (`service/LeadService.java:138-140`) |
| GET | `/api/leads` | `getAll` (`:82`) | SA, ADMIN, SM | query: batafsil quyida "Lead filtrlari" | `ApiResponse<PageResponse<LeadResponse>>` | PageResponse; `page` int default 0; `size` int default 20 (1..100 ga qisiladi); sort YO'Q — qat'iy `createdAt DESC` (`service/LeadService.java:216-218`) | Kanban ustunlari uchun asosiy manba |
| GET | `/api/leads/export` | `exportLeads` (`:96`) | SA, ADMIN (`:97`) | query: `fromDate: String` (yyyy-MM-dd, ixt.), `toDate: String` (ixt.), `status: String` (ixt., vergul bilan ko'p), `operatorId: Long` (ixt.) | `byte[]` — `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`, `Content-Disposition: attachment; filename="lidlar_<yyyy-MM-dd>.xlsx"` (`:104-111`) | yo'q | ENVELOPE YO'Q. Filtr `buildLeadSpec` bilan bir xil, `search`/`unassigned` qo'llanmaydi (`service/LeadService.java:1090-1092`). Ustunlar: №, Ism, Telefon, Manba, Operator, Holat, Izohlar soni, Sana (`service/LeadService.java:1126`) |
| GET | `/api/leads/stats` | `getStats` (`:114`) | SA, ADMIN (`:115`) | — | `ApiResponse<LeadStatsResponse>` | yo'q | Butun baza bo'yicha |
| GET | `/api/leads/kanban-stats` | `getKanbanStats` (`:124`) | SA, ADMIN, SM | — | `ApiResponse<LeadKanbanStatsResponse>` | yo'q | Ustun sarlavhalari: har bosqich uchun count + totalAmount; SM uchun o'z lidlari (`service/LeadService.java:721-764`). Bo'sh bosqichlar ham `count=0` bilan qaytadi, tartib `lead_stages.sortOrder` |
| GET | `/api/leads/operators` | `getOperators` (`:129`) | SA, ADMIN (`:130`) | — | `ApiResponse<List<LeadOperatorResponse>>` | yo'q | Faol SA/ADMIN/SM foydalanuvchilar, ism bo'yicha tartib (`service/LeadService.java:594-603`). Operator filtri/biriktirish dropdowni uchun |
| GET | `/api/leads/{id}` | `getById` (`:135`) | SA, ADMIN, SM (SM faqat o'zinikini) | path: `id: Long` (`\d+`) | `ApiResponse<LeadResponse>` | yo'q | |
| PATCH | `/api/leads/{id}/assign` | `assignLead` (`:141`) | **SA, SH** (2026-10-11; URL qoidasi ham) | path `id`; body: `LeadAssignRequest` (@Valid YO'Q) | `ApiResponse<LeadResponse>`, "Operator biriktirildi" | yo'q | `userId: null` → biriktirishni olib tashlash. Faqat SA/ADMIN/SM rolli userga (`service/LeadService.java:300-314`) |
| PATCH | `/api/leads/{id}/status` | `updateStatus` (`:152`) | SA, ADMIN, SM | path `id`; body: `LeadStatusRequest` (@Valid) | `ApiResponse<LeadResponse>`, "Status yangilandi" | yo'q | Kanban drag&drop. Faol bosqich kodi shart. CONVERTED turdagi bosqichga qo'lda o'tkazish TAQIQLANGAN → 400 (faqat `/convert` orqali) (`service/LeadService.java:347-349`). Bosqich `requiresAmount` bo'lsa va lidda summa yo'q bo'lsa `amount` majburiy → 400 (`:362-365`). Manfiy summa → 400. `requiresAmount` bosqichda tizim izohi yoziladi |
| PATCH | `/api/leads/{id}/amount` | `updateAmount` (`:165`) | SA, ADMIN, SM | path `id`; body: `LeadAmountRequest` (@Valid) | `ApiResponse<LeadResponse>`, "Summa yangilandi" | yo'q | `amount: null` — olib tashlash, lekin `requiresAmount` bosqichda → 400 (`service/LeadService.java:417-419`). O'zgarmasa audit/izoh yozilmaydi |
| POST | `/api/leads/{id}/comments` | `addComment` (`:174`) | SA, ADMIN, SM | path `id`; body: `LeadCommentRequest` (@Valid) | `ApiResponse<LeadCommentResponse>`, **201**, "Izoh qo'shildi" | yo'q | ESKI izoh tizimi (`lead_comments`), tahrirlanmaydi. Yangisi — `/notes` |
| GET | `/api/leads/{id}/comments` | `getComments` (`:183`) | SA, ADMIN, SM | path `id`; query `page` int=0, `size` int=20 (1..100) | `ApiResponse<PageResponse<LeadCommentResponse>>` | PageResponse, `createdAt DESC` (`service/LeadService.java:490-492`) | |
| GET | `/api/leads/{id}/tasks` | `getTasks` (`:192`) | SA, ADMIN, SM | path `id` | `ApiResponse<List<TaskResponse>>` | yo'q | Ochiqlar yuqorida, keyin yopilganlar (`controller/LeadController.java:191`) |
| GET | `/api/leads/{id}/timeline` | `getTimeline` | SA, ADMIN, SH, SM | path `id`; query `before`, `limit` (1..200, 50) — **2026-12-07 dan kursorli** (`service/LeadFeedService.java`, yuqoridagi "Yangilanishlar 2026-12-07"); eski `page`/`size` — deprecated | `ApiResponse<LeadFeedResponse>` (`{items, nextBefore, hasMore, openTasks}`); eski rejimda `LeadTimelineResponse` | O'Z shakli — PageResponse EMAS | Xotirada birlashtiriladi va saralanadi |
| POST | `/api/leads/{leadId}/notes` | `addNote` (`:211`) | SA, ADMIN, SM | path `leadId: Long`; body `LeadNoteRequest` (@Valid) | `ApiResponse<LeadNoteResponse>`, **201**, "Izoh qo'shildi" | yo'q | Yangi izoh tizimi (`lead_notes`) |
| GET | `/api/leads/{leadId}/notes` | `getNotes` (`:219`) | SA, ADMIN, SM | path `leadId` | `ApiResponse<List<LeadNoteResponse>>` | yo'q (to'liq ro'yxat) | |
| PUT | `/api/leads/notes/{id}` | `updateNote` (`:226`) | SA, ADMIN, SM — faqat MUALLIF (admin ham boshqaning izohini tahrirlay olmaydi) (`service/LeadService.java:544-553`) | path `id` (izoh id); body `LeadNoteRequest` | `ApiResponse<LeadNoteResponse>`, "Izoh yangilandi" | yo'q | Matn `trim()` qilinadi |
| DELETE | `/api/leads/notes/{id}` | `deleteNote` (`:235`) | SA, ADMIN, SM — muallif yoki SA/ADMIN (`service/LeadService.java:557-564`) | path `id` | `ApiResponse<Void>` (data=null), 200, "Izoh o'chirildi" | yo'q | 204 EMAS, 200 |
| GET | `/api/leads/{id}/history` | `getHistory` (`:242`) | SA, ADMIN, SM | path `id` | `ApiResponse<List<LeadStatusHistoryResponse>>` | yo'q | Yangidan eskiga |
| POST | `/api/leads/{id}/convert` | `convertToStudent` (`:253`) | SA, ADMIN, SM | path `id`; body `LeadConvertRequest` (@Valid, MAJBURIY) | `ApiResponse<LeadConvertResponse>`, **201**, "O'quvchiga o'tkazildi" | yo'q | `studyFormat` qaysi CONVERTED bosqichga tushishini hal qiladi. Javobdagi `id` — yangi O'QUVCHI id si |

#### Lead filtrlari (`GET /api/leads`) — kanban uchun

Controller: `controller/LeadController.java:82-94`; mantiq: `service/LeadService.java:206-223`, `buildLeadSpec` `service/LeadService.java:864-910`.

| Parametr | Tur | Required | Default | Xatti-harakat |
|---|---|---|---|---|
| `page` | int | yo'q | 0 | `max(page,0)` |
| `size` | int | yo'q | 20 | `min(max(size,1),100)` — 100 dan katta so'rov jimgina 100 ga qisqaradi |
| `status` | String | yo'q | — | Bosqich kodi (`lead_stages.code`). Vergul bilan bir nechta: `status=NEW,CONTACTED` → `IN (...)`. Har biri `trim()` + `toUpperCase()`. Kod mavjudligi TEKSHIRILMAYDI (ataylab — o'chirilgan bosqichdagi eski lidlar uchun, `:871-872`); noma'lum kod → bo'sh natija, 400 emas |
| `search` | String | yo'q | — | `lower(fullName) LIKE %term%` YOKI `phone LIKE %term%` (telefon uchun registr o'zgartirilmaydi, trim qilinadi) (`:891-897`) |
| `assignedUserId` | Long | yo'q | — | `assignedUser.id = X`. **SALES_MANAGER uchun e'tiborsiz** — majburan o'z id si qo'yiladi (`:212-213`) |
| `unassigned` | Boolean | yo'q | — | Faqat `true` ta'sir qiladi: `assignedUser IS NULL`. SM uchun e'tiborsiz (`:214`). `assignedUserId` bilan birga berilsa ikkala shart AND → bo'sh natija |
| `fromDate` | String `yyyy-MM-dd` | yo'q | — | `createdAt >= fromDate 00:00`. Noto'g'ri format → 400 "Noto'g'ri fromDate formati (yyyy-MM-dd)" (`:912-918`) |
| `toDate` | String `yyyy-MM-dd` | yo'q | — | `createdAt < toDate+1 kun 00:00` (ya'ni kun INKLYUZIV) |

Kanban uchun xulosa:
- Alohida "board" endpointi YO'Q. Frontend bosqichlarni `GET /api/lead-stages` dan oladi, sarlavha sonlarini `GET /api/leads/kanban-stats` dan, har ustun kartalarini `GET /api/leads?status=<code>&size=..&page=..` bilan (ustun boshiga bitta so'rov, max 100 karta/sahifa).
- "Biriktirilmagan" ustuni — `GET /api/leads?unassigned=true` (faqat SA/ADMIN; `kanban-stats.unassigned` bosqichdan QAT'I NAZAR, ustunlar bilan kesishadi — `dto/response/LeadKanbanStatsResponse.java:17-19`).
- `source`, `format`, `course`, `taskState` (vazifa rangi), summa bo'yicha filtr YO'Q. Saralash o'zgartirib bo'lmaydi (faqat `createdAt DESC`).
- Kartadagi vazifa holati `LeadResponse.taskState` / `nextTaskDueAt` / `nextTaskTitle` — har so'rovda batch hisoblanadi (`dto/response/LeadResponse.java:44-51`).

#### DTO tafsilotlari (Lead)

**Request**

- `LeadRequest` (`dto/request/LeadRequest.java:8-26`) — faqat `/public`:
  - `fullName: String` — `@NotBlank(message="{lead.fullName.required}")` (`:11-12`)
  - `phone: String` — `@NotBlank`, `@JsonDeserialize(PhoneDeserializer)` (`:14-16`)
  - `parentPhone: String` — `@JsonDeserialize(PhoneDeserializer)` (`:18-19`)
  - `address: String`, `course: String`, `format: String` (erkin matn, UPPERCASE ga o'giriladi; default "OFFLINE"), `source: String` (erkin matn, UPPERCASE; default "WEBSITE"), `notes: String` (`:21-25`)
  - `@Size` cheklovlari YO'Q.
- `LeadCreateRequest` (`dto/request/LeadCreateRequest.java:17-44`) — `LeadRequest` ning barcha maydonlari (xuddi shu validatsiya, `:20-34`) + 
  - `status: String` — bosqich kodi, berilmasa NEW (`:37`)
  - `assignedUserId: Long` — berilmasa SM → o'zi, ADMIN/SA → null (`:43`)
- `LeadAssignRequest` (`dto/request/LeadAssignRequest.java:6-8`): `userId: Long` (null = olib tashlash, validatsiya yo'q)
- `LeadStatusRequest` (`dto/request/LeadStatusRequest.java:9-21`): `status: String` `@NotBlank(message="{leadStatus.status.required}")` (`:11-12`); `amount: BigDecimal` ixtiyoriy (`:20`)
- `LeadAmountRequest` (`dto/request/LeadAmountRequest.java:16-18`): `amount: BigDecimal` — ataylab `@NotNull` emas (null = olib tashlash)
- `LeadCommentRequest` (`dto/request/LeadCommentRequest.java:7-11`): `text: String` `@NotBlank(message="{leadComment.text.required}")`
- `LeadNoteRequest` (`dto/request/LeadNoteRequest.java:7-11`): `text: String` `@NotBlank(message="{leadNote.text.required}")`
- `LeadConvertRequest` (`dto/request/LeadConvertRequest.java:12-28`):
  - `studyFormat: StudyFormat` — `@NotNull(message="{leadConvert.studyFormat.required}")` (`:19-20`); enum `StudyFormat` = ONLINE, OFFLINE (`entity/enums/StudyFormat.java:12-15`)
  - `groupId: Long`, `paymentStartDate: LocalDate`, `monthlyFee: BigDecimal`, `paymentType: PaymentType` (enum MONTHLY, PER_LESSON — `entity/enums/PaymentType.java:3-6`), `lessonPrice: BigDecimal`, `isTrial: Boolean` (`:22-27`)

**Response**

- `LeadResponse` (`dto/response/LeadResponse.java:17-55`):
  `id: Long`, `uuid: UUID`, `fullName: String`, `phone: String`, `parentPhone: String`, `address: String`, `course: String`, `format: String`, `status: String` (bosqich kodi), `statusLabel: String` (joriy tildagi nom), `source: String`, `amount: BigDecimal` (null bo'lishi mumkin), `notes: String`, `converted: Boolean`, `studentId: Long`, `studentName: String`, `assignedUserId: Long`, `assignedUserName: String`, `assignedAt: LocalDateTime`, `commentsCount: long`, `lastCommentText: String`, `nextTaskDueAt: LocalDateTime`, `nextTaskTitle: String`, `taskState: LeadTaskState`, `createdAt: LocalDateTime`, `updatedAt: LocalDateTime`
  - enum `LeadTaskState` = NONE (kulrang), PLANNED (yashil), TODAY (sariq), OVERDUE (qizil) (`entity/enums/LeadTaskState.java:14-23`)
- `LeadStatsResponse` (`dto/response/LeadStatsResponse.java:15-27`):
  `total: long`, **`new: long`** (Java nomi `newCount`, `@JsonProperty("new")` `:18-19`), `converted: long`, `rejected: long`, `byStatus: Map<String, Long>` (bosqich kodi → son, sortOrder tartibida), `byOperator: List<LeadOperatorStatsResponse>`, `unassigned: long`
  - `LeadOperatorStatsResponse` (`dto/response/LeadOperatorStatsResponse.java:12-17`): `userId: Long`, `name: String`, `count: long`, `converted: long`
- `LeadKanbanStatsResponse` (`dto/response/LeadKanbanStatsResponse.java:25-28`): `columns: List<LeadKanbanColumnDto>`, `unassigned: LeadKanbanColumnDto`
  - `LeadKanbanColumnDto` (`dto/response/LeadKanbanColumnDto.java:24-31`): `status: String` (unassigned da null), `statusLabel: String` (unassigned da null), `count: long`, `totalAmount: BigDecimal` (hech qachon null emas, 0)
- `LeadOperatorResponse` (`dto/response/LeadOperatorResponse.java:12-15`): `id: Long`, `fullName: String`
- `LeadCommentResponse` (`dto/response/LeadCommentResponse.java:14-22`): `id: Long`, `leadId: Long`, `authorId: Long`, `authorFullName: String`, `text: String`, `statusAtComment: String`, `createdAt: LocalDateTime`
- `LeadNoteResponse` (`dto/response/LeadNoteResponse.java:15-24`): `id: Long`, `uuid: UUID`, `leadId: Long`, `text: String`, `createdById: Long`, `createdByName: String`, `createdAt: LocalDateTime`, `updatedAt: LocalDateTime`
- `LeadStatusHistoryResponse` (`dto/response/LeadStatusHistoryResponse.java:14-26`): `id: Long`, `fromStatus: String`, `fromStatusLabel: String`, `toStatus: String`, `toStatusLabel: String`, `changedById: Long`, `changedByName: String`, `changedAt: LocalDateTime`, `note: String`, `daysInPreviousStatus: Long` (birinchi yozuvda null)
- `LeadTimelineResponse` (`dto/response/LeadTimelineResponse.java:22-43`): `items: List<LeadTimelineItemDto>`, `page: PageInfo`, `openTasks: List<TaskResponse>` (OPEN vazifalar, muddat o'sish tartibida)
  - `PageInfo` (`:36-42`): `pageNumber: int`, `pageSize: int`, `totalElements: long`, `totalPages: int`, `last: boolean` (PageResponse bilan bir xil nomlar, lekin `content` yo'q)
  - `LeadTimelineItemDto` (`dto/response/LeadTimelineItemDto.java:24-81`), **`@JsonInclude(NON_NULL)`** (`:28`) — turga aloqasiz maydonlar javobda yo'q:
    `type: String` (TASK_COMPLETED | TASK_CREATED | STATUS_CHANGED | NOTE | ASSIGNEE_CHANGED | LEAD_CREATED — `service/LeadTimelineService.java:49-54`, enum emas), `at: LocalDateTime`, `actorId: Long` (ASSIGNEE_CHANGED da null), `actorName: String`, `title: String`, `text: String`, `taskType: TaskType`, `taskTypeLabel: String`, `dueAt: LocalDateTime`, `fromValue: String`, `toValue: String`, `daysInPrevious: Long`, `refId: Long`, `editable: Boolean` (faqat NOTE: true = `lead_notes`, PUT/DELETE mumkin; false = eski `lead_comments`)
- `LeadConvertResponse` (`dto/response/LeadConvertResponse.java:15-21`): `id: Long` (o'quvchi id), `admissionNumber: String`, `paymentStatus: PaymentStatus` (PAID, PENDING, OVERDUE, PARTIAL, CANCELLED, TRIAL, SUSPENDED, ARCHIVED, FROZEN — `entity/enums/PaymentStatus.java:7-17`), `nextPaymentDate: LocalDate`, `leadId: Long`
- `TaskResponse` — Vazifalar bo'limida.

---

### Lid bosqichlari (voronka) — `controller/LeadStageController.java`

- Base path: `/api/lead-stages` (`controller/LeadStageController.java:24`)
- Class-level `@PreAuthorize`: YO'Q (`:23-26`). Yozish metodlarida `hasAnyRole('SUPER_ADMIN','ADMIN')`.
- SecurityConfig: `/api/lead-stages/**` → `authenticated()` (`config/SecurityConfig.java:146`) — bu qoida `DELETE /api/**` (`:196`) dan OLDIN, ya'ni DELETE ni faqat `@PreAuthorize` cheklaydi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/lead-stages` | `getAll` (`LeadStageController.java:30`) | Har qanday autentifikatsiyadan o'tgan (shu jumladan TEACHER, ACCOUNTANT, STUDENT, PARENT) | — | `ApiResponse<List<LeadStageResponse>>` | yo'q | `sortOrder ASC, id ASC`, FAOL EMASLARI HAM qaytadi (`service/LeadStageService.java:72-73`) — frontend `isActive` bo'yicha filtrlashi kerak |
| POST | `/api/lead-stages` | `create` (`:35`) | SA, ADMIN (`:36`) | body `LeadStageRequest` (@Valid) | `ApiResponse<LeadStageResponse>`, **201**, "Bosqich yaratildi" | yo'q | `code` `nameUz` dan avtomatik; `kind` har doim OPEN; `isActive` default true (`service/LeadStageService.java:97`) |
| PUT | `/api/lead-stages/{id}` | `update` (`:44`) | SA, ADMIN (`:45`) | path `id: Long` (`\d+`); body `LeadStageRequest` | `ApiResponse<LeadStageResponse>`, "Bosqich yangilandi" | yo'q | `code`, `kind` o'zgarmaydi. To'liq PUT — nameUz/Ru/En/color har doim majburiy |
| DELETE | `/api/lead-stages/{id}` | `delete` (`:53`) | SA, ADMIN (`:54`) | path `id` | `ApiResponse<Void>`, 200, "Bosqich o'chirildi" | yo'q | CONVERTED/REJECTED (`kind.isFinal()`) → 400; bosqichda lid bo'lsa → 400 (`service/LeadStageService.java:149-156`). Hard delete |
| PATCH | `/api/lead-stages/reorder` | `reorder` (`:61`) | SA, ADMIN (`:62`) | body: `List<Long>` (JSON massiv, masalan `[3,1,2]`), validatsiyasiz | `ApiResponse<List<LeadStageResponse>>`, "Tartib yangilandi" | yo'q | Bo'sh ro'yxat → 400. Ro'yxatda yo'q bosqichlar tegilmaydi (`service/LeadStageService.java:164-186`); `sortOrder` 1 dan qayta yoziladi |

#### DTO tafsilotlari (LeadStage)

- `LeadStageRequest` (`dto/request/LeadStageRequest.java:19-44`):
  - `nameUz: String` `@NotBlank(message="{leadStage.nameUz.required}")` (`:21-22`)
  - `nameRu: String` `@NotBlank` (`:24-25`)
  - `nameEn: String` `@NotBlank` (`:27-28`)
  - `color: String` `@NotBlank` — ruxsat: `secondary | info | warning | success | danger` (`:30-32`; servisda tekshiriladi, boshqasi → 400 `service/LeadStageService.java:387-393`)
  - `requiresAmount: Boolean` — berilmasa mavjud qiymat (yaratishda false) (`:38`)
  - `sortOrder: Integer` — berilmasa oxiriga (`:41`)
  - `isActive: Boolean` (`:43`)
- `LeadStageResponse` (`dto/response/LeadStageResponse.java:16-34`): `id: Long`, `uuid: UUID`, `code: String`, `nameUz: String`, `nameRu: String`, `nameEn: String`, `color: String`, `sortOrder: Integer`, `kind: StageKind` (OPEN | CONVERTED | REJECTED — `entity/enums/StageKind.java:12-19`), `requiresAmount: Boolean`, `isActive: Boolean` (JSON: `isActive`), `deletable: boolean`, `createdAt: LocalDateTime`, `updatedAt: LocalDateTime`

---

### Lid importi (amoCRM) — `controller/LeadImportController.java`

- Base path: `/api/leads/import` (`controller/LeadImportController.java:27`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")` (`:29`)
- SecurityConfig: `/api/leads/**` → SA, ADMIN, SM (`config/SecurityConfig.java:134`) ∩ class-level → SA, ADMIN.
- Ikki bosqichli oqim: `preview` (fayl vaqtincha diskka saqlanadi, 1 soat TTL, `service/LeadImportService.java:104`) → `execute` (`importId` bilan). Kutayotgan importlar XOTIRADA (`:116-121`) — restart/ko'p instansiyada yo'qoladi.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/leads/import/preview` | `preview` (`LeadImportController.java:35`) | SA, ADMIN | **multipart/form-data**, maydon nomi **`file`** (`@RequestParam(name="file") MultipartFile` `:37`) | `ApiResponse<LeadImportPreviewResponse>`, "Fayl tahlil qilindi" | yo'q | Bazaga yozmaydi. Format: Excel (`WorkbookFactory` — .xlsx va .xls, `service/LeadImportService.java:389`); CSV QO'LLAB-QUVVATLANMAYDI. Birinchi varaq, 1-qator sarlavha; majburiy ustunlar: `Основной контакт`, `Этап сделки` (`:397-398`). Boshqa tanilgan ustunlar: `Рабочий телефон (контакт)`, `Мобильный телефон (контакт)`, `Ответственный`, `Дата создания` (dd.MM.yyyy HH:mm[:ss]), `Теги сделки`, `Online yoki Offline (контакт)`, 3 ta izoh ustuni, `Примечание 1..5` (`:74-99`). Bo'sh fayl → 400 |
| POST | `/api/leads/import/execute` | `execute` (`:42`) | SA, ADMIN | body JSON `LeadImportExecuteRequest` (@Valid) | `ApiResponse<LeadImportResult>`, "Import tugadi" | yo'q | Muddati o'tgan `importId` → 400 (`service/LeadImportService.java:190-193`). CONVERTED bosqichga xaritalash → 400 (`:665`). Har qator alohida tranzaksiyada |
| GET | `/api/leads/import/{importBatch}` | `countBatch` (`:50`) | SA, ADMIN | path `importBatch: String` | `ApiResponse<Map<String,Object>>` = `{importBatch: String, count: long}` (`:53-55`) | yo'q | O'chirishdan oldin ko'rsatish uchun |
| DELETE | `/api/leads/import/{importBatch}` | `deleteBatch` (`:62`) | **faqat SUPER_ADMIN** (`:63`) | path `importBatch: String`; query `confirm: Boolean` (majburiy mantiqan: `true` bo'lmasa 400 "Tasdiqlash kerak: ?confirm=true qo'shing" `:67-70`) | `ApiResponse<Map<String,Object>>` = `{importBatch: String, deleted: long}`, "Import partiyasi o'chirildi" | yo'q | Qaytarib bo'lmaydi. Topilmasa 400 (`service/LeadImportService.java:366-369`) |

Shablon yuklab olish endpointi lid importi uchun YO'Q (amoCRM eksport fayli kutiladi).

#### DTO tafsilotlari (LeadImport)

- `LeadImportExecuteRequest` (`dto/request/LeadImportExecuteRequest.java:10-35`):
  - `importId: String` `@NotBlank(message="{leadImport.importId.required}")` (`:12-13`)
  - `stageMapping: Map<String, String>` `@NotNull` — amoCRM bosqich nomi → `lead_stages.code`; qiymat null/yo'q → shu qatorlar import qilinmaydi (`:15-24`)
  - `operatorMapping: Map<String, Long>` — amoCRM mas'ul ismi → user id; null = biriktirilmagan (`:27`)
  - `skipDuplicates: Boolean` — bazada shu telefonli lid bo'lsa o'tkazish (`:30`)
  - `importTag: String` `@NotBlank` — partiya belgisi (`:33-34`)
- `LeadImportPreviewResponse` (`dto/response/LeadImportPreviewResponse.java:24-83`):
  `importId: String`, `fileName: String`, `expiresAt: LocalDateTime`, `totalRows: int`, `validPhones: int`, `invalidPhones: int`, `duplicatesInFile: int`, `duplicatesInDb: int`, `sourceStages: List<NameCount>`, `operators: List<NameCount>`, `blockedStages: List<String>` (CONVERTED kodlar — xaritalash ro'yxatidan chiqarish kerak), `sampleRows: List<SampleRow>` (birinchi 5)
  - `NameCount` (`:61-64`): `name: String`, `count: long`
  - `SampleRow` (`:70-82`): `row: int`, `fullName: String`, `phone: String`, `phoneValid: boolean`, `stage: String`, `operator: String`, `source: String`, `format: String`, `createdAt: LocalDateTime`, `notes: String`, `noteCount: int`
- `LeadImportResult` (`dto/response/LeadImportResult.java:21-54`):
  `importBatch: String`, `totalRows: int`, `created: int`, `skipped: int`, `failed: int`, `notesCreated: int`, `errors: List<RowError>` (qator SAQLANMAGAN), `warnings: List<RowError>` (saqlangan, lekin e'tibor kerak)
  - `RowError` (`:50-53`): `row: int` (Excel qator raqami, 1-asosli), `reason: String`

---

### Umumiy import (o'quvchi/o'qituvchi) — `controller/ImportController.java`

- Base path: `/api/import` (`controller/ImportController.java:28`)
- Class-level `@PreAuthorize`: YO'Q; har metodda `hasAnyRole('SUPER_ADMIN','ADMIN')` (`:35,47,59,71`)
- SecurityConfig: `/api/import/**` → SA, ADMIN (`config/SecurityConfig.java:153-154`)

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/import/students` | `importStudents` (`ImportController.java:34`) | SA, ADMIN | **multipart**, maydon **`file`** (`:37`) | `ApiResponse<ImportResult>`, "Import tugadi" | yo'q | Bo'sh fayl → 400 "Fayl bo'sh" (`:38-40`). Excel (.xlsx/.xls — `WorkbookFactory`, `service/ImportService.java:118`), faqat 1-varaq; **2-qator sarlavha**, ma'lumot 3-qatordan (`service/ImportService.java:123-132`); majburiy ustunlar Ism, Familiya, Telefon |
| POST | `/api/import/teachers` | `importTeachers` (`:46`) | SA, ADMIN | **multipart**, maydon **`file`** (`:49`) | `ApiResponse<ImportResult>`, "Import tugadi" | yo'q | Excel, 1-varaq; **1-qator sarlavha**, ma'lumot 2-qatordan (`service/ImportService.java:653`) — o'quvchilardan farqli |
| GET | `/api/import/template/students` | `downloadStudentTemplate` (`:58`) | SA, ADMIN | — | `byte[]` xlsx, Content-Type `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`, `attachment; filename="oquvchilar_shablon.xlsx"` (`:62-67`) | yo'q | ENVELOPE YO'Q. 3 varaq: "O'quvchilar" (1-qator izoh, 2-qator sarlavha), "NAMUNA", "QIYMATLAR" (`service/ImportService.java:518-594`). Sarlavhalar: Ism*, Familiya*, Telefon*, Ota-ona telefoni, Tug'ilgan sana, Jins, Qayerdan kelgan, Manzil, Qabul sanasi, Izoh, Guruh nomi, To'lov turi, Oylik to'lov, Dars narxi, To'lov boshlanish sanasi, Sinov darsi, Ota F.I.O, Ota telefoni, Ota manzili, Ona F.I.O, Ona telefoni, Ona manzili (`service/ImportService.java:67-74`) |
| GET | `/api/import/template/teachers` | `downloadTeacherTemplate` (`:70`) | SA, ADMIN | — | `byte[]`, Content-Type **`application/octet-stream`**, `attachment; filename=teachers_template.xlsx` (qo'shtirnoqsiz) (`:99-103`) | yo'q | Shablon controller ichida quriladi (`:73-97`). Sarlavhalar: Ism*, Familiya*, Telefon*, Email, Fan/Ixtisoslik, Maosh (UZS) |

#### DTO tafsilotlari (Import)

- `ImportResult` (`dto/response/ImportResult.java:15-34`): `totalRows: int`, `imported: int`, `validRows: int` (dry-run uchun; haqiqiy importda = imported), `skipped: int`, `errors: List<ImportIssue>`, `warnings: List<ImportIssue>`
  - `ImportIssue` (`:30-33`): `row: int`, `reason: String`
- Xatolar ro'yxati shakli ikkala importda bir xil g'oya (`{row, reason}`), lekin sinf nomlari farqli: `LeadImportResult.RowError` vs `ImportResult.ImportIssue`.

---

### Meta Lead Ads sozlamalari — `controller/MetaAdminController.java`

- Base path: `/api/meta` (`controller/MetaAdminController.java:35`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")` (`:37`)
- SecurityConfig: `/api/meta/**` → SA, ADMIN (`config/SecurityConfig.java:141-142`); `/api/meta/webhook` undan oldin permitAll (`:84`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/meta/forms/sync` | `sync` (`MetaAdminController.java:46`) | SA, ADMIN | — | `ApiResponse<MetaSyncResultDto>`, "Formalar sinxronlandi" | yo'q | Graph API chaqiradi; sozlamalar saqlanadi |
| GET | `/api/meta/forms` | `listForms` (`:52`) | SA, ADMIN | — | `ApiResponse<List<MetaFormDto>>` | yo'q | |
| GET | `/api/meta/forms/{formId}` | `getForm` (`:57`) | SA, ADMIN | path `formId: String` (`\d+`) | `ApiResponse<MetaFormDetailDto>` | yo'q | `formId` — Meta ID (matn), DB id emas |
| PUT | `/api/meta/forms/{formId}` | `updateForm` (`:63`) | SA, ADMIN | path `formId`; body `MetaFormSettingsRequest` (@Valid) | `ApiResponse<MetaFormDetailDto>`, "Sozlamalar saqlandi" | yo'q | Qismli: null maydon tegilmaydi, bo'sh matn = tozalash (PUT bo'lsa ham PATCH semantikasi) |
| PUT | `/api/meta/forms/{formId}/mapping` | `updateMapping` (`:72`) | SA, ADMIN | path `formId`; body `List<MetaQuestionMappingRequest>` (@Valid) | `ApiResponse<MetaFormDetailDto>`, "Mapping saqlandi" | yo'q | Tana: `[{"questionKey":"...","crmField":"PHONE"}]` |
| POST | `/api/meta/forms/{formId}/backfill` | `backfill` (`:89`) | SA, ADMIN | path `formId`; query `since: String` (yyyy-MM-dd, ixt.; noto'g'ri → 400 `:139-148`), `dryRun: boolean` default **true** | `ApiResponse<MetaBackfillResultDto>`; message dryRun ga qarab | yo'q | Birinchi marta har doim dryRun=true tavsiya (`:83-85`) |
| GET | `/api/meta/events` | `listEvents` (`:105`) | SA, ADMIN | query `status: String` (PENDING \| PROCESSING \| PROCESSED \| FAILED \| SKIPPED yoki bo'sh; `:104`), `page` int=0, `size` int=**50** | `ApiResponse<PageResponse<MetaWebhookEventDto>>` | PageResponse | size cheklovi servisda — **TAXMIN** (tekshirilmadi) |
| POST | `/api/meta/events/{id}/retry` | `retryEvent` (`:114`) | SA, ADMIN | path `id: Long` | `ApiResponse<MetaWebhookEventDto>`, "Event navbatga qaytarildi" | yo'q | |
| GET | `/api/meta/status` | `status` (`:122`) | SA, ADMIN | — | `ApiResponse<MetaStatusDto>` | yo'q | Sirlar qiymati qaytmaydi, faqat bool |
| POST | `/api/meta/subscribe` | `subscribe` (`:128`) | SA, ADMIN | — | `ApiResponse<JsonNode>` (Graph API xom javobi), "Sahifa leadgen ga obuna qilindi" | yo'q | Shakli Meta ga bog'liq — tiplanmagan |
| GET | `/api/meta/subscribe` | `subscriptions` (`:134`) | SA, ADMIN | — | `ApiResponse<JsonNode>` (Graph xom) | yo'q | Nomlash: GET `/subscribe` = obunalar ro'yxati |

#### DTO tafsilotlari (Meta)

- `MetaFormSettingsRequest` (`dto/request/MetaFormSettingsRequest.java:18-41`), null = tegilmaydi:
  - `leadType: MetaFormType` (STUDENT | HR | IGNORE | UNMAPPED — `entity/enums/MetaFormType.java:13-22`) (`:20`)
  - `defaultStageCode: String` `@Size(max=50)` — mavjud bosqich kodi, aks holda 400 (`:22-24`)
  - `defaultStudyFormat: String` `@Size(max=20)` — ONLINE | OFFLINE (matn, enum emas) (`:26-28`)
  - `defaultSource: String` `@Size(max=30)` — `MarketingSource` nomi (`:30-32`)
  - `autoCreateTask: Boolean` (`:34`)
  - `taskTimeQuestionKey: String` `@Size(max=255)` (`:36-38`)
  - `active: Boolean` (`:40`)
- `MetaQuestionMappingRequest` (`dto/request/MetaQuestionMappingRequest.java:14-21`): `questionKey: String` `@NotBlank` (XOM kalit, o'zgartirmasdan qaytarish kerak); `crmField: MetaCrmField` (null = olib tashlash)
  - enum `MetaCrmField` = FULL_NAME, FIRST_NAME, LAST_NAME, PHONE, PHONE_ALT, PREFERRED_CALL_TIME, PLANNED_START, PURPOSE, NOTE, IGNORE (`entity/enums/MetaCrmField.java:18-37`)
- `MetaSyncResultDto` (`dto/response/MetaSyncResultDto.java:15-25`): `total: int`, `created: int`, `updated: int`, `questionsCreated: int`, `questionsUpdated: int`, `warnings: List<String>`
- `MetaFormDto` (`dto/response/MetaFormDto.java:16-45`): `id: Long`, `formId: String`, `pageId: String`, `name: String`, `status: String` (Meta: ACTIVE | ARCHIVED), `locale: String`, `leadsCount: Integer`, `leadType: MetaFormType`, `defaultStageCode: String`, `defaultStudyFormat: String`, `defaultSource: String`, `autoCreateTask: Boolean`, `taskTimeQuestionKey: String`, `active: Boolean`, `syncedAt: Instant`, `questionsCount: long`, `unmappedQuestionsCount: long`
- `MetaFormDetailDto` (`dto/response/MetaFormDetailDto.java:15-20`): `form: MetaFormDto`, `questions: List<MetaQuestionDto>`
  - `MetaQuestionDto` (`dto/response/MetaQuestionDto.java:16-38`): `id: Long`, `questionKey: String`, `label: String`, `type: String`, `options: Map<String,String>` (optionKey → label), `crmField: MetaCrmField` (null = sozlanmagan), `sortOrder: Integer`
- `MetaBackfillResultDto` (`dto/response/MetaBackfillResultDto.java:15-49`): `formId: String`, `formName: String`, `dryRun: boolean`, `since: String`, `total: int`, `created: int`, `duplicates: int`, `skipped: int`, `errors: int`, `outOfRange: int`, `pages: int`, `errorMessages: List<String>` (birinchi 20)
- `MetaWebhookEventDto` (`dto/response/MetaWebhookEventDto.java:20-35`): `id: Long`, `leadgenId: String`, `formId: String`, `formName: String`, `pageId: String`, `adId: String`, `createdTimeMs: Long`, `status: String`, `attempts: Integer`, `errorMessage: String`, `leadId: Long`, `receivedAt: Instant`, `processedAt: Instant` (`rawPayload` ataylab yo'q)
- `MetaStatusDto` (`dto/response/MetaStatusDto.java:15-54`): `enabled: boolean`, `apiVersion: String`, `pageId: String`, `systemTokenConfigured: boolean`, `appSecretConfigured: boolean`, `verifyTokenConfigured: boolean`, `taskAssigneeConfigured: boolean`, `signatureVerified: boolean` (UI da qizil ogohlantirish kerak, `:31-40`), `pageTokenCached: boolean`, `lastSyncedAt: Instant`, `formsTotal: long`, `formsUnmapped: long`, `eventsPending: long`, `eventsFailed: long`, `eventsProcessed: long`, `eventsSkipped: long`

---

### Meta webhook (tashqi, frontend uchun EMAS) — `controller/MetaWebhookController.java`

- Base path: `/api/meta/webhook` (`controller/MetaWebhookController.java:45`)
- `@PreAuthorize` YO'Q. SecurityConfig: `permitAll` barcha metodlar uchun (`config/SecurityConfig.java:84`). Himoya — `X-Hub-Signature-256` HMAC-SHA256.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/meta/webhook` | `verify` (`MetaWebhookController.java:71`) | ANONIM (Meta) | query `hub.mode`, `hub.verify_token`, `hub.challenge` (hammasi String, ixt.) | `text/plain` — `hub.challenge` aynan; mos kelmasa **403** bo'sh tana | yo'q | ENVELOPE YO'Q |
| POST | `/api/meta/webhook` | `receive` (`:103`) | ANONIM (Meta, imzo bilan) | header `X-Hub-Signature-256` (ixt.); body xom `byte[]` (Meta leadgen JSON) | `text/plain`: `"EVENT_RECEIVED"` 200; imzo yomon → 403 `"invalid signature"` | yo'q | Saqlashda xato bo'lsa ham 200 (`:116-125`). Faqat `field == "leadgen"` o'zgarishlar event sifatida yoziladi |

---

### Marketing — `controller/MarketingController.java`

- Base path: `/api/marketing` (`controller/MarketingController.java:10`)
- `@PreAuthorize`: YO'Q. SecurityConfig da maxsus qoida YO'Q → `anyRequest().authenticated()` (`config/SecurityConfig.java:199`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/marketing/sources` | `getMarketingSources` (`MarketingController.java:15`) | Har qanday autentifikatsiyadan o'tgan | — | `ApiResponse<Map<String, Long>>` — `MarketingSource` nomi → o'quvchilar soni; faqat bazada uchraydigan manbalar (`repository/StudentRepository.java:56-57`) | yo'q | Controller to'g'ridan-to'g'ri repository ishlatadi (servissiz). `/api/analytics/marketing/sources` ning dublikati, lekin boshqa shakl va boshqa ruxsat |

`MarketingSource` enum: INSTAGRAM, TELEGRAM, YOUTUBE, FACEBOOK, TARGET, SELF_CALL, FORMER_STUDENT, REFERRAL, WALK_IN, OFFLINE, LEAD, OTHER (`entity/enums/MarketingSource.java:3-16`).

---

### Vazifalar — `controller/TaskController.java`

- Base path: `/api/tasks` (`controller/TaskController.java:28`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','SALES_MANAGER')")` (`:30`)
- SecurityConfig: `/api/tasks/**` → SA, ADMIN, SM (`config/SecurityConfig.java:136-137`); DELETE uchun ham shu qoida (`:196` dan oldin).
- SM qamrovi servisda: `assignedTo` majburan o'zi (`service/TaskService.java:329-331`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/tasks` | `create` (`TaskController.java:35`) | SA, ADMIN, SM | body `TaskCreateRequest` (@Valid) | `ApiResponse<TaskResponse>`, **201**, "Vazifa yaratildi" | yo'q | `leadId` va `studentId` birga → 400 |
| GET | `/api/tasks` | `getAll` (`:42`) | SA, ADMIN, SM | query: `page` int=0, `size` int=20 (1..100), `assignedTo: Long` (SM uchun e'tiborsiz), `status: String` (OPEN\|DONE\|CANCELLED, noto'g'ri → 400), `type: String` (CALL\|MEETING\|MESSAGE\|OTHER, noto'g'ri → 400), `leadId: Long`, `studentId: Long`, `fromDate: String` yyyy-MM-dd, `toDate: String` yyyy-MM-dd (ikkalasi `dueAt` bo'yicha, toDate inklyuziv) — `service/TaskService.java:469-506` | `ApiResponse<PageResponse<TaskResponse>>` | PageResponse; sort qat'iy `dueAt ASC` (`service/TaskService.java:333-336`) | |
| GET | `/api/tasks/my` | `getMy` (`:58`) | SA, ADMIN, SM | query `filter: String` = `today \| overdue \| week \| all` (bo'sh = all; boshqasi → 400), `page`=0, `size`=20 (1..100) | `ApiResponse<PageResponse<TaskResponse>>` | PageResponse, `dueAt ASC` | Faqat joriy userning OPEN vazifalari. `today` muddati o'tganlarni o'z ichiga OLMAYDI; `week` o'tganlarni OLADI (`service/TaskService.java:352-397`) |
| GET | `/api/tasks/stats` | `getStats` (`:66`) | SA, ADMIN, SM | — | `ApiResponse<TaskStatsResponse>` | yo'q | SM uchun `byUser` bo'sh |
| GET | `/api/tasks/{id}` | `getById` (`:71`) | SA, ADMIN, SM (qamrov) | path `id: Long` | `ApiResponse<TaskResponse>` | yo'q | |
| PATCH | `/api/tasks/{id}` | `update` (`:76`) | SA, ADMIN, SM | body `TaskUpdateRequest` (@Valid) | `ApiResponse<TaskResponse>`, "Vazifa yangilandi" | yo'q | Qismli; mas'ul/muddat uchun alohida endpointlar |
| PATCH | `/api/tasks/{id}/complete` | `complete` (`:84`) | SA, ADMIN, SM | body `TaskCompleteRequest` (@Valid) | `ApiResponse<TaskCompleteResponse>`, "Vazifa bajarildi" | yo'q | Yopilgan vazifa → 400 (`service/TaskService.java:513`); `nextTask.dueAt` o'tmishda → 400 (`:237`) |
| PATCH | `/api/tasks/{id}/reassign` | `reassign` (`:92`) | SA, ADMIN, SM | body `TaskReassignRequest` (@Valid) | `ApiResponse<TaskResponse>`, "Mas'ul o'zgartirildi" | yo'q | Faol bo'lmagan user → 400 (`service/TaskService.java:557`) |
| PATCH | `/api/tasks/{id}/postpone` | `postpone` (`:100`) | SA, ADMIN, SM | body `TaskPostponeRequest` (@Valid) | `ApiResponse<TaskResponse>`, "Muddat keyinga surildi" | yo'q | Yangi muddat kelajakda bo'lishi shart (`service/TaskService.java:295`) |
| DELETE | `/api/tasks/{id}` | `delete` (`:108`) | SA, ADMIN; SM faqat o'zi yaratgan vazifani (`service/TaskService.java:310-316`) | path `id` | `ApiResponse<Void>`, 200, "Vazifa o'chirildi" | yo'q | Hard delete |

#### DTO tafsilotlari (Task)

- `TaskCreateRequest` (`dto/request/TaskCreateRequest.java:12-50`):
  - `title: String` `@NotBlank(message="{task.title.required}")` (`:14-15`)
  - `description: String` (`:17`)
  - `type: String` — CALL \| MEETING \| MESSAGE \| OTHER, default CALL (matn, enum emas) (`:19-20`)
  - `dueAt: LocalDateTime` `@NotNull(message="{task.dueAt.required}")` (`:22-23`)
  - `allDay: Boolean` — true → dueAt 23:59 ga (`:25-26`)
  - `assignedTo: Long` — default joriy user (`:29`)
  - `leadId: Long`, `studentId: Long` (`:36-38`)
  - `@JsonIgnore @AssertTrue(message="{task.target.single}") isTargetValid()` — ikkalasi birga bo'lmasin (`:45-49`)
- `TaskUpdateRequest` (`dto/request/TaskUpdateRequest.java:14-21`): `title: String`, `description: String`, `type: String`, `dueAt: LocalDateTime`, `allDay: Boolean` — hammasi ixtiyoriy, validatsiya yo'q
- `TaskCompleteRequest` (`dto/request/TaskCompleteRequest.java:11-51`):
  - `result: String` `@NotBlank(message="{task.result.required}")` (`:18-19`)
  - `nextTask: NextTask` `@Valid` ixtiyoriy (`:33-34`)
  - `NextTask` (`:37-50`): `type: String` (default CALL), `title: String` (bo'sh bo'lsa tur nomi), `dueAt: LocalDateTime` `@NotNull`, `allDay: Boolean`
- `TaskPostponeRequest` (`dto/request/TaskPostponeRequest.java:9-15`): `dueAt: LocalDateTime` `@NotNull`; `allDay: Boolean`
- `TaskReassignRequest` (`dto/request/TaskReassignRequest.java:7-11`): `userId: Long` `@NotNull(message="{task.assignedTo.required}")`
- `TaskResponse` (`dto/response/TaskResponse.java:18-45`; V102 — `leadPipelineCode`): `id: Long`, `uuid: UUID`, `title: String`, `description: String`, `type: TaskType`, `typeLabel: String`, `status: TaskStatus`, `statusLabel: String`, `dueAt: LocalDateTime`, `allDay: Boolean`, `state: LeadTaskState` (yopilganda NONE), `assignedToId: Long`, `assignedToName: String`, `createdById: Long`, `createdByName: String`, `leadId: Long`, `leadName: String`, `studentId: Long`, `studentName: String`, `completedAt: LocalDateTime`, `completedById: Long`, `completedByName: String`, `result: String`, `createdAt: LocalDateTime`, `updatedAt: LocalDateTime`
  - `TaskType` = CALL ("Qo'ng'iroq"), MEETING ("Uchrashuv"), MESSAGE ("Xabar"), OTHER ("Boshqa") (`entity/enums/TaskType.java:12-17`) — JSON da faqat nomi
  - `TaskStatus` = OPEN, DONE, CANCELLED (`entity/enums/TaskStatus.java:13-17`)
- `TaskCompleteResponse` (`dto/response/TaskCompleteResponse.java:25-40`): `task: TaskResponse`, `leadId: Long`, `leadHasOpenTask: boolean` (false → "yangi vazifa qo'shing" oynasi), `nextTask: TaskResponse` (null bo'lishi mumkin)
- `TaskStatsResponse` (`dto/response/TaskStatsResponse.java:23-31`): `overdue: long`, `today: long`, `upcoming: long`, `noTask: long` (ochiq vazifasiz yopilmagan LIDLAR soni), `byUser: List<TaskUserStatsDto>`
  - `TaskUserStatsDto` (`dto/response/TaskUserStatsDto.java:12-18`): `userId: Long`, `name: String`, `overdue: long`, `today: long`, `totalOpen: long`

---

### Dashboard — `controller/DashboardController.java`

- Base path: `/api/dashboard` (`controller/DashboardController.java:14`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")` (`:16`)
- SecurityConfig: `/api/dashboard/**` → SA, ADMIN (`config/SecurityConfig.java:118-119`)

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/dashboard/stats` | `getStats` (`DashboardController.java:21`) | SA, ADMIN | — | `ApiResponse<DashboardStatsDto>` | yo'q | Oy boshi → bugun oralig'i (`service/DashboardService.java:32-57`) |

- `DashboardStatsDto` (`dto/response/DashboardStatsDto.java:12-25`), hammasi `long`, ma'nosi `service/DashboardService.java:40-54` dan:
  - `newOrders` — shu oy yaratilgan lidlar (`:40`)
  - `firstLessonStudents` — shu oy birinchi darsi bo'lgan o'quvchilar (StudentGroup) (`:41-42`)
  - `newStudents` — shu oy yaratilgan o'quvchilar (`:43`)
  - `activeStudents` — status ACTIVE (butun vaqt) (`:44`)
  - `leftFromOrder` — REJECTED bosqichidagi lidlar, **butun vaqt** (oy bilan cheklanmagan) (`:45`)
  - `leftFromActive` — shu oy guruhdan chiqqanlar (`:46-47`)
  - `newLeftStudents` — shu oy LEFT ga o'tgan (updatedAt bo'yicha) (`:48-49`)
  - `debtors` — `balance < 0` o'quvchilar (`:50`)
  - `groups` — ACTIVE guruhlar (`:51`)
  - `firstPaymentStudents` — shu oy birinchi to'lov (`:52`)
  - `frozen` — FROZEN o'quvchilar (`:53`)
  - `archived` — ARCHIVED o'quvchilar (`:54`)

---

### Analitika — `controller/AnalyticsController.java`

- Base path: `/api/analytics` (`controller/AnalyticsController.java:16`)
- Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")` (`:18`)
- SecurityConfig: `/api/analytics/**` → SA, ADMIN (`config/SecurityConfig.java:120-121`)

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/analytics/dashboard` | `getDashboard` (`AnalyticsController.java:23`) | SA, ADMIN | — | `ApiResponse<DashboardResponse>` | yo'q | `/api/dashboard/stats` dan boshqa dashboard |
| GET | `/api/analytics/revenue` | `getRevenue` (`:28`) | SA, ADMIN | query `period: String` (`daily \| monthly \| yearly`, boshqasi/bo'sh → monthly), `count: Integer` (default daily 30 / monthly 6 / yearly 3; max 365 / 36 / 10; min 1), `months: Integer` (ESKI alias: faqat period va count berilmasa → `monthly, months`) (`:33-38`; `service/AnalyticsService.java:164-275`) | `ApiResponse<Map<String,Object>>` = `{period: String, points: [{label: String, amount: BigDecimal}]}` | yo'q | `label`: daily `yyyy-MM-dd`, monthly `yyyy-MM`, yearly `yyyy` (`service/AnalyticsService.java:36-37,182,191,201`). Bo'sh bucket 0 bilan to'ldiriladi. Summa = PAID to'lovlar |
| GET | `/api/analytics/students` | `getStudentAnalytics` (`:41`) | SA, ADMIN | — | `ApiResponse<Map<String,Object>>` = `{total: long, active: long, frozen: long, finished: long, left: long, byMarketingSource: Map<String,Long>, debtors: int}` (`service/AnalyticsService.java:290-305`) | yo'q | |
| GET | `/api/analytics/marketing/sources` va `/api/analytics/marketing-sources` | `getMarketingSources` (`:46`) | SA, ADMIN | — | `ApiResponse<Map<String,Object>>` = `{bySource: Map<String,Long> (BARCHA MarketingSource qiymatlari, 0 bilan), total: long}` (`service/AnalyticsService.java:278-287`) | yo'q | Bitta metod, ikki yo'l (alias) |
| GET | `/api/analytics/staff/summary` | `getStaffSummary` (`:51`) | SA, ADMIN | query `period: String` default "monthly" (faqat `daily`/`monthly`, boshqasi → monthly — `service/TeacherKpiService.java:229-235`), `from: LocalDate` ISO (ixt.), `to: LocalDate` ISO (ixt.) | `ApiResponse<StaffSummaryResponse>` | yo'q | Default oraliq: oy boshi → bugun (`service/TeacherKpiService.java:237-250`). Top ro'yxatlar 5 tadan (`service/StaffAnalyticsService.java:181-217`) |
| GET | `/api/analytics/staff/{userId}/trend` | `getStaffTrend` (`:60`) | SA, ADMIN | path `userId: Long` (regex yo'q); query `period` default "monthly", `count: Integer` (oylar, default 6, max 12), `from`, `to` (ISO date) | `ApiResponse<StaffTrendResponse>` | yo'q | daily: `from`..`to` (default oy boshi) har kun; monthly: max 12 oy (`service/StaffAnalyticsService.java:128-168`). User topilmasa 404 |
| GET | `/api/analytics/staff` | `getStaffAnalytics` (`:71`) | SA, ADMIN | query `period` default "monthly", `from`, `to` (ISO date) | `ApiResponse<StaffAnalyticsResponse>` | yo'q | Faol SA/ADMIN/SM/TEACHER/ACCOUNTANT xodimlar; tartib: insufficientData oxirida, keyin overallScore↓, paymentsAmount↓, ism (`service/StaffAnalyticsService.java:106-113`) |

#### DTO tafsilotlari (Dashboard/Analytics — grafiklar uchun)

- `DashboardResponse` (`dto/response/DashboardResponse.java:13-35`), manba `service/AnalyticsService.java:40-148`:
  - `totalStudents: long`, `activeStudents: long`, `totalTeachers: long`, `activeTeachers: long`, `totalGroups: long`, `activeGroups: long`, `totalCourses: long`
  - `debtorCount: long` — `studentGroupRepository.findDebtors(today).size()` (`:56`) — `DashboardStatsDto.debtors` dan BOSHQA ta'rif
  - `monthlyRevenue: BigDecimal` (shu oy, `cashAmount` summasi), `monthlyExpenses: BigDecimal`, `netProfit: BigDecimal` (= revenue − expenses)
  - `attendanceRate: double` — shu oy, foiz, 1 kasr xonasi (masalan 87.5) (`:66-69`)
  - `totalParents: long`, `pendingLeaves: long`, `unpaidPayroll: long`
  - `studentsBySource: Map<String, Long>` — faqat bazada uchraydigan manbalar (`:71-73`)
  - `revenueChart: List<Map<String,Object>>` — oxirgi ~6 oy, element `{month: int (1-12), year: int, revenue: BigDecimal}` (`:75-83`); bo'sh oylar YO'Q (to'ldirilmaydi)
  - `studentGrowthChart: List<Map<String,Object>>` — element `{month: Number, year: Number, count: Long}` (`:85-93`); bo'sh oylar yo'q
  - `latestNotices: List<NoticeResponse>` — 5 ta (`:99-114`); faqat qisman to'ldiriladi: `id, uuid, title, content, noticeDate, publishedTo, noticeType, isPublished, publishedAt, expiresAt, expiryDate, isExpired(false), createdAt`; qolganlari (`targetRole, isActive, isRead, createdByName`) null
    - `NoticeResponse` to'liq maydonlari (`dto/response/NoticeResponse.java:13-32`): `id: Long`, `uuid: UUID`, `title: String`, `content: String`, `noticeDate: LocalDate`, `publishedTo: String`, `noticeType: String`, `targetRole: String`, `isActive: Boolean`, `isPublished: Boolean`, `publishedAt: LocalDateTime`, `expiresAt: LocalDateTime`, `expiryDate: LocalDate`, `isExpired: Boolean`, `isRead: Boolean`, `createdByName: String`, `createdAt: LocalDateTime`
  - `recentPayments: List<PaymentResponse>` — oxirgi 10 ta (`:116-124`); faqat `id, uuid, receiptNumber, formattedAmount ("800 000 so'm"), amount, paymentDate, paymentMethod, status` to'ldiriladi — `studentName`, `groupName` va boshqalar NULL
    - `PaymentResponse` to'liq maydonlari (`dto/response/PaymentResponse.java:16-44`): `id: Long`, `uuid: UUID`, `studentId: Long`, `studentName: String`, `groupId: Long`, `groupName: String`, `amount: BigDecimal`, `discountAmount: BigDecimal`, `bonusDiscount: BigDecimal`, `balanceUsed: BigDecimal`, `payable: BigDecimal`, `cashAmount: BigDecimal`, `receiptNumber: String`, `formattedAmount: String`, `paymentDate: LocalDate`, `paymentMethod: PaymentMethod`, `status: PaymentStatus`, `periodFrom: LocalDate`, `periodTo: LocalDate`, `description: String`, `createdAt: LocalDateTime`, `cashRegisterId: Long`, `cashRegisterName: String`, `receivedByName: String` (2026-11-19)
- `StaffAnalyticsResponse` (`dto/response/StaffAnalyticsResponse.java:16-21`): `period: String`, `from: LocalDate`, `to: LocalDate`, `staff: List<StaffMemberMetricsDto>`
  - `StaffMemberMetricsDto` (`dto/response/StaffMemberMetricsDto.java:14-41`): `userId: Long`, `fullName: String`, `role: String`, `photoUrl: String`, `leadsAssigned: Long`, `leadsConverted: Long`, `conversionRate: Double`, `paymentsReceived: Long`, `paymentsAmount: BigDecimal`, `studentsCreated: Long`; faqat TEACHER uchun: `groupCount: Integer`, `studentCount: Integer`, `attendanceRate: Double`, `paymentRate: Double`, `onTimePaymentRate: Double`, `retentionRate: Double`, `overallScore: Double`, `attendanceMarkedCount: Long`, `unlockRequestCount: Long`; `insufficientData: Boolean`, `activityLabel: String` (masalan "Faoliyat yo'q")
- `StaffSummaryResponse` (`dto/response/StaffSummaryResponse.java:17-56`): `period: String`, `from: LocalDate`, `to: LocalDate`, `totalStaff: int`, `byRole: Map<String, Long>`, `topByConversion: List<TopConversionItem>`, `topByPayments: List<TopPaymentItem>`, `topByKpi: List<TopKpiItem>`
  - `TopConversionItem` (`:31-35`): `userId: Long`, `fullName: String`, `conversionRate: Double`
  - `TopPaymentItem` (`:41-45`): `userId: Long`, `fullName: String`, `paymentsAmount: BigDecimal`
  - `TopKpiItem` (`:51-55`): `userId: Long`, `fullName: String`, `overallScore: Double` (faqat TEACHER)
- `StaffTrendResponse` (`dto/response/StaffTrendResponse.java:15-31`): `userId: Long`, `period: String`, `points: List<StaffTrendPointDto>`
  - `StaffTrendPointDto` (`:24-30`): `label: String` (daily `yyyy-MM-dd`, monthly `yyyy-MM` — `service/StaffAnalyticsService.java:49-50`), `leadsConverted: Long`, `paymentsAmount: BigDecimal`, `overallScore: Double`, `insufficientData: Boolean`

---

### Audit jurnali — `controller/AuditLogController.java`

- Base path: `/api/audit-logs` (`controller/AuditLogController.java:24`)
- Class-level `@PreAuthorize`: YO'Q; metod darajasida.
- SecurityConfig: maxsus qoida YO'Q → `anyRequest().authenticated()` (`config/SecurityConfig.java:199`); cheklov faqat `@PreAuthorize` da.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/audit-logs` | `search` (`AuditLogController.java:30`) | faqat SUPER_ADMIN (`:31`) | query: `from: LocalDate` ISO, `to: LocalDate` ISO (inklyuziv, `23:59:59.999...`), `userId: Long`, `action: String` (aniq tenglik), `entityType: String` (aniq), `entityId: Long`, `q: String` (summary va boshqa matnlarda LIKE, registrsiz), `page` int=0, `size` int=**50** (1..200) — `service/AuditLogService.java:38-110` | `ApiResponse<PageResponse<AuditLogResponse>>` | PageResponse, `createdAt DESC` | |
| GET | `/api/audit-logs/entity/{entityType}/{entityId}` | `getEntityHistory` (`:47`) | SA, ADMIN (`:48`) | path `entityType: String` (masalan `Student`, `Lead`), `entityId: Long` | `ApiResponse<List<AuditLogResponse>>` | yo'q (to'liq ro'yxat) | `createdAt DESC` |
| GET | `/api/audit-logs/filters` | `getFilters` (`:56`) | faqat SUPER_ADMIN (`:57`) | — | `ApiResponse<Map<String,Object>>` = `{actions: List<String>, entityTypes: List<String>}` (bazadagi distinct qiymatlar, `service/AuditLogService.java:71-76`) | yo'q | Dropdownlar uchun |

- `AuditLogResponse` (`dto/response/AuditLogResponse.java:11-25`): `id: Long`, `createdAt: LocalDateTime`, `userId: Long`, `username: String`, `userRole: String`, `action: String`, `entityType: String`, `entityId: Long`, `entityLabel: String`, `summary: String`, `details: Object` (parse qilingan JSON, odatda `{"changes":[...]}`, null bo'lishi mumkin — tiplanmagan), `ipAddress: String`
- **Saqlash muddati (Q14, 2026-10-02):** oddiy yozuvlar **180** kun (`app.audit.retention-days`), moliyaviy — **365** kun (`app.audit.financial-retention-days`). Moliyaviy: amal `PAYMENT`, `PAYMENT_CANCEL`, `REFUND` yoki obyekt `Payment`, `Payroll`, `CashRegister`, `CashTransaction`, `Balance`, `BonusPenalty`, `SalaryRule`, `Expense`, `Income`, `ExamRegistration`. Har kecha 03:30 (Asia/Tashkent).

---

### Admin ta'mirlash (bir martalik) — `controller/AdminRepairController.java`

- Base path: `/api/admin/repair` (`controller/AdminRepairController.java:23`)
- Class-level `@PreAuthorize("hasRole('SUPER_ADMIN')")` (`:25`)
- SecurityConfig: `/api/admin/**` → SUPER_ADMIN (`config/SecurityConfig.java:157-158`)
- Hammasi `ApiResponse<Map<...>>` — tiplanmagan.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/admin/repair/link-teacher-users` | `linkTeacherUsers` → `TeacherProfileSyncService.repairTeacherLinks` | SUPER_ADMIN | — | `ApiResponse<Map<String,Object>>` = `{linkedCount, createdCount, skippedCount, remainingUnlinked, usersWithoutProfile, items[{type: TEACHER|USER, teacherId, userId, username, action: LINKED|CREATED|SKIPPED, reason}]}` | yo'q | **02.10.2026 (payroll-v2 §12):** 1) egasiz profillarni TEACHER userga bog'laydi; 2) profili yo'q TEACHER userlarga profil yaratadi (sync-from-users qoidasi, har user alohida tranzaksiyada). Avval 2-qadam yo'q edi — `remainingUnlinked = 0` bo'lsa ham user'larda profil yo'q bo'lishi mumkin edi |
| POST | `/api/admin/repair/link-timetable-rooms` | `linkTimetableRooms` (`:42`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Integer>>` = `{updated, skipped}` (`service/GroupService.java:853`) | yo'q | |
| POST | `/api/admin/repair/recalculate-payment-dates` | `recalculatePaymentDates` (`:49`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Object>>` = `{studentsProcessed, groupsRecalculated, aggregatesUpdated, paymentsFixed, inconsistentActiveWithLeaveDate, inconsistentInactiveWithoutLeaveDate, details: [{studentId, name, groups, paymentStatus, nextPaymentDate, monthlyFee, changed}]}` (`service/PaymentScheduleService.java:853+`) | yo'q | dryRun YO'Q — darhol yozadi |
| POST | `/api/admin/repair/fix-payment-periods` | `fixPaymentPeriods` (`:56`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Integer>>` = `{paymentsFixed, groupsRecalculated}` (`service/PaymentScheduleService.java:846-849`) | yo'q | dryRun yo'q |
| POST | `/api/admin/repair/migrate-lead-statuses` | `migrateLeadStatuses` (`:63`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Object>>` = `{migrated: {DAY_1_WORKED: int, ..., ENROLLED_OFFLINE: int}, totalUpdated: int}` (`service/LeadService.java:846-862`) | yo'q | Eski status nomlari → yangi |
| GET | `/api/admin/repair/verify-balances` | `verifyBalances` (`:70`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Object>>` = `{checked, mismatchCount, totalDiff, mismatched: [{studentGroupId, studentId, studentName, groupName, paymentType, stored, expected, diff, components: {cashIn, periodCost, lessonCost, carriedLedger, ledgerSum}, missingPeriodCharges, wrongCredits, strayLessonCharges, legacyFreezeEntries, hasLegacyFreezeTransfer, unlinkedPayments}]}` (`service/BalanceTransactionService.java:141+`) | yo'q | Faqat o'qish |
| POST | `/api/admin/repair/rebuild-monthly-ledger` | `rebuildMonthlyLedger` (`:81`) | SUPER_ADMIN | query `dryRun: boolean` default **true** | `ApiResponse<Map<String,Object>>` = `{dryRun, checked, withIssues, applied, skipped, totalDiff, failedCount, failed: [{studentGroupId, error}], details}` (`service/MonthlyLedgerRepairService.java:46+`) | yo'q | |
| POST | `/api/admin/repair/note-student-attribution` | `noteStudentAttribution` (`:94`) | SUPER_ADMIN | — | `ApiResponse<Map<String,Object>>` = `{message: String, action: "none"}` | yo'q | Hech narsa qilmaydi — statik matn (`:95-101`) |

---


## 4. Moliya, oylik, bonus/jarima, fayllar, chat (REST)

> Belgi: `[PUL]` — BigDecimal pul maydoni.

### To'lovlar — `controller/PaymentController.java`

- Base path: `/api/payments` (`PaymentController.java:22`). Class-level `@PreAuthorize`: **yo'q**; metod darajasida.
- SecurityConfig: `/api/payments/**` → `SUPER_ADMIN, ADMIN, SALES_MANAGER, ACCOUNTANT` (`config/SecurityConfig.java:130-131`). Bu qoida `DELETE /api/**` (`:196`) dan oldin turadi.
- Jadval:

| METHOD | path | Controller#metod (fayl:qator) | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/payments` | `getAll` (`PaymentController.java:33-55`) | SA, A, ACC | query: `page:int` (def 0), `size:int` (def **50**), `studentId:Long?`, `groupId:Long?`, `status:String?` (PaymentStatus nomi, case-insensitive; noto'g'ri → filtr e'tiborsiz, `service/PaymentService.java:552-561`), `from:String?`, `to:String?` (ISO `yyyy-MM-dd`, `paymentDate` bo'yicha, inklyuziv; noto'g'ri format → `DateTimeParseException` → **500**, `PaymentService.java:548-550`) | `ApiResponse<Page<PaymentResponse>>` + `meta: PaymentSummary` (hisoblanmasa `meta` yo'q, `PaymentController.java:48-54`) | Spring `Page`; sort qat'iy `createdAt DESC` (`PaymentService.java:455`), sort parametri yo'q | `meta` = filtrga mos BARCHA qatorlar aggregati, sahifaniki emas |
| GET | `/api/payments/stats` | `getStats` (`:57-61`) | SA, A, ACC | — | `ApiResponse<Map<String,Object>>`: `{totalCollected, totalPending, thisMonth, lastMonth}` — hammasi BigDecimal (`PaymentService.java:591-596`) | yo'q | `totalCollected`=SUM(cash_amount) PAID; `totalPending`=SUM(amount) PENDING; `thisMonth/lastMonth` = naqd PAID shu/o'tgan oy |
| GET | `/api/payments/archived` | `getArchivedSuspended` (`:63-67`) | SA, A, ACC | — | `ApiResponse<List<SuspendedStudentResponse>>` | yo'q | 3+ kun oldin SUSPENDED bo'lgan enrollmentlar (`PaymentService.java:427-441`) |
| GET | `/api/payments/history` | `getHistory` (`:69-73`) | SA, A, ACC | — | `ApiResponse<List<PaymentHistoryResponse>>` | **yo'q — butun jadval** (`PaymentService.java:575-579`) | Katta hajm xavfi |
| POST | `/api/payments/preview` | `previewPayment` (`:75-81`) | SA, A, ACC | body: `PaymentPreviewRequest` (`@Valid`) | `ApiResponse<PaymentPreviewResponse>` (200) | yo'q | Hech narsa saqlanmaydi; batafsil pastda; **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |
| POST | `/api/payments` | `createPayment` (`:83-88`) | SA, A, ACC | body: `PaymentRequest` (`@Valid`) | `ApiResponse<PaymentResponse>`, **201**, message `"Payment recorded"` | yo'q | Ledger, Income, kassa, bonus/jarima qo'llash, jadval qayta hisobi (`PaymentService.java:78-194`); **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |
| GET | `/api/payments/student/{studentId}` | `getStudentPayments` (`:90-93`) | **SA, A, SALES_MANAGER, ACC** (faqat URL qoidasi — `@PreAuthorize` YO'Q) | path: `studentId:Long` | `ApiResponse<List<PaymentResponse>>` | yo'q; `paymentDate DESC` (`PaymentService.java:444-447`) | Mavjud bo'lmagan student → bo'sh ro'yxat |
| GET | `/api/payments/expected` | `getExpected` (`:95-102`) | SA, A, ACC | query: `from:LocalDate?`, `to:LocalDate?` (ISO DATE, `@DateTimeFormat` → noto'g'ri → 400). Default: `from = ertaga`, `to = bugun + 30` | `ApiResponse<ExpectedPaymentsResponse>` | yo'q | **2026-10-04 (R2):** har yozilma bitta, sana > bugun; qarzdor ham keyingi davri bilan (`students[].debt`); guruh `end_date` dan keyin — yo'q. [billing-v2 §14.2](../design/billing-v2.md) |
| GET | `/api/payments/debtors` | `getDebtors` (`:104-108`) | SA, A, ACC | query: `scope`, `minDays`, `groupId`, `page`, `size`, `today`, `includeFrozen:boolean` (default false — muzlatilgan yozilmalar yo'q; 2026-12-17) | `ApiResponse<DebtorsListResponse>` | yo'q | |
| GET | `/api/payments/calculate-debt` | `calculateDebt` (`:110-117`) | SA, A, ACC | query: `studentId:Long` **required**, `groupId:Long` **required** | `ApiResponse<Map<String,Object>>` — pastda | yo'q | Eski formula (kun/30 × narx), ledger bilan mos emas |
| GET | `/api/payments/debtors/summary` | `getDebtorsSummary` (`:119-124`) | SA, A, ACC | query: `scope`, `includeFrozen:boolean` (default false; 2026-12-17) | `ApiResponse<Map<String,Object>>`: `{totalDebtors:long, overdue7Plus:long, totalDebt:BigDecimal, closedDebt, frozenDebtors:long, frozenDebt, includeFrozen}` (`billing/DebtorService.Summary`) | yo'q | |

Eslatma: To'lovni **tahrirlash / o'chirish / bekor qilish endpointi YO'Q** (controllerda faqat GET/POST).

#### DTO tafsilotlari

**`PaymentPreviewRequest`** (`dto/request/PaymentPreviewRequest.java:9-19`)
- `studentId: Long` — `@NotNull(message="{paymentPreview.studentId.required}")` (`:11-12`)
- `groupId: Long` — ixtiyoriy; **hisobga ta'sir qilmaydi** (`service/PaymentService.java:332-333`)
- `amount: BigDecimal` [PUL] — to'liq (gross) summa; null/manfiy → 0 (`PaymentService.java:301`)
- `discountAmount: BigDecimal` [PUL] — null/manfiy → 0; `discount > gross` → `IllegalArgumentException` → **400** (`payment.discount.tooLarge`, `PaymentService.java:303-305`)
- `useBalance: Boolean` — `true` bo'lsagina balans ishlatiladi

**`PaymentPreviewResponse`** (`dto/response/PaymentPreviewResponse.java:15-29`) — barcha maydonlar BigDecimal [PUL]:
- `gross` — so'rovdagi summa (0 ga clamp)
- `discount`
- `payable` = `gross - discount`
- `balanceUsed` = `useBalance ? min(max(studentBalance,0), payable) : 0`
- `cashAmount` = `payable - balanceUsed` (kassaga tushadigan real pul)
- `studentBalance` — o'quvchining joriy `Student.balance` (null → 0)
- `balanceAfter` = `studentBalance - balanceUsed`
- Formula manbai: `PaymentService.calculate` (`PaymentService.java:298-320`); preview va create **aynan bir xil** formulani ishlatadi (`:100-101`, `:334-335`). Student topilmasa → 404 (`:328-330`). Bonus/jarima (`applyBonuses`) preview da hisobga OLINMAYDI — create da keyin qo'llanadi (`:137-150`) → preview va haqiqiy yozuvdagi `discountAmount`/`bonusDiscount` farq qilishi mumkin.

**`PaymentRequest`** (`dto/request/PaymentRequest.java:11-44`)
- `studentId: Long` — `@NotNull` (`:13-14`)
- `groupId: Long` — ixtiyoriy; berilsa faol enrollment qidiriladi, topilmasa studentning birinchi faol enrollmenti (`PaymentService.java:348-357`)
- `amount: BigDecimal` [PUL] — `@NotNull`, `@DecimalMin("0.0")` (0 ruxsat) (`:16-18`); gross
- `paymentMethod: PaymentMethod` — default `CASH` (`:19`); JSON da aniq `null` yuborilsa null saqlanadi
- `paymentDate: LocalDate` — null → bugun (`PaymentService.java:86`)
- `periodFrom: LocalDate`, `periodTo: LocalDate` — null bo'lsa avtomatik (`PaymentService.java:382-424`)
- `description: String`, `notes: String`
- `discountAmount: BigDecimal` [PUL]
- `cashRegisterId: Long` — berilsa va `cashAmount > 0` bo'lsa kassaga kirim yoziladi (`PaymentService.java:163-177`)
- `paymentMethodForCash: String` — PaymentMethod nomi (aliaslar ok); noto'g'ri → 400 `payment.methodForCash.invalid` (`PaymentService.java:678-690`)
- `cashPart: BigDecimal` [PUL], `cardPart: BigDecimal` [PUL] — faqat `CASH_AND_CARD`; `cashPart + cardPart == cashAmount` shart, aks holda 400 (`service/CashRegisterService.java:609-629`)
- `useBalance: Boolean`
- `balanceAmount: BigDecimal` [PUL] — **ishlatilmaydi**, faqat ma'lumot (`:37-41`)
- `applyBonuses: Boolean` — null → `true` (`PaymentService.java:692-694`)

**`PaymentResponse`** (`dto/response/PaymentResponse.java:16-44`)
- `id: Long`, `uuid: UUID`, `studentId: Long`, `studentName: String`, `groupId: Long?`, `groupName: String?`
- [PUL] `amount: BigDecimal` (gross), `discountAmount` (null→0; bonus chegirmasi ham QO'SHILGAN, `PaymentService.java:142-144`), `bonusDiscount` (null→0), `balanceUsed` (null→0), `payable` (eski yozuvda `amount+balanceUsed`, `:603-608`), `cashAmount` (null → amount)
- `receiptNumber: String` (`RCP-00001` shakli, `:88-89`), `formattedAmount: String` (`"800 000 so'm"`, `:721-728`)
- `paymentDate: LocalDate`, `paymentMethod: PaymentMethod`, `status: PaymentStatus` (create da doim `PAID`, `:125`)
- `periodFrom: LocalDate`, `periodTo: LocalDate` (entity da `periodStart/periodEnd`, getter alias `entity/Payment.java:111-126`)
- `description: String`, `createdAt: LocalDateTime`, `cashRegisterId: Long?`, `cashRegisterName: String?`
- `notes` javobda YO'Q.

**`PaymentSummary`** (`meta`) (`dto/response/PaymentSummary.java:18-31`): `totalAmount: BigDecimal` [PUL] (SUM gross), `totalCashAmount: BigDecimal` [PUL] (SUM COALESCE(cash_amount, amount)), `totalCount: long`.

**`SuspendedStudentResponse`** (`dto/response/SuspendedStudentResponse.java:11-19`): `studentId: Long`, `studentName: String`, `groupId: Long`, `groupName: String`, `suspendedAt: LocalDateTime`, `suspensionReason: String`, `daysSinceSuspended: Long?`.

**`PaymentHistoryResponse`** (`dto/response/PaymentHistoryResponse.java:14-25`): `receiptNumber`, `studentName`, `groupName`, `amount: BigDecimal` [PUL], `paymentDate: LocalDate`, `paymentMethod: PaymentMethod`, `periodFrom/periodTo: LocalDate`, `status: PaymentStatus`, `description`. (`id` YO'Q.)

**`ExpectedPaymentsResponse`** (`dto/response/ExpectedPaymentsResponse.java:17-50`): `totalStudents: long`, `totalAmount: BigDecimal` [PUL], `days: List<DayBucket>`;
`DayBucket {date: LocalDate, studentCount: int, dayTotal: BigDecimal [PUL], students: List<ExpectedStudent>}`;
`ExpectedStudent {studentId: Long, fullName, phone, groupName, amount: BigDecimal [PUL], paymentStatus: String, daysUntil: long}`.

**`DebtorsListResponse`** (`dto/response/DebtorsListResponse.java:17-40`): `totalDebtors: long`, `overdue7Plus: long`, `totalDebt: BigDecimal` [PUL], `students: List<DebtorStudent>`;
`DebtorStudent {studentId: Long, fullName, phone, groupName, nextPaymentDate: LocalDate, daysOverdue: long, amount: BigDecimal [PUL], monthsUnpaid: long, totalDebt: BigDecimal [PUL]}`.

**`calculate-debt` javobi** (`PaymentService.java:730-787`, `LinkedHashMap`):
- enrollment topilmasa: `{debt: 0 (int), message: "Guruh topilmadi"}` (HTTP 200)
- aks holda: `{studentId: Long, groupId: Long, joinDate: LocalDate, daysSinceJoin: long, monthlyPrice: BigDecimal, totalShouldPay: long, totalPaid: BigDecimal, debt: long, message: String}`.

**Enumlar:** `PaymentStatus` = `PAID, PENDING, OVERDUE, PARTIAL, CANCELLED, TRIAL, SUSPENDED, ARCHIVED, FROZEN` (`entity/enums/PaymentStatus.java:7-17`).

---

### Moliya hisoboti — `controller/FinanceController.java`

- Base path: `/api/finance` (`FinanceController.java:15`). Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")` (`:17`).
- SecurityConfig: `/api/finance/**` → SA, A, ACC (`SecurityConfig.java:122-123`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/finance/expenses` | `getExpenses` (`FinanceController.java:21-30`) | SA, A, ACC | query: `from:LocalDate?`, `to:LocalDate?` (ISO, `@DateTimeFormat`), `category:String?` (ExpenseCategory, case-insens.; noto'g'ri → e'tiborsiz), `page:int` (def 0), `size:int` (def 20) | `ApiResponse<Page<ExpenseResponse>>` | Spring `Page`; sort `expenseDate DESC` (`service/FinanceService.java:53`) | `GET /api/expenses` bilan **aynan dublikat** |
| POST | `/api/finance/expenses` | `createExpense` (`:32-36`) | SA, A, ACC | body: `ExpenseRequest` (`@Valid`) | `ApiResponse<ExpenseResponse>`, **201**, `"Expense recorded"` | yo'q | `POST /api/expenses` dublikati; **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |
| GET | `/api/finance/report` | `getReport` (`:38-43`) | SA, A, ACC | query: `from:LocalDate?` (def: oy boshi), `to:LocalDate?` (def: bugun) (`FinanceService.java:142-143`) | `ApiResponse<FinanceReportResponse>` `{totalIncome, totalExpenses, payrollPaid, payrollByRole, netProfit, incomeByCategory, expenseByCategory, period}` | yo'q | **Payroll v2:** `payrollPaid` = Σ PAID `netSalary` (`paidAt` davrda, CANCELLED kirmaydi), `payrollByRole`; `netProfit = income − expenses − payrollPaid` ([`payroll-v2-api.md` §6](../design/payroll-v2-api.md)) |

**`FinanceReportResponse`** (`dto/response/FinanceReportResponse.java:6-13`): `totalIncome: BigDecimal` [PUL] (SUM payment cash_amount, `FinanceService.java:145-147`), `totalExpenses: BigDecimal` [PUL], `netProfit: BigDecimal` [PUL], `incomeByCategory: Map<String,BigDecimal>` [PUL] (kalit — `IncomeCategory` nomi: `STUDENT_PAYMENT`, `OTHER_INCOME`), `expenseByCategory: Map<String,BigDecimal>` [PUL] (kalit — `ExpenseCategory` nomi), `period: String` (`"2026-09-01 to 2026-09-29"` shakli, `:169`), `incomeByMethod`, `expenseByMethod: Map<String,BigDecimal>` [PUL] (kalit — CASH, CARD, TERMINAL, ONLINE, OTHER; eski BANK → TERMINAL; barcha kassalar `cash_transactions`, `transaction_date` davrda: kirim − bekor qilingan kirim, chiqim − bekor qilingan chiqim; `totalIncome` (faqat o'quvchi to'lovlari) bilan teng bo'lishi shart emas), `cashFlowByMethod: List<CashChannelSummaryDto>` (2026-10-04).
Diqqat: `totalIncome` Payment jadvalidan, `incomeByCategory` esa Income jadvalidan olinadi — yig'indilar mos kelmasligi mumkin (**TAXMIN**).

(`ExpenseRequest`/`ExpenseResponse` — keyingi bo'limda.)

---

### Xarajatlar — `controller/ExpenseController.java`

- Base path: `/api/expenses` (`ExpenseController.java:19`). Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")` (`:21`).
- SecurityConfig: `/api/expenses`, `/api/expenses/**` → SA, A, ACC (`SecurityConfig.java:124-125`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/expenses` | `getExpenses` (`ExpenseController.java:26-35`) | SA, A, ACC | query: `from:LocalDate?`, `to:LocalDate?`, `category:String?`, `page:int` (0), `size:int` (20) | `ApiResponse<Page<ExpenseResponse>>` | Spring `Page`, `expenseDate DESC` | Frontend hozir shuni ishlatadi |
| POST | `/api/expenses` | `createExpense` (`:37-42`) | SA, A, ACC | body: `ExpenseRequest` (`@Valid`) | `ApiResponse<ExpenseResponse>`, **201**, `"Expense recorded"` | yo'q | `cashRegisterId` berilsa kassadan chiqim (`FinanceService.java:106-125`); **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |

Xarajatni tahrirlash/o'chirish endpointi YO'Q.

**`ExpenseRequest`** (`dto/request/ExpenseRequest.java:8-25`)
- `category: ExpenseCategory` — `@NotNull` (`:9`)
- `title: String` — `@NotBlank` (`:10`)
- `amount: BigDecimal` [PUL] — `@NotNull`, `@DecimalMin("0.01")` (`:11`)
- `expenseDate: LocalDate` — `@NotNull` (`:12`)
- `teacherId: Long` — ixtiyoriy; topilmasa 404 (`FinanceService.java:98-102`)
- `description: String`, `notes: String`
- `cashRegisterId: Long`
- `paymentMethodForCash: String` — **noto'g'ri qiymat jimgina `CASH` bo'ladi** (`FinanceService.java:136-138`) (Payment dagi 400 dan farqli)
- `cashPart: BigDecimal` [PUL], `cardPart: BigDecimal` [PUL] — CASH_AND_CARD uchun, yig'indi = amount

**`ExpenseResponse`** (`dto/response/ExpenseResponse.java:9-21`): `id: Long`, `uuid: UUID`, `category: ExpenseCategory`, `title`, `amount: BigDecimal` [PUL], `expenseDate: LocalDate`, `teacherName: String?` (`teacherId` YO'Q), `description`, `createdAt: LocalDateTime`, `cashRegisterId: Long?`, `cashRegisterName: String?`. (`notes` javobda yo'q.)

**Enum** `ExpenseCategory` = `SALARY, RENT, MARKETING, UTILITIES, EQUIPMENT, OTHER` (`entity/enums/ExpenseCategory.java:2`).

---

### Kassalar — `controller/CashRegisterController.java`

- Base path: `/api/cash-registers` (`CashRegisterController.java:29`). Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")` (`:31`).
- SecurityConfig: `/api/cash-registers/**` → SA, A, ACC (`SecurityConfig.java:132-133`) — `DELETE /api/**` (`:196`) dan OLDIN, shuning uchun DELETE ham ACC ga ochiq.
- Hech bir request DTO da `@Valid`/validatsiya annotatsiyasi YO'Q — tekshiruv servisda.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/cash-registers` | `getAll` (`:36-40`) | SA, A, ACC | query: `status:String?` (`ACTIVE`/`ARCHIVED`; noto'g'ri → **400** `"Noto'g'ri kassa holati"`, `service/CashRegisterService.java:733-739`) | `ApiResponse<List<CashRegisterDto>>` | yo'q | |
| GET | `/api/cash-registers/{id}` | `getById` (`:42-45`) | SA, A, ACC | path `id:Long` | `ApiResponse<CashRegisterDto>` | yo'q | 404 agar yo'q |
| POST | `/api/cash-registers` | `create` (`:47-52`) | SA, A, ACC | body: `CashRegisterCreateDto` (validatsiyasiz) | `ApiResponse<CashRegisterDto>`, **201**, `"Kassa yaratildi"` | yo'q | `name` null bo'lishi mumkin (servis tekshirmaydi, `CashRegisterService.java:86-104`) |
| PUT | `/api/cash-registers/{id}` | `update` (`:54-60`) | SA, A, ACC | path `id`; body: `CashRegisterCreateDto` (null maydonlar o'zgarmaydi — aslida PATCH semantikasi, `:107-124`) | `ApiResponse<CashRegisterDto>`, `"Kassa yangilandi"` | yo'q | `moderatorId` ni null qilib bo'lmaydi |
| DELETE | `/api/cash-registers/{id}` | `delete` (`:62-66`) | **SA, A, ACC** | path `id` | `ApiResponse<Void>` (`data:null`), `message` = `"O'chirildi"` yoki `"Tranzaksiyalari bor, arxivlandi"` (`CashRegisterService.java:127-137`) | yo'q | Soft/hard — natija message matnida |
| PATCH | `/api/cash-registers/{id}/status` | `updateStatus` (`:68-78`) | SA, A, ACC | body: `CashRegisterStatusUpdateDto {status}`; bo'sh → **400 `ApiResponse.error`** (controllerning o'zida, `:72-75`) | `ApiResponse<CashRegisterDto>`, `"Kassa holati yangilandi"` | yo'q | Xato shakli boshqa endpointlardan farq qiladi |
| GET | `/api/cash-registers/{id}/balance` | `getBalance` (`:80-83`) | SA, A, ACC | path `id` | `ApiResponse<CashBalanceDto>` | yo'q | + `byMethod[]`, `unattributedCash/NonCash`, `reconciled` (2026-10-04) |
| GET | `/api/cash-registers/{id}/by-method` | `getByMethod` | SA, A, ACC | query `from`, `to` (ISO, ixt.; berilmasa — boshidan / bugungacha) | `ApiResponse<CashChannelReportDto>` | yo'q | YANGI (2026-10-04): davr oqimi to'lov usuli guruhlari bo'yicha |
| GET | `/api/cash-registers/{id}/transactions` | `getTransactions` (`:85-103`) | SA, A, ACC | query: `from:String?`, `to:String?` (ISO; noto'g'ri → `DateTimeParseException` → **500**, `:126-131`), `studentId:Long?`, `teacherId:Long?`, `type:String?` (`INCOME/EXPENSE/TRANSFER`, noto'g'ri → e'tiborsiz), `paymentMethod:String?` (aliaslar ok, noto'g'ri → e'tiborsiz), `channel:String?` (`CASH`/`CARD`/`TERMINAL`/`ONLINE`/`OTHER`, noto'g'ri yoki `BANK` → **400**; TERMINAL da eski BANK yozuvlari ham; `CASH_AND_CARD` qatori CASH va CARD da), `page:int` (0), `size:int` (20) | `ApiResponse<Page<CashTransactionDto>>` | Spring `Page`; sort `transactionDate DESC, createdAt DESC` (`:98-99`) | `channel` va `channelAmounts` — 2026-10-04 |
| GET | `/api/cash-registers/{id}/transactions/export` | `exportTransactions` (`:105-124`) | SA, A, ACC | yuqoridagi filtrlar (page/size siz) | `ResponseEntity<byte[]>` — `Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`, `Content-Disposition: attachment; filename=cash-transactions-{id}.xlsx` | yo'q | Envelope YO'Q; frontend `responseType:'blob'`. Ustunlar: ID, Sana, Turi, **Yo'nalish (IN/OUT)**, Usul, O'quvchi, O'qituvchi, Nomi, **Summa (±)** (chiqim manfiy), Izoh, Holat, Yaratuvchi, **Usul guruhi** (`CASH_AND_CARD` → "CASH 250000 + CARD 450000"). `channel` filtri ham |
| POST | `/api/cash-registers/{id}/income` | `addIncome` (`:133-139`) | SA, A, ACC | body: `IncomeCreateDto` | `ApiResponse<CashTransactionDto>`, **201**, `"Kirim qo'shildi"` | yo'q | `studentId` berilsa `Student.balance += amount` (`CashRegisterService.java:395-400`); **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |
| POST | `/api/cash-registers/{id}/expense` | `addExpense` (`:141-147`) | SA, A, ACC | body: `ExpenseCreateDto` | `ApiResponse<CashTransactionDto>`, **201**, `"Chiqim qo'shildi"` | yo'q | Balans manfiyga tushishi mumkin (`:405-407`); **2026-10-05:** sana > bugun → 400 `payment.date.future`, sana < bugun — faqat SA (403 `payment.date.pastNotAllowed`) |
| POST | `/api/cash-registers/transfer` | `transfer` (`:149-154`) | SA, A, ACC | body: `TransferDto` | `ApiResponse<List<CashTransactionDto>>` (chiqim+kirim juftligi), **201**, `"O'tkazma bajarildi"` | yo'q | Manba=maqsad → 400; balans yetmasa 400 (`:536-554`, `:667-679`) |

**`CashRegisterCreateDto`** (`dto/request/CashRegisterCreateDto.java:6-11`): `name: String`, `moderatorId: Long` (User id; yo'q → 404), `acceptOnlinePayment: Boolean`, `archived: Boolean`. Validatsiya yo'q.

**`CashRegisterStatusUpdateDto`** (`dto/request/CashRegisterStatusUpdateDto.java:6-8`): `status: String` (`ACTIVE`|`ARCHIVED`).

**`IncomeCreateDto`** (`dto/request/IncomeCreateDto.java:10-21`): `transactionType: String` (aslida tranzaksiya NOMI sifatida yoziladi, `CashRegisterService.java:389`), `studentId: Long`, `amount: BigDecimal` [PUL], `paymentMethod: PaymentMethod` (enum, JSON), `cashPart/cardPart: BigDecimal` [PUL], `transactionDate: LocalDate`, `note: String`. Onlayn usul (CLICK/PAYME/UZUM) + kassa `acceptOnlinePayment=false` → 400 (`CashRegisterService.java:349`).

**`ExpenseCreateDto`** (`dto/request/ExpenseCreateDto.java:10-22`): `studentId: Long`, `amount: BigDecimal` [PUL], `periodMonth: LocalDate`, `totalAmount: BigDecimal` [PUL], `paymentMethod: PaymentMethod`, `cashPart/cardPart: BigDecimal` [PUL], `transactionDate: LocalDate`, `note: String`. (Nomi `dto/request/ExpenseRequest` bilan chalkashadi — bu KASSA chiqimi.)

**`TransferDto`** (`dto/request/TransferDto.java:9-19`): `fromCashRegisterId: Long` (majburiy, servis), `toCashRegisterId: Long` (majburiy), `amount: BigDecimal` [PUL] (>0), `paymentMethod: PaymentMethod` (majburiy, `:726-731`), `cashPart/cardPart: BigDecimal` [PUL], `note: String`.

**`CashRegisterDto`** (`dto/response/CashRegisterDto.java:9-21`): `id: Long`, `uuid: String` (boshqa DTO larda `UUID`), `name`, `moderatorId: Long`, `moderatorName: String`, [PUL] `balance`, `plasticBalance`, `cashBalance` (`balance = plastic + cash`, `CashRegisterService.java:695-697`), `status: CashRegisterStatus`, `acceptOnlinePayment: boolean`, `archived: boolean`, `balanceByMethod: Map<String, BigDecimal>` (CASH, CARD, TERMINAL, ONLINE, OTHER — tranzaksiyalardan; 2026-10-04; BANK kaliti 2026-10-05 dan yo'q).

**`CashBalanceDto`** (`dto/response/CashBalanceDto.java`): `cashRegisterId: Long`, [PUL] `balance`, `cashBalance`, `plasticBalance`, `byMethod: List<CashChannelSummaryDto>` (5 qator — CASH, CARD, TERMINAL, ONLINE, OTHER; `net` = shu guruhdagi qoldiq), [PUL] `unattributedCash` (= `cashBalance` − tranzaksiyalardan CASH), `unattributedNonCash` (= `plasticBalance` − CARD…OTHER), `reconciled: boolean`.

**`CashChannelSummaryDto`**: `channel: String` (jami qatorda null), `label`, `methods: List<String>`, [PUL] `income`, `incomeReversed`, `expense`, `expenseReversed`, `transferIn`, `transferOut`, `netIncome` (= income − incomeReversed), `netExpense`, `net` (= netIncome − netExpense + transferIn − transferOut). **`CashChannelReportDto`**: `cashRegisterId`, `from`, `to`, `channels: List<CashChannelSummaryDto>`, `total: CashChannelSummaryDto`. **`CashTransactionDto.channelAmounts`**: `Map<String, BigDecimal>` — odatda bitta kalit; `CASH_AND_CARD` → `{CASH: cashPart, CARD: cardPart}`.

**`CashTransactionDto`** (`dto/response/CashTransactionDto.java`): `id: Long`, `uuid: String`, `cashRegisterId: Long`, `type: CashTransactionType` (INCOME/EXPENSE/TRANSFER/REVERSAL), `paymentMethod: PaymentMethod`, `studentId: Long`, `studentName`, `teacherId: Long`, `teacherName`, `transactionName: String`, [PUL] `amount` (doim musbat), **`direction: "IN"|"OUT"`**, [PUL] **`signedAmount`** (IN → +, OUT → −), **`paymentId: Long?`**, **`payrollId: Long?`**, **`relatedTxId: Long?`** (REVERSAL → asl yozuv; TRANSFER kirim qatori → chiqim qatori) — 02.10.2026, `cashPart`, `cardPart` (faqat CASH_AND_CARD), `note`, `status: CashTransactionStatus`, `periodMonth: LocalDate`, [PUL] `totalAmount`, `transactionDate: LocalDate`, `createdAt: LocalDateTime`, `createdByName: String`.

**Enumlar:** `CashRegisterStatus` = `ACTIVE, ARCHIVED`; `CashTransactionType` = `INCOME, EXPENSE, TRANSFER`; `CashTransactionStatus` = `COMPLETED, PENDING, CANCELLED` (`entity/enums/*.java`).

---

### Oylik (Payroll) — `controller/PayrollController.java`

> **Payroll v2 (02.10.2026) bilan yangilandi.** To'liq shartnoma (DTO, misollar, xato kodlari):
> [`docs/design/payroll-v2-api.md`](../design/payroll-v2-api.md); dizayn — [`payroll-v2.md`](../design/payroll-v2.md).

- Base path: `/api/payroll`. Har endpointda `@PreAuthorize` (avval GET larda yo'q edi).
- SecurityConfig: `/api/payroll/**` → SA, A, ACC.
- Holat: `PayrollStatus` enum `DRAFT → APPROVED → PAID`, `APPROVED/PAID → CANCELLED`. Holat faqat amallar orqali.

| METHOD | path | Effektiv rollar | Request | Response | Izoh |
|---|---|---|---|---|---|
| GET | `/api/payroll/calculate` | SA, A, ACC | query `month`, `year` **req** | `ApiResponse<List<SalaryCalculationDto>>` | Preview; cutover oyidan oldin → 400 `payroll.beforeCutover` |
| GET | `/api/payroll/calculate/{userId}` | SA, A, ACC | path `userId` (User id); `month`, `year` | `ApiResponse<SalaryCalculationDto>` | |
| POST | `/api/payroll/generate` | SA, A, ACC | query **yoki** body `{month, year, recalculate}` | `ApiResponse<PayrollGenerateResult>` `{created, recalculated, skipped[{userId, fullName, reason, message, payrollId}], totalAmount}`, 200 | Yetishmayotganlarga DRAFT; DRAFT faqat `recalculate=true`; APPROVED/PAID tegilmaydi |
| GET | `/api/payroll` | SA, A, ACC | `page`, `size`, `status` (enum; noto'g'ri → 400), `month`, `year`, `userId` | `ApiResponse<PageResponse<PayrollResponse>>` | sort yil↓, oy↓, id↓ |
| GET | `/api/payroll/{id}` | SA, A, ACC | | `ApiResponse<PayrollResponse>` | |
| GET | `/api/payroll/teacher/{teacherId}` | SA, A, ACC | Teacher id | `ApiResponse<List<PayrollResponse>>` | |
| POST | `/api/payroll/{id}/recalculate` | SA, A, ACC | — | `ApiResponse<PayrollResponse>` | faqat DRAFT (409 `payroll.notDraft`) |
| POST | `/api/payroll/{id}/approve` | SA, A | body ixtiyoriy `{expectedNetSalary}` | `ApiResponse<PayrollResponse>` | Bonuslar APPLIED; farq → 409 `payroll.netChanged` + `data.netSalary` |
| POST | `/api/payroll/{id}/pay` | SA, A, ACC | `PayrollPayDto` (+ `idempotencyKey`), sarlavha `Idempotency-Key` | `ApiResponse<PayrollResponse>` | faqat APPROVED; qulf ostida; takror kalit — o'sha javob |
| POST | `/api/payroll/{id}/cancel` | **SA** | `{reason}` (3–500) | `ApiResponse<PayrollResponse>` | APPROVED/PAID → CANCELLED; bonuslar PENDING; PAID → kassaga REVERSAL; **2026-10-05:** URL qoidasi ham SA, boshqalarga 403 `payment.edit.superAdminOnly`, audit eski → yangi |
| DELETE | `/api/payroll/{id}` | SA, A | | `ApiResponse<Void>` | faqat DRAFT |
| ~~POST~~ | ~~`/api/payroll`~~ | | | **405** | olib tashlandi (v2) |
| ~~PUT~~ | ~~`/api/payroll/{id}`~~ | | | **405** | olib tashlandi (v2) |

**`PayrollResponse`** (asosiy maydonlar): `id`, `uuid`, `userId`, `userName`, `role`, `teacherId`, `teacherName`, `month`, `year`,
`status: PayrollStatus`, [PUL] `basicSalary`, `allowances`, `deductions` (0), `grossSalary`, `bonusPenaltyAdjustment`, `netSalary`,
`paidStudentCount: Integer`, `paidStudentUnits: BigDecimal` (kasr bo'lishi mumkin), `newStudentCount`, `kpiApplied`, `kpiAmount`,
`calculationDetails: object` (avval string edi), `calcVersion`, `paymentDate`, `paymentMethod*`, `cashRegisterId/Name`,
`cashTransactionId`, `approvedAt/ByName`, `paidAt/ByName`, `cancelledAt/ByName`, `cancelReason`, `notes`, `createdByName`,
`createdAt`, `updatedAt`.

**`SalaryCalculationDto`**: `userId`, `fullName`, `role`, `month`, `year`, [PUL] `baseSalary`, `paidStudentCount`,
`paidStudentUnits`, [PUL] `perStudentAmount`, `newStudentCount`, [PUL] `newStudentAmount`, `kpiApplied`, [PUL] `kpiAmount`,
`totalActiveStudents`, [PUL] `grossAmount`, `bonusPenaltyAdjustment`, `totalAmount` (= net), `calculable`, `message`,
`calculationDetails: object` (v1 dagi `details`/`students` olib tashlandi).

---

### Oylik qoidalari — `controller/SalaryRuleController.java`

- Base path: `/api/salary-rules` (`SalaryRuleController.java:17`). Class-level `@PreAuthorize("hasRole('SUPER_ADMIN')")` (`:19`).
- SecurityConfig: `/api/salary-rules`, `/api/salary-rules/**` → faqat SUPER_ADMIN (`SecurityConfig.java:128-129`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/salary-rules` | `getAll` (`:24-27`) | **faqat SA** | — | `ApiResponse<List<SalaryRuleResponse>>` | yo'q; `role ASC, id ASC` (`service/SalaryRuleService.java:25-26`) | Nofaol qoidalar ham qaytadi |
| POST | `/api/salary-rules` | `create` (`:29-33`) | SA | body `SalaryRuleRequest` (`@Valid`) | `ApiResponse<SalaryRuleResponse>`, **201**, `"Salary rule created"` | yo'q | |
| PUT | `/api/salary-rules/{id}` | `update` (`:35-40`) | SA | path `id`; body `SalaryRuleRequest` | `ApiResponse<SalaryRuleResponse>`, `"Salary rule updated"` | yo'q | |
| DELETE | `/api/salary-rules/{id}` | `delete` (`:42-46`) | SA | path `id` | `ApiResponse<Void>`, `"Salary rule deactivated"` | yo'q | **Soft**: `isActive=false` (`SalaryRuleService.java:47-50`) |

`GET /api/salary-rules/{id}` — **qo'shildi** (payroll v2). `PUT` — qoida APPROVED/PAID oylikda ishlatilgan bo'lsa 409 `salaryRule.inUse`; `POST` (`effectiveFrom` bilan) shu doiradagi oldinroq boshlangan faol qoidani `effectiveFrom − 1` da yopadi, shu sanadan yoki keyin boshlanganini nofaol qiladi (ishlatilgan bo'lsa 409 `salaryRule.overlapsUsed`). Batafsil: [`payroll-v2-api.md` §4](../design/payroll-v2-api.md).

**`SalaryRuleRequest`** (payroll v2 — yakuniy nomlar): `role: UserRole` — `@NotNull` (TEACHER/ADMIN/SALES_MANAGER); `userId: Long?` (shaxsiy qoida, roli `role` ga teng); [PUL] `fixedSalary`, `perPayingStudent` (TEACHER), `perNewStudent` (ADMIN, SALES), `kpiBonus` (ADMIN) — hammasi ≥ 0; `kpiThreshold: Integer` (ADMIN); payroll v3: `perStudentIndividual` (TEACHER), `employmentRate`, `kpiMetric: KpiMetric?` (`ACTIVE_STUDENTS` \| `NEW_STUDENTS`, null → `ACTIVE_STUDENTS`; ADMIN, SALES_HEAD — V88), `kpiTiers: [{threshold, bonus, inclusive?}]` (ADMIN, SALES_HEAD); `isActive: Boolean` (null → true); `effectiveFrom: LocalDate?`, `effectiveTo: LocalDate?`. Noma'lum/eski nomlar (`baseSalary`, `perStudentFee`, `newStudentBonus`) → 400 `salaryRule.field.unknown`; rolga tegishli bo'lmagan nol emas maydon → 400 `salaryRule.field.notApplicable`.

**`SalaryRuleResponse`**: `id`, `role`, `userId?`, `userName?`, [PUL] `fixedSalary`, `perPayingStudent`, `perNewStudent`, `kpiThreshold`, [PUL] `kpiBonus`, `perStudentIndividual`, `employmentRate`, `kpiMetric`, `kpiTiers[{threshold, bonus, inclusive}]`, `isActive`, `effectiveFrom`, `effectiveTo`, `createdAt`, `updatedAt` (so'rov bilan bir xil nomlar).

**Enum** `UserRole` = `SUPER_ADMIN, ADMIN, SALES_MANAGER, TEACHER, ACCOUNTANT, STUDENT, PARENT` (`entity/enums/UserRole.java:3-11`).

---

### Bonus / Jarima — `controller/BonusPenaltyController.java`

- Base path: `/api/bonus-penalties` (`BonusPenaltyController.java:24`). Class-level `@PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','ACCOUNTANT')")` (`:26`).
- SecurityConfig: **maxsus qoida YO'Q** → GET/POST/PUT/PATCH `anyRequest().authenticated()` (`SecurityConfig.java:199`), DELETE → `DELETE /api/**` SA, A (`:196-197`).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/bonus-penalties` | `getAll` (`:31-44`) | SA, A, ACC | query: `kind:String?` (BONUS/PENALTY), `targetType:String?` (STUDENT/TEACHER/STAFF), `studentId:Long?`, `teacherId:Long?`, `userId:Long?` (STAFF, payroll v2), `status:String?` (PENDING/APPLIED/CANCELLED) — noto'g'ri enum → e'tiborsiz (`service/BonusPenaltyService.java:339-348`); `page:int` (0), `size:int` (20) | `ApiResponse<PageResponse<BonusPenaltyDto>>` | **PageResponse**; sort `createdAt DESC` (`:40-41`) | |
| GET | `/api/bonus-penalties/summary` | `getSummary` (`:46-52`) | SA, A, ACC | query: `from:String?` (def oy boshi), `to:String?` (def bugun); ISO, noto'g'ri → **500** (`:115-120`) | `ApiResponse<BonusPenaltySummaryDto>` | yo'q | `effectiveDate` oralig'ida, CANCELLED dan tashqari (`BonusPenaltyService.java:76-102`) |
| GET | `/api/bonus-penalties/preview/teacher/{teacherId}` | `previewForTeacher` (`:54-64`) | SA, A, ACC | path `teacherId:Long`; query `upToDate:String?` (def bugun) | `ApiResponse<BonusPenaltyPreviewDto>` | yo'q | PENDING yozuvlar bo'yicha |
| GET | `/api/bonus-penalties/preview/staff/{userId}` | `previewForStaff` | SA, A, ACC | path `userId:Long` (ADMIN/SALES xodim); query `upToDate:String?` (def bugun) | `ApiResponse<BonusPenaltyPreviewDto>` | yo'q | **Payroll v2:** STAFF PENDING yozuvlari |
| GET | `/api/bonus-penalties/preview/student/{studentId}` | `previewForStudent` (`:66-76`) | SA, A, ACC | path `studentId:Long`; query `upToDate:String?` | `ApiResponse<BonusPenaltyPreviewDto>` | yo'q | To'lov formasida ishlatiladi (TAXMIN) |
| GET | `/api/bonus-penalties/{id}` | `getById` (`:78-81`) | SA, A, ACC | path `id` | `ApiResponse<BonusPenaltyDto>` | yo'q | |
| POST | `/api/bonus-penalties` | `create` (`:83-88`) | SA, A, ACC | body `BonusPenaltyCreateDto` (`@Valid`) | `ApiResponse<BonusPenaltyDto>`, **201**, `"Yozuv yaratildi"` | yo'q | status=PENDING; `effectiveDate` null → bugun |
| PUT | `/api/bonus-penalties/{id}` | `update` (`:90-96`) | SA, A, ACC | body `BonusPenaltyCreateDto` | `ApiResponse<BonusPenaltyDto>`, `"Yozuv yangilandi"` | yo'q | Faqat PENDING, aks holda 400 (`BonusPenaltyService.java:235-240`) |
| PATCH | `/api/bonus-penalties/{id}/cancel` | `cancel` (`:98-102`) | SA, A, ACC | — (body yo'q) | `ApiResponse<BonusPenaltyDto>`, `"Yozuv bekor qilindi"` | yo'q | Faqat PENDING |
| DELETE | `/api/bonus-penalties/{id}` | `delete` (`:104-108`) | **SA, A** (ACC URL darajasida 403) | path `id` | `ApiResponse<Void>`, `"Yozuv o'chirildi"` | yo'q | Faqat PENDING; hard delete |
| GET | `/api/bonus-penalties/teacher/{teacherId}` | `getByTeacher` (`:110-113`) | SA, A, ACC | path `teacherId` | `ApiResponse<List<BonusPenaltyDto>>` | yo'q; `effectiveDate DESC` | |

**`BonusPenaltyCreateDto`** (`dto/request/BonusPenaltyCreateDto.java`): `kind: BonusPenaltyKind` — `@NotNull`; `targetType: BonusTargetType` (`STUDENT`/`TEACHER`/**`STAFF`**) — `@NotNull`; `studentId: Long` (STUDENT uchun majburiy); `teacherId: Long` (TEACHER uchun majburiy); **`userId: Long`** (STAFF uchun majburiy, roli ADMIN/SALES_MANAGER — aks holda 400 `bonus.staff.userRequired` / `bonus.staff.roleInvalid`); `amount: BigDecimal` [PUL] — `@NotNull @DecimalMin("0.01")` (`:20-22`), doim musbat (belgi `kind` dan); `reason: String`; `effectiveDate: LocalDate`.

**`BonusPenaltyDto`** (`dto/response/BonusPenaltyDto.java:19-36`): `id: Long`, `uuid: String`, `kind: BonusPenaltyKind`, `targetType: BonusTargetType`, `studentId: Long?`, `studentName`, `teacherId: Long?`, `teacherName`, `userId: Long?`, `userName` (STAFF), `appliedToPayrollId: Long?` (oylikka qo'llangan — tasdiqlashda), [PUL] `amount` (musbat), `reason`, `status: BonusPenaltyStatus`, `effectiveDate: LocalDate`, `createdAt: LocalDateTime`, `createdByName: String` (ism familiya), `targetName: String` (target turiga qarab), [PUL] `signedAmount` (PENALTY → manfiy, `BonusPenaltyService.java:397-402`).

**`BonusPenaltySummaryDto`** (`dto/response/BonusPenaltySummaryDto.java:14-18`): [PUL] `totalBonus`, [PUL] `totalPenalty`, `count: long`.
**`BonusPenaltyPreviewDto`** (`dto/response/BonusPenaltyPreviewDto.java:14-19`): [PUL] `totalBonus`, [PUL] `totalPenalty`, [PUL] `net`, `count: long`.

**Enumlar:** `BonusPenaltyKind` = `BONUS, PENALTY`; `BonusTargetType` = `STUDENT, TEACHER`; `BonusPenaltyStatus` = `PENDING, APPLIED, CANCELLED`.

---

### Fayllar — `controller/FileController.java`

- Base path: `/api/files` (`FileController.java:23`). Class-level `@PreAuthorize`: yo'q.
- SecurityConfig: `GET /api/files/**` → **permitAll** (`SecurityConfig.java:85`); `POST /api/files/**` → authenticated (`:194`); DELETE → SA/A (`:196`, lekin endpoint yo'q).

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| POST | `/api/files/upload` | `uploadFile` (`FileController.java:29-50`) | har qanday autentifikatsiyalangan (`@PreAuthorize("isAuthenticated()")`, `:30`) | multipart, maydon nomi **`file`** (`:32`) | `ApiResponse<Map<String,String>>` `{url: "/api/files/<uuid><ext>", filename: "<uuid><ext>"}`, **200** (201 emas), `"Fayl yuklandi"` | yo'q | Faqat "rasm" (header bo'yicha) |
| GET | `/api/files/{filename}` | `getFile` (`:52-74`) | **OCHIQ (JWT siz)** | path `filename:String` (bitta segment) | `ResponseEntity<Resource>` — `Content-Type` = `Files.probeContentType` (yo'q → `application/octet-stream`), `Content-Disposition: inline; filename="..."` | yo'q | Topilmasa/har qanday xato → 404 body siz |

Upload tafsilotlari:
- Ruxsat: `file.getContentType()` `image/` bilan boshlanishi (`service/FileStorageService.java:40-43`) — **mijoz yuborgan header**, fayl mazmuni tekshirilmaydi. Bo'sh fayl → 400 (`:37-39`).
- Hajm: `MAX_BYTES = 4MB` (`FileStorageService.java:18`, `:44-46`) + Spring `max-file-size: 4MB`, `max-request-size: 8MB` (`src/main/resources/application.yml:6-8`). Oshsa → 400 `chat.upload.tooLarge` xabari (`GlobalExceptionHandler.java:91-95`).
- Kengaytma: original fayl nomidagi oxirgi `.` dan keyingi qism **cheklovsiz** olinadi; nuqta bo'lmasa `.jpg` (`FileController.java:35-37`). Saqlangan nom `UUID + ext` (`:38`).
- Saqlash joyi: `app.upload.dir` (default `/opt/crm/uploads`, `FileStorageService.java:30`; `application.yml:48-49`) — tekis papka, chat biriktirmalari ham shu yerda.
- Qaytgan URL — **nisbiy** `/api/files/<name>` (`FileStorageService.java:24`, `:77`); `app.base-url` (`getBaseUrl`, `:89-91`) hech qayerda ishlatilmaydi. Frontend o'zi `BASE_URL` qo'shadi (eski front `utils/fileUrl.js:14`).
- Path traversal: `resolveSafePath` `normalize()+startsWith` bilan himoyalangan (`FileStorageService.java:80-87`).
- Xatolik: har qanday exception → 400 `"Fayl yuklashda xatolik: " + e.getMessage()` (`FileController.java:44-49`) — ichki xabar sizib chiqadi.
- Fayl o'chirish endpointi YO'Q.

---

### Ichki chat (REST) — `controller/ChatController.java`

- Base path: `/api/chat` (`ChatController.java:42`). Class-level `@PreAuthorize`: yo'q (faqat `upload` da `isAuthenticated()`, `:174`).
- SecurityConfig: `/api/chat/**` → authenticated, rol cheklovisiz (`SecurityConfig.java:190-192`). Suhbatga kirish `ChatAccessService.requireParticipant` → a'zo bo'lmasa **403** (`service/ChatAccessService.java:66-70`). Joriy user topilmasa 403 (`:38-50`).
- `{id:\d+}` — regex bilan faqat raqamli id.

| METHOD | path | Controller#metod | Effektiv rollar | Request | Response | Pagination | Izoh |
|---|---|---|---|---|---|---|---|
| GET | `/api/chat/conversations` | `conversations` (`:52-56`) | istalgan auth | — | `ApiResponse<List<ConversationResponse>>` | yo'q (hammasi) | |
| GET | `/api/chat/conversations/{id}/messages` | `messages` (`:68-77`) | a'zo | path `id:Long`; query `before:Long?` (kursor — oldingi sahifaning eng eski xabar id si), `around:Long?` (xabar atrofidagi oyna), `size:Integer?` (def **50**, max **100**, `<=0` → 50; `service/ChatService.java:79-80`, `:408-413`) | `ApiResponse<List<ChatMessageResponse>>` — **yangi → eski** | **Kursor** (keyset), PageResponse emas; "last" belgisi yo'q — `size` dan kam kelsa tugagan (TAXMIN) | `before`+`around` birga → 400 (`ChatService.java:361-363`); `around` bu suhbatda bo'lmasa → 400 |
| GET | `/api/chat/conversations/{id}/messages/search` | `searchInConversation` (`:86-93`) | a'zo | path `id`; query `q:String?` (min 2 belgi, aks holda bo'sh ro'yxat) | `ApiResponse<List<ChatMessageResponse>>` | limit 20 (`ChatService.java:83`, `:490`) | Keyin `?around=<id>` bilan sakrash |
| GET | `/api/chat/search` | `search` (`:101-106`) | istalgan auth | query `q:String?` (min 2) | `ApiResponse<ChatSearchResponse>` | har bo'lim max 20 (`ChatService.java:437`) | `q` qisqa → `{conversations:[], messages:[]}` |
| GET | `/api/chat/presence` | `presence` (`:116-120`) | istalgan auth | — | `ApiResponse<List<PresenceResponse>>` | yo'q | Faqat suhbatdoshlar; keyin `/topic/presence` |
| POST | `/api/chat/conversations/direct` | `direct` (`:123-129`) | istalgan auth | body `DirectConversationRequest` (`@Valid`) | `ApiResponse<ConversationResponse>`, **200** (yangi yaratilsa ham) | yo'q | O'zi bilan → 400; nofaol user → 400 (`ChatService.java:525-556`) |
| POST | `/api/chat/conversations/group` | `group` (`:132-138`) | istalgan auth | body `GroupConversationRequest` (`@Valid`) | `ApiResponse<ConversationResponse>`, **201**, `"Guruh yaratildi"` | yo'q | Yaratuvchi avtomatik a'zo; boshqa a'zo bo'lmasa 400; user topilmasa 404 (`ChatService.java:576-606`) |
| PATCH | `/api/chat/conversations/{id}/pin` | `pin` (`:141-148`) | a'zo | body `ConversationPinRequest` (`@Valid`) | `ApiResponse<ConversationResponse>` | yo'q | Faqat joriy user uchun |
| GET | `/api/chat/users` | `users` (`:151-155`) | istalgan auth | — | `ApiResponse<List<ChatUserResponse>>` | yo'q | Barcha faol userlar (o'zidan tashqari), ism bo'yicha (`ChatService.java:626-634`) |
| POST | `/api/chat/upload` | `upload` (`:173-182`) | istalgan auth | `multipart/form-data` (`consumes`, `:173`): `file` **req**, `durationMs:Integer?`, `waveform:String?` | `ApiResponse<ChatUploadResponse>`, **200**, `"Fayl yuklandi"` | yo'q | Xabar yaratilmaydi — javob `/app/chat.send` `attachments[]` ga qo'yiladi |
| GET | `/api/chat/unread-count` | `unreadCount` (`:185-190`) | istalgan auth | — | `ApiResponse<UnreadCountResponse>` `{count: long}` | yo'q | |

Chat upload tafsilotlari (`service/ChatAttachmentService.java`):
- Ruxsat etilgan Content-Type (header, `;` dan keyingisi kesiladi, lowercase, `:216-224`): `image/*` (istalgan), `application/pdf`, `application/msword`, `…wordprocessingml.document`, `application/vnd.ms-excel`, `…spreadsheetml.sheet`, `application/zip`, `application/x-zip-compressed`, `text/plain` (`:51-60`); audio: `audio/webm`, `audio/ogg`, `audio/mpeg`, `audio/mp4`, `audio/wav` (`:69-75`). Boshqasi → 400 (`:138-149`).
- Audio uchun `durationMs` **majburiy**, `1..300000` ms (5 daqiqa, `entity/MessageAttachment.java:41`; `ChatAttachmentService.java:158-167`). `waveform` ixtiyoriy: vergul bilan ajratilgan butun sonlar `0..100`, max 50 ta (`MessageAttachment.java:44-45`; `ChatAttachmentService.java:182-209`). Audio bo'lmasa ikkalasi e'tiborsiz.
- Hajm: faqat Spring multipart 4MB (`application.yml:7`); `FileStorageService.save` hajmni TEKSHIRMAYDI (`FileStorageService.java:65-78`) — servis izohidagi "ikkinchi to'siq" (`ChatAttachmentService.java:92-94`) haqiqatga mos emas.
- Kengaytma: original nomdan, `<=10` belgi bo'lsa, lowercase; aks holda `.bin` (`:258-266`). Nom `UUID+ext`, ko'rsatiladigan `fileName` — yo'lsiz original nom, max 255 (`:242-256`).
- Rasm o'lchami `ImageIO` bilan (SVG/ba'zi WebP → null) (`:231-239`).
- Saqlash: `FileStorageService.save` → `app.upload.dir`, URL `/api/files/<uuid><ext>` — ya'ni **chat biriktirmalari ham JWT siz ochiq GET orqali olinadi**.

**`DirectConversationRequest`** (`dto/request/DirectConversationRequest.java:8-12`): `userId: Long` — `@NotNull`.
**`GroupConversationRequest`** (`dto/request/GroupConversationRequest.java:15-23`): `title: String` — `@NotBlank @Size(max=255)`; `userIds: List<Long>` — `@NotEmpty`.
**`ConversationPinRequest`** (`dto/request/ConversationPinRequest.java:8-12`): `pinned: Boolean` — `@NotNull`.

**`ConversationResponse`** (`dto/response/ConversationResponse.java:21-60`): `id: Long`, `type: ConversationType`, `title: String`, `photoUrl: String?`, `participants: List<ChatUserResponse>`, `lastMessageText: String?`, `lastMessageAt: LocalDateTime`, `lastMessageSenderId: Long?`, `lastMessageType: MessageType?`, `unreadCount: long`, `lastReadMessageId: Long?`, `peerLastReadMessageId: Long?` (GROUP da null), `isPinned: Boolean`, `isMuted: Boolean` (JSON kalitlari `isPinned`/`isMuted` — Lombok wrapper Boolean).

**`ChatMessageResponse`** (`dto/response/ChatMessageResponse.java:23-73`): `type: String` (doim `"MESSAGE"` — hodisa turi), `id: Long`, `uuid: UUID`, `conversationId: Long`, `conversationTitle: String` (**`@JsonInclude(NON_NULL)`**, faqat umumiy qidiruvda, `:42-43`), `senderId: Long`, `senderName`, `senderPhotoUrl`, `text: String?`, `messageType: MessageType`, `replyToId: Long?`, `clientId: String?`, `attachments: List<ChatAttachmentResponse>?` (o'chirilganda null), `replyTo: ChatReplyPreviewResponse?`, `createdAt`, `editedAt`, `deletedAt: LocalDateTime?`.
**`ChatReplyPreviewResponse`** (`dto/response/ChatReplyPreviewResponse.java:21-26`): `id: Long`, `senderName`, `text: String?`, `type: MessageType`.
**`ChatAttachmentResponse`** (`dto/response/ChatAttachmentResponse.java:10-28`): `id: Long`, `fileUrl`, `fileName`, `fileSize: Long`, `contentType`, `width/height: Integer?`, `durationMs: Integer?`, `waveform: String?`, `sortOrder: Integer`.
**`ChatUploadResponse`** (`dto/response/ChatUploadResponse.java:17-34`): `fileUrl: String`, `fileName: String`, `fileSize: Long`, `contentType: String`, `width/height: Integer?`, `durationMs: Integer?`, `waveform: String?`.
**`ChatSearchResponse`** (`dto/response/ChatSearchResponse.java:18-22`): `conversations: List<ConversationResponse>`, `messages: List<ChatMessageResponse>`.
**`ChatUserResponse`** (`dto/response/ChatUserResponse.java:21-33`): `id: Long`, `fullName`, `username`, `role: UserRole`, `photoUrl`, `online: boolean`, `lastSeenAt: LocalDateTime?`.
**`PresenceResponse`** (`dto/response/PresenceResponse.java:19-29`): `type: String` (doim `"PRESENCE"`), `userId: Long`, `online: boolean`, `lastSeenAt: LocalDateTime?`.
**`UnreadCountResponse`** (`dto/response/UnreadCountResponse.java:10-12`): `count: long`.

**Enumlar:** `MessageType` = `TEXT, IMAGE, FILE, VOICE, SYSTEM`; `ConversationType` = `DIRECT, GROUP` (`entity/enums/*.java`).

---


## 5. WebSocket (STOMP)

REST emas — to'liq tavsif (endpoint `/ws`, handshake `?token=`, `/app/chat.*` destination'lar, `/topic/conversation.{id}`, `/topic/presence`, `/user/queue/errors`, payload DTO'lari): [backend-audit.md §7](backend-audit.md).
