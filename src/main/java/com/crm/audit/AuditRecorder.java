package com.crm.audit;

import com.crm.entity.AuditLog;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Audit yozuvini saqlaydi — asosiy so'rov oqimidan TASHQARIDA, o'z chegaralangan oqim hovuzida.
 *
 * <p>Hovuz: {@code app.audit.async-core-threads} (2) … {@code async-max-threads} (4) oqim,
 * {@code async-queue-capacity} (10 000) o'rinli navbat. Navbat to'lsa yangi yozuv <b>tashlanadi</b>: so'rov
 * hech qachon kutmaydi va buzilmaydi; {@code crm.audit.records.dropped} hisoblagichi oshadi (actuator
 * {@code /actuator/metrics}) va WARN log yoziladi (≤ 1 marta / 10 s, faqat amal / obyekt turi — sirsiz).
 * Navbat hajmi — {@code crm.audit.queue.size} gauge.
 *
 * <p>Spring {@code Executor} bean'i EMAS — Boot'ning umumiy {@code applicationTaskExecutor} i va boshqa
 * {@code @Async} lar o'zgarmaydi. Saqlash {@link AuditWriter} da (REQUIRES_NEW).
 */
@Component
@Slf4j
public class AuditRecorder {

    static final String DROPPED_METRIC = "crm.audit.records.dropped";
    private static final long WARN_INTERVAL_MS = 10_000;

    private final AuditWriter writer;
    private final ThreadPoolExecutor executor;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong lastWarnAt = new AtomicLong();
    private final Counter droppedCounter;

    public AuditRecorder(AuditWriter writer, AuditProperties properties, ObjectProvider<MeterRegistry> registry) {
        this.writer = writer;
        int core = Math.max(properties.getAsyncCoreThreads(), 1);
        int max = Math.max(properties.getAsyncMaxThreads(), core);
        int capacity = Math.max(properties.getAsyncQueueCapacity(), 1);
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "audit-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.executor = new ThreadPoolExecutor(core, max, 60, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(capacity), factory, (r, ex) -> onDropped());
        MeterRegistry meters = registry.getIfAvailable();
        this.droppedCounter = meters != null
            ? Counter.builder(DROPPED_METRIC).description("Navbat to'lgani uchun tashlangan audit yozuvlari")
                .register(meters)
            : null;
        if (meters != null) {
            Gauge.builder("crm.audit.queue.size", executor, e -> e.getQueue().size())
                .description("Saqlanishini kutayotgan audit yozuvlari").register(meters);
        }
    }

    /** Navbatga qo'yadi va darhol qaytadi. Hech qachon istisno otmaydi va bloklamaydi. */
    public void record(AuditLog draft) {
        if (draft == null) {
            return;
        }
        try {
            executor.execute(() -> writer.write(draft));
        } catch (RejectedExecutionException e) {
            // To'xtatilgan hovuz (kontekst yopilmoqda) — yozuv tashlanadi
            onDropped();
        } catch (RuntimeException e) {
            log.warn("Audit yozuvi navbatga qo'yilmadi ({})", e.getClass().getSimpleName());
        }
    }

    /** Ilova ishga tushgandan beri tashlangan yozuvlar soni. */
    public long droppedCount() {
        return dropped.get();
    }

    private void onDropped() {
        long total = dropped.incrementAndGet();
        if (droppedCounter != null) {
            droppedCounter.increment();
        }
        long now = System.currentTimeMillis();
        long last = lastWarnAt.get();
        if (now - last >= WARN_INTERVAL_MS && lastWarnAt.compareAndSet(last, now)) {
            log.warn("Audit navbati to'ldi — yozuv tashlandi (jami tashlangan: {}, navbat: {}, faol oqim: {})",
                total, executor.getQueue().size(), executor.getActiveCount());
        }
    }

    /** Kontekst yopilganda navbatdagilarni yozib ulgurishga qisqa imkon. */
    @PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
