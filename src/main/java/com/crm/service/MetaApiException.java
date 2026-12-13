package com.crm.service;

/**
 * Graph API qaytargan xato yoki unga bora olmaslik.
 *
 * <p>{@link #code} — Meta ning {@code error.code} qiymati. Kod bo'yicha
 * qaror qabul qilinadigan yagona holat: <b>190</b> (token yaroqsiz) —
 * unda sahifa tokeni keshi tozalanadi va keyingi siklda qaytadan olinadi.
 */
public class MetaApiException extends RuntimeException {

    /** Token yaroqsiz / muddati tugagan / huquq olib tashlangan. */
    public static final int CODE_INVALID_TOKEN = 190;

    private final int code;
    private final int httpStatus;
    private final int subcode;

    public MetaApiException(String message, int code, int httpStatus) {
        this(message, code, httpStatus, 0);
    }

    public MetaApiException(String message, int code, int httpStatus, int subcode) {
        super(message);
        this.code = code;
        this.httpStatus = httpStatus;
        this.subcode = subcode;
    }

    public MetaApiException(String message, Throwable cause) {
        super(message, cause);
        this.code = 0;
        this.httpStatus = 0;
        this.subcode = 0;
    }

    public int getSubcode() {
        return subcode;
    }

    /**
     * Ruxsat yetmaydi: {@code 10} (permission denied), {@code 200–299} (aniq ruxsat yo'q, masalan {@code ads_read}).
     * Lidni o'qish mumkin, lekin reklama nomlarini emas — shu holda faqat ID lar saqlanadi.
     */
    public boolean isPermission() {
        return code == 10 || (code >= 200 && code <= 299);
    }

    /**
     * So'rovlar chegarasi: {@code 4} (ilova), {@code 17} (foydalanuvchi), {@code 32} (sahifa), {@code 613},
     * {@code 80000–80014} (biznes / Ads API). Kutib qayta urinish kerak.
     */
    public boolean isRateLimit() {
        return code == 4 || code == 17 || code == 32 || code == 613 || (code >= 80000 && code <= 80014);
    }

    /** Obyekt yo'q (o'chirilgan lid / reklama): {@code 100} + subcode {@code 33}, yoki {@code 803}. */
    public boolean isNotFound() {
        return (code == 100 && subcode == 33) || code == 803;
    }

    public int getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public boolean isInvalidToken() {
        return code == CODE_INVALID_TOKEN;
    }
}
