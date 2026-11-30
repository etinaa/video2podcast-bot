package com.video2podcast.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class JobQueueTest {

  private final JobQueue queue = new JobQueue(Duration.ofMillis(200));

  @AfterEach
  void tearDown() {
    queue.close();
  }

  @Test
  void tasksRunInSubmissionOrderAndNeverAtTheSameTime() throws Exception {
    List<Integer> order = Collections.synchronizedList(new ArrayList<>());
    AtomicInteger running = new AtomicInteger();
    AtomicInteger maxRunning = new AtomicInteger();
    List<CompletableFuture<Void>> futures = new ArrayList<>();

    for (int i = 0; i < 10; i++) {
      int id = i;
      futures.add(
          queue.submit(() -> {
            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
            sleep(5);
            order.add(id);
            running.decrementAndGet();
          }));
    }
    CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);

    assertThat(order).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);
    assertThat(maxRunning).hasValue(1);
  }

  @Test
  void aFailingTaskDoesNotStopTheTasksBehindIt() throws Exception {
    CompletableFuture<Void> failing =
        queue.submit(() -> {
          throw new IllegalStateException("boom");
        });
    List<String> ran = Collections.synchronizedList(new ArrayList<>());

    queue.submit(() -> ran.add("after")).get(5, TimeUnit.SECONDS);

    assertThat(ran).containsExactly("after");
    assertThat(failing).isCompletedExceptionally();
    assertThatThrownBy(() -> failing.get(1, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasRootCauseMessage("boom");
  }

  @Test
  void sizeCountsWaitingAndRunningTasksUntilTheyFinish() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch started = new CountDownLatch(1);
    CompletableFuture<Void> first =
        queue.submit(() -> {
          started.countDown();
          await(release);
        });
    CompletableFuture<Void> second = queue.submit(() -> {});
    started.await(5, TimeUnit.SECONDS);

    assertThat(queue.size()).isEqualTo(2);

    release.countDown();
    first.get(5, TimeUnit.SECONDS);
    second.get(5, TimeUnit.SECONDS);
    assertThat(queue.size()).isZero();
  }

  @Test
  void sizeIsZeroInsideTheCallbackOfTheLastSucceededTask() throws Exception {
    AtomicInteger observed = new AtomicInteger(-1);
    AtomicReference<Object> callbackValue = new AtomicReference<>("unset");
    AtomicReference<Throwable> callbackError = new AtomicReference<>(new Throwable("unset"));
    CountDownLatch called = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    queue.submit(() -> await(release));
    CompletableFuture<Void> last = queue.submit(() -> {});
    last.whenComplete((value, error) -> {
      observed.set(queue.size());
      callbackValue.set(value);
      callbackError.set(error);
      called.countDown();
    });

    release.countDown();
    assertThat(called.await(5, TimeUnit.SECONDS)).isTrue();

    assertThat(last.get(5, TimeUnit.SECONDS)).isNull();
    assertThat(observed).hasValue(0);
    assertThat(callbackValue.get()).isNull();
    assertThat(callbackError.get()).isNull();
  }

  @Test
  void sizeIsZeroInsideTheCallbackOfTheLastFailedTask() throws Exception {
    IllegalStateException thrown = new IllegalStateException("boom");
    AtomicInteger observed = new AtomicInteger(-1);
    AtomicReference<Throwable> callbackError = new AtomicReference<>();
    CountDownLatch called = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    queue.submit(() -> await(release));
    CompletableFuture<Void> last =
        queue.submit(() -> {
          throw thrown;
        });
    last.whenComplete((value, error) -> {
      observed.set(queue.size());
      callbackError.set(error);
      called.countDown();
    });

    release.countDown();
    assertThat(called.await(5, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> last.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCause(thrown);
    assertThat(callbackError.get()).isSameAs(thrown);
    assertThat(observed).hasValue(0);
  }

  @Test
  void sizeIsZeroInsideTheCallbackOfTheLastTaskThatThrowsAnError() throws Exception {
    AtomicInteger observed = new AtomicInteger(-1);
    AtomicReference<Throwable> callbackError = new AtomicReference<>();
    CountDownLatch called = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    queue.submit(() -> await(release));
    CompletableFuture<Void> last =
        queue.submit(() -> {
          throw new AssertionError("boom");
        });
    last.whenComplete((value, error) -> {
      observed.set(queue.size());
      callbackError.set(error);
      called.countDown();
    });

    release.countDown();
    assertThat(called.await(5, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> last.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCauseInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Queued task ended abnormally");
    assertThat(observed).hasValue(0);
    assertThat(callbackError.get())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Queued task ended abnormally");
  }

  @Test
  void aCompletedTaskLeavesTheOtherWorkCounted() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    CountDownLatch secondStarted = new CountDownLatch(1);
    CompletableFuture<Void> first = queue.submit(() -> {});
    CompletableFuture<Void> second =
        queue.submit(() -> {
          secondStarted.countDown();
          await(release);
        });

    first.get(5, TimeUnit.SECONDS);
    assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(queue.size()).isEqualTo(1);

    release.countDown();
    second.get(5, TimeUnit.SECONDS);
    assertThat(queue.size()).isZero();
  }

  @Test
  void aRuntimeFailureIsLoggedOnceAsAnErrorWithTheOriginalThrowable() throws Exception {
    Logger logger = (Logger) LoggerFactory.getLogger(JobQueue.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      try (JobQueue other = new JobQueue(Duration.ofMillis(200))) {
        // Another queue's failure lands in the same logger, as a stray task of another test would.
        CompletableFuture<Void> foreign =
            other.submit(() -> {
              throw new IllegalStateException("foreign");
            });
        assertThatThrownBy(() -> foreign.get(5, TimeUnit.SECONDS))
            .isInstanceOf(ExecutionException.class);
      }
      IllegalStateException thrown = new IllegalStateException("boom");
      CompletableFuture<Void> failing =
          queue.submit(() -> {
            throw thrown;
          });
      assertThatThrownBy(() -> failing.get(5, TimeUnit.SECONDS))
          .isInstanceOf(ExecutionException.class);

      List<ILoggingEvent> errors =
          appender.list.stream()
              .filter(event -> event.getLevel() == Level.ERROR)
              .filter(event ->
                  event.getThrowableProxy() instanceof ThrowableProxy proxy
                      && proxy.getThrowable() == thrown)
              .toList();
      assertThat(errors).hasSize(1);
      assertThat(errors.get(0).getFormattedMessage()).isEqualTo("Queued task failed");
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  void aFailedTaskIsNoLongerCounted() throws Exception {
    CompletableFuture<Void> failing =
        queue.submit(() -> {
          throw new IllegalStateException("boom");
        });
    queue.submit(() -> {}).get(5, TimeUnit.SECONDS);

    assertThat(failing).isCompletedExceptionally();
    assertThat(queue.size()).isZero();
  }

  @Test
  void aTaskThatThrowsAnErrorCompletesItsFutureAndDoesNotStopTheQueue() throws Exception {
    CompletableFuture<Void> broken =
        queue.submit(() -> {
          throw new AssertionError("boom");
        });
    queue.submit(() -> {}).get(5, TimeUnit.SECONDS);

    assertThat(broken).isCompletedExceptionally();
    assertThat(queue.size()).isZero();
  }

  @Test
  void closeWaitsForQueuedTasksAndThenRefusesNewOnes() {
    List<String> ran = Collections.synchronizedList(new ArrayList<>());
    queue.submit(() -> ran.add(slow("one")));
    queue.submit(() -> ran.add("two"));

    queue.close();

    assertThat(ran).containsExactly("one", "two");
    assertThatThrownBy(() -> queue.submit(() -> {})).isInstanceOf(RejectedExecutionException.class);
    assertThat(queue.size()).isZero();
  }

  @Test
  void closeGivesUpOnATaskThatDoesNotFinishInTime() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CompletableFuture<Void> stuck =
        queue.submit(() -> {
          started.countDown();
          await(new CountDownLatch(1));
        });
    started.await(5, TimeUnit.SECONDS);

    queue.close();

    assertThat(stuck).isCancelled();
    assertThat(queue.size()).isZero();
  }

  @Test
  void closeCancelsTasksThatWereStillWaitingSoNobodyWaitsForeverAndTheCountIsRight()
      throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    List<String> ran = Collections.synchronizedList(new ArrayList<>());
    CompletableFuture<Void> stuck =
        queue.submit(() -> {
          started.countDown();
          await(new CountDownLatch(1));
        });
    CompletableFuture<Void> second = queue.submit(() -> ran.add("second"));
    CompletableFuture<Void> third = queue.submit(() -> ran.add("third"));
    started.await(5, TimeUnit.SECONDS);
    assertThat(queue.size()).isEqualTo(3);

    queue.close();

    assertThat(stuck).isCancelled();
    assertThat(second).isCancelled();
    assertThat(third).isCancelled();
    assertThat(queue.size()).isZero();
    assertThat(ran).isEmpty();
    assertThatThrownBy(() -> second.get(1, TimeUnit.SECONDS))
        .isInstanceOf(CancellationException.class);
  }

  @Test
  void theDefaultQueueRunsTasks() throws Exception {
    try (JobQueue defaults = new JobQueue()) {
      defaults.submit(() -> {}).get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void closeStopsATaskThatNeverFinishesWhenInterrupted() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CompletableFuture<Void> stuck =
        queue.submit(() -> {
          started.countDown();
          await(new CountDownLatch(1));
        });
    started.await(5, TimeUnit.SECONDS);
    Thread.currentThread().interrupt();

    queue.close();

    assertThat(Thread.interrupted()).isTrue();
    assertThat(stuck).isCancelled();
    assertThat(queue.size()).isZero();
  }

  @Test
  void anAbandoningCloseCancelsTheRunningTaskBeforeInterruptingIt() throws Exception {
    JobQueue closing = new JobQueue(Duration.ofMillis(50));
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    AtomicBoolean interruptedSeen = new AtomicBoolean();
    CompletableFuture<Void> running =
        closing.submit(() -> {
          started.countDown();
          try {
            new CountDownLatch(1).await();
          } catch (InterruptedException e) {
            interruptedSeen.set(true);
            interrupted.countDown();
          }
        });
    AtomicReference<Boolean> seenWhenFired = new AtomicReference<>();
    running.whenComplete((result, error) -> seenWhenFired.set(interruptedSeen.get()));
    await(started);

    closing.close();

    assertThat(seenWhenFired.get()).isFalse();
    assertThat(running).isCancelled();
    assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
    assertThat(running).isCancelled();
    assertThat(closing.size()).isZero();
  }

  /** Holds the worker in a first task until {@code release} is counted down. */
  private CompletableFuture<Void> hold(CountDownLatch started, CountDownLatch release) {
    return queue.submit(() -> {
      started.countDown();
      await(release);
    });
  }

  @Test
  void aWithdrawnQueuedTaskStopsCountingIsCancelledAndNeverRuns() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger ran = new AtomicInteger();
    hold(started, release);
    await(started);
    CompletableFuture<Void> second = queue.submit(ran::incrementAndGet);

    assertThat(queue.withdraw(second)).isTrue();

    assertThat(queue.size()).isEqualTo(1);
    assertThat(second).isCancelled();
    assertThat(queue.withdraw(second)).isFalse();
    assertThat(queue.size()).isEqualTo(1);
    release.countDown();
    queue.submit(() -> {}).get(10, TimeUnit.SECONDS);
    assertThat(ran).hasValue(0);
    assertThat(second).isCancelled();
    assertThat(queue.size()).isZero();
  }

  @Test
  void aWithdrawnRunningTaskStopsCountingButIsNotCancelledOrInterrupted() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicReference<Boolean> interrupted = new AtomicReference<>();
    CompletableFuture<Void> running =
        queue.submit(() -> {
          started.countDown();
          await(release);
          interrupted.set(Thread.currentThread().isInterrupted());
        });
    await(started);

    assertThat(queue.withdraw(running)).isTrue();

    assertThat(queue.size()).isZero();
    assertThat(running).isNotDone();
    assertThat(queue.withdraw(running)).isFalse();
    CompletableFuture<Void> next = queue.submit(() -> {});
    assertThat(queue.size()).isEqualTo(1);
    release.countDown();
    running.get(10, TimeUnit.SECONDS);
    next.get(10, TimeUnit.SECONDS);
    assertThat(interrupted.get()).isFalse();
    assertThat(running).isNotCancelled();
    assertThat(queue.size()).isZero();
  }

  @Test
  void withdrawingAFinishedAClosedOrAForeignSubmissionChangesNothing() throws Exception {
    CompletableFuture<Void> done = queue.submit(() -> {});
    done.get(10, TimeUnit.SECONDS);
    CompletableFuture<Void> foreign = new CompletableFuture<>();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> held = hold(started, release);
    await(started);

    assertThat(queue.withdraw(done)).isFalse();
    assertThat(queue.withdraw(foreign)).isFalse();
    assertThat(foreign).isNotDone();
    assertThat(queue.size()).isEqualTo(1);
    release.countDown();
    held.get(10, TimeUnit.SECONDS);
    queue.close();
    assertThat(queue.withdraw(done)).isFalse();
    assertThat(queue.size()).isZero();
  }

  @Test
  void aWithdrawnRunningTaskIsCancelledByAnAbandoningClose() throws Exception {
    JobQueue closing = new JobQueue(Duration.ofMillis(50));
    CountDownLatch started = new CountDownLatch(1);
    CompletableFuture<Void> running =
        closing.submit(() -> {
          started.countDown();
          sleep(60_000);
        });
    await(started);
    CompletableFuture<Void> waiting = closing.submit(() -> {});
    closing.withdraw(running);
    closing.withdraw(waiting);

    closing.close();

    assertThat(running).isCancelled();
    assertThat(waiting).isCancelled();
    assertThat(closing.size()).isZero();
    assertThat(closing.withdraw(running)).isFalse();
  }

  @Test
  void anAbandoningCloseForgetsAQueuedSubmissionThatWasNeverWithdrawn() throws Exception {
    JobQueue closing = new JobQueue(Duration.ofMillis(50));
    CountDownLatch started = new CountDownLatch(1);
    closing.submit(() -> {
      started.countDown();
      sleep(60_000);
    });
    await(started);
    CompletableFuture<Void> queued = closing.submit(() -> {});

    closing.close();

    assertThat(queued).isCancelled();
    assertThat(closing.withdraw(queued)).isFalse();
    assertThat(closing.size()).isZero();
  }

  @Test
  void aGracefulCloseAfterAWithdrawalLeavesNothingPending() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> first = hold(started, release);
    await(started);
    CompletableFuture<Void> second = queue.submit(() -> {});
    queue.withdraw(second);
    release.countDown();
    // The worker is idle when close() runs: the fixture's short shutdown wait cannot run out.
    first.get(10, TimeUnit.SECONDS);

    queue.close();

    assertThat(first).isCompleted();
    assertThat(second).isCancelled();
    assertThat(queue.size()).isZero();
    assertThat(queue.withdraw(second)).isFalse();
  }

  @Test
  void aDependentOfAWithdrawnFutureMayAskTheQueueWithoutDeadlock() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    hold(started, release);
    await(started);
    CompletableFuture<Void> second = queue.submit(() -> {});
    AtomicInteger sizeSeen = new AtomicInteger(-1);
    AtomicReference<CompletableFuture<Void>> resubmitted = new AtomicReference<>();
    second.whenComplete((result, error) -> {
      sizeSeen.set(queue.size());
      resubmitted.set(queue.submit(() -> {}));
    });

    assertThat(queue.withdraw(second)).isTrue();

    assertThat(sizeSeen).hasValue(1);
    release.countDown();
    resubmitted.get().get(10, TimeUnit.SECONDS);
  }

  private static String slow(String value) {
    sleep(50);
    return value;
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
