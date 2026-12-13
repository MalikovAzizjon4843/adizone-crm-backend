# Meta (Facebook/Instagram) Lead Ads — ruxsatlar va reklama atributsiyasi

> 2026-12-13, V98. Lid qaysi reklama (video) / to'plam / kampaniya orqali kelganini ko'rish uchun.
> **Token qiymatini hech qayerga (chat, tiket, log, fayl) yozmang.** Faqat prod `crm.env` dagi `META_SYSTEM_USER_TOKEN`.

## 1. Qaysi token nima uchun

| Token | Qayerdan | Ishlatilishi |
|---|---|---|
| System User tokeni | `META_SYSTEM_USER_TOKEN` (`meta.system-user-token`) | `GET /me/accounts` → sahifa tokeni; reklama creative (`/{ad_id}`), `/me/permissions`; lid nomlari sahifa tokeni bilan o'qilmasa — qayta urinish |
| Sahifa tokeni | System User tokenidan avtomatik (`/me/accounts`, 6 soat kesh) | Lid (`/{leadgen_id}`), formalar, webhook obunasi |

## 2. Kerakli ruxsatlar (System User → Generate token)

| Ruxsat | Nima uchun | Yo'q bo'lsa |
|---|---|---|
| `leads_retrieval` | Lid ma'lumotlari va reklama ID lari | Lid umuman o'qilmaydi (event FAILED) |
| `pages_show_list` | Sahifa tokenini olish | Hech narsa ishlamaydi |
| `pages_read_engagement` | Sahifa obyektlari (formalar, lidlar) | Formalar sinxroni / lidlar xato |
| `pages_manage_ads` | Meta Lead Ads talabi (lid formalari) | Formalar / lidlar xato |
| `pages_manage_metadata` | Webhook obunasi (`POST /{page}/subscribed_apps`) | Yangi lidlar webhook bilan kelmaydi |
| `ads_read` | Reklama / to'plam / kampaniya **nomlari** va creative rasmi | Faqat ID lar saqlanadi (`IDS_ONLY`), nomlar bo'sh |

Qo'shimcha: System User reklama hisobiga (Ad Account) **kamida "View performance"** huquqi bilan biriktirilgan
bo'lishi kerak (Business Settings → Users → System users → Add assets → Ad accounts). Aks holda `ads_read` berilgan
bo'lsa ham nomlar o'qilmaydi (xato 10 / 200).

## 3. Tekshirish

1. `GET /api/admin/meta/permissions` (SUPER_ADMIN) — har ruxsat: `granted` / `declined` / `missing`,
   `canReadLeads`, `canReadAdNames`. Token javobga chiqmaydi.
2. `ads_read` yo'q bo'lsa: token yangidan generatsiya qilinadi (ruxsat belgilangan holda), `crm.env` yangilanadi,
   ilova qayta ishga tushiriladi.

## 4. Mavjud lidlarni to'ldirish (backfill)

1. `POST /api/admin/meta/backfill-ad-attribution` — standart `dryRun=true`: Graph o'qiladi, bazaga hech narsa
   yozilmaydi; hisobot: `updated` (nomlar bilan) / `noPermission` (faqat ID) / `notFound` / `errors`,
   `stoppedByRateLimit`, `remaining`.
2. Hisobot to'g'ri bo'lsa — `?dryRun=false`. Bir chaqiruvda ko'pi bilan 500 lid (`limit` yoki
   `meta.attribution-backfill-limit`); `remaining > 0` bo'lsa yana chaqiring.
3. Standart `onlyMissing=true` — `FULL` va `NOT_FOUND` lidlar qayta so'ralmaydi. `ads_read` keyin berilgan bo'lsa,
   `IDS_ONLY` lidlar uchun "ruxsat yo'q" keshi 24 soat (`meta.attribution-negative-cache-hours`) turadi —
   shoshilinch bo'lsa `meta_ads` dagi `names_status = 'NO_PERMISSION'` qatorlarni o'chirib, backfill qayta.

Chegara (xato 4/17/32/613/80000+): har so'rov 2 s × 2ⁿ kutib 3 marta qayta uriniladi
(`meta.attribution-backoff-ms`, `meta.attribution-max-retries`); tugamasa backfill to'xtaydi va qolganini
`remaining` da ko'rsatadi — bir soatdan keyin qayta chaqiring.
