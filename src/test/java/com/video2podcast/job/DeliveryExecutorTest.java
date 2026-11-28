package com.video2podcast.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DeliveryExecutorTest {

  private final DeliveryExecutor executor = new DeliveryExecutor(2, Duration.ofMillis(200));

  @AfterEach
  void tearDown() {
    executor.close();
  }

  @Test
  void productionUsesTwoThreads() {
    assertThat(DeliveryExecutor.THREADS).isEqualTo(2);
    try (DeliveryExecutor production = new DeliveryExecutor()) {
      assertThat(production.size()).isZero();
    }
  }

  @Test
  void rejectsAThreadCountBelowOne() {
    assertThatThrownBy(() -> new DeliveryExecutor(0, Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void atMostTwoTasksRunAtOnceAndWaitingTasksStartInSubmissionOrder() throws Exception {
    int tasks = 5;
    AtomicInteger running = new AtomicInteger();
    AtomicInteger maxRunning = new AtomicInteger();
    CountDownLatch[] started = new CountDownLatch[tasks];
    CountDownLatch[] release = new CountDownLatch[tasks];
    for (int i = 0; i < tasks; i++) {
      started[i] = new CountDownLatch(1);
      release[i] = new CountDownLatch(1);
    }
    for (int i = 0; i < tasks; i++) {
      int id = i;
      executor.submit(() -> {
        maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
        started[id].countDown();
        await(release[id]);
        running.decrementAndGet();
      });
    }
    // The first two occupy both threads, in either order.
    assertThat(started[0].await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(started[1].await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(executor.size()).isEqualTo(tasks);
    assertThat(started[2].await(200, TimeUnit.MILLISECONDS)).isFalse();

    // Free one thread at a time: only the next task in line may start.
    release[1].countDown();
    assertThat(started[2].await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(started[3].await(200, TimeUnit.MILLISECONDS)).isFalse();
    release[0].countDown();
    assertThat(started[3].await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(started[4].await(200, TimeUnit.MILLISECONDS)).isFalse();
    release[2].countDown();
    assertThat(started[4].await(10, TimeUnit.SECONDS)).isTrue();
    release[3].countDown();
    release[4].countDown();

    assertThat(maxRunning).hasValue(2);
  }

  @Test
  void tasksDroppedByAnInterruptingCloseStopCounting() throws Exception {
    DeliveryExecutor small = new DeliveryExecutor(1, Duration.ofMillis(50));
    CountDownLatch started = new CountDownLatch(1);
    small.submit(() -> {
      started.countDown();
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
    small.submit(() -> {});
    small.submit(() -> {});
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(small.size()).isEqualTo(3);

    small.close();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (small.size() > 0 && System.nanoTime() < deadline) {
      sleep(5);
    }
    assertThat(small.size()).isZero();
  }

  @Test
  void tasksDroppedWhenTheClosingThreadIsInterruptedStopCounting() throws Exception {
    DeliveryExecutor small = new DeliveryExecutor(1, Duration.ofSeconds(30));
    CountDownLatch started = new CountDownLatch(1);
    small.submit(() -> {
      started.countDown();
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
    small.submit(() -> {});
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

    Thread.currentThread().interrupt();
    small.close();
    assertThat(Thread.interrupted()).isTrue();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (small.size() > 0 && System.nanoTime() < deadline) {
      sleep(5);
    }
    assertThat(small.size()).isZero();
  }

  @Test
  void submitDoesNotBlockWhileBothThreadsAreBusy() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch busy = new CountDownLatch(2);
    for (int i = 0; i < 2; i++) {
      executor.submit(() -> {
        busy.countDown();
        await(release);
      });
    }
    assertThat(busy.await(10, TimeUnit.SECONDS)).isTrue();

    executor.submit(() -> {});

    assertThat(executor.size()).isEqualTo(3);
    release.countDown();
  }

  @Test
  void aFailingTaskIsLoggedAndDoesNotStopThePool() throws Exception {
    CountDownLatch next = new CountDownLatch(1);

    for (int i = 0; i < 3; i++) {
      executor.submit(() -> {
        throw new IllegalStateException("boom");
      });
    }
    executor.submit(next::countDown);

    assertThat(next.await(10, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void tasksRunOnDaemonThreadsNamedDelivery() throws Exception {
    java.util.concurrent.atomic.AtomicReference<Thread> seen =
        new java.util.concurrent.atomic.AtomicReference<>();
    CountDownLatch done = new CountDownLatch(1);

    executor.submit(() -> {
      seen.set(Thread.currentThread());
      done.countDown();
    });

    assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(seen.get().getName()).startsWith("delivery-");
    assertThat(seen.get().isDaemon()).isTrue();
  }

  @Test
  void sizeDropsToZeroWhenTasksFinish() throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    executor.submit(done::countDown);
    assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();

    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (executor.size() > 0 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }

    assertThat(executor.size()).isZero();
  }

  @Test
  void submitAfterCloseIsRejectedAndDoesNotCount() {
    executor.close();

    assertThatThrownBy(() -> executor.submit(() -> {}))
        .isInstanceOf(RejectedExecutionException.class);
    assertThat(executor.size()).isZero();
  }

  @Test
  void closeWaitsForRunningTasksThatFinishInTime() throws Exception {
    DeliveryExecutor patient = new DeliveryExecutor(1, Duration.ofSeconds(10));
    CountDownLatch started = new CountDownLatch(1);
    AtomicInteger finished = new AtomicInteger();
    patient.submit(() -> {
      started.countDown();
      sleep(100);
      finished.incrementAndGet();
    });
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

    patient.close();

    assertThat(finished).hasValue(1);
  }

  @Test
  void closeInterruptsATaskThatOutlastsTheWait() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    executor.submit(() -> {
      started.countDown();
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException e) {
        interrupted.countDown();
      }
    });
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

    executor.close();

    assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
  }

  @Test
  void closeKeepsTheInterruptWhenTheCallerIsInterrupted() throws Exception {
    DeliveryExecutor slow = new DeliveryExecutor(1, Duration.ofSeconds(30));
    CountDownLatch started = new CountDownLatch(1);
    slow.submit(() -> {
      started.countDown();
      sleep(5_000);
    });
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

    Thread.currentThread().interrupt();
    slow.close();

    assertThat(Thread.interrupted()).isTrue();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await(10, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
