package com.crm.audit;

import com.crm.entity.AuditLog;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/** Audit yozish hovuzi: navbat chegaralangan, to'lsa — tashlanadi, hisoblanadi, chaqiruvchi kutmaydi. */
class AuditRecorderQueueTest {

    private static ObjectProvider<MeterRegistry> provider(MeterRegistry registry) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        if (registry != null) {
            factory.addBean("meterRegistry", registry);
        }
        return factory.getBeanProvider(MeterRegistry.class);
    }

    private static AuditProperties props(int core, int max, int queue) {
        AuditProperties p = new AuditProperties();
        p.setAsyncCoreThreads(core);
        p.setAsyncMaxThreads(max);
        p.setAsyncQueueCapacity(queue);
        return p;
    }

    @Test
    void queueFull_dropsWithoutBlocking_andCounts() throws Exception {
        AuditWriter writer = mock(AuditWriter.class);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        AtomicInteger written = new AtomicInteger();
        doAnswer(inv -> {
            started.countDown();
            release.await(10, TimeUnit.SECONDS);       // band oqimlar
            written.incrementAndGet();
            return null;
        }).when(writer).write(any());
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AuditRecorder recorder = new AuditRecorder(writer, props(1, 2, 3), provider(registry));
        try {
            long t0 = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                recorder.record(AuditLog.builder().action("UPDATE").build());
            }
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

            // 2 oqim band + 3 navbatda = 5 qabul, 15 tashlangan; chaqiruvchi kutmadi
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(elapsedMs).isLessThan(1000);
            assertThat(recorder.droppedCount()).isEqualTo(15);
            assertThat(registry.get(AuditRecorder.DROPPED_METRIC).counter().count()).isEqualTo(15.0);
            assertThat(registry.get("crm.audit.queue.size").gauge().value()).isEqualTo(3.0);

            release.countDown();
            long deadline = System.currentTimeMillis() + 5000;
            while (written.get() < 5 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(written.get()).isEqualTo(5);
        } finally {
            release.countDown();
            recorder.shutdown();
        }
    }

    @Test
    void writerError_andNoRegistry_neverThrows() throws Exception {
        AuditWriter writer = mock(AuditWriter.class);
        doThrow(new IllegalStateException("db")).when(writer).write(any());
        AuditRecorder recorder = new AuditRecorder(writer, props(2, 4, 10_000), provider(null));
        assertThatCode(() -> {
            recorder.record(AuditLog.builder().action("CREATE").build());
            recorder.record(null);
        }).doesNotThrowAnyException();
        recorder.shutdown();
        // To'xtatilgan hovuz — yozuv tashlanadi, istisno yo'q
        assertThatCode(() -> recorder.record(AuditLog.builder().action("CREATE").build())).doesNotThrowAnyException();
        assertThat(recorder.droppedCount()).isEqualTo(1);
    }
}
