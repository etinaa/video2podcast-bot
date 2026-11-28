package com.video2podcast.job;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs file deliveries (audio preparation, uploads) on their own small pool, apart from the
 * Telegram update thread and from {@link JobQueue}. Tasks start in submission order, at most {@code
 * threads} at once. A task that throws is logged and does not stop the pool.
 */
public class DeliveryExecutor implements AutoCloseable {

  /** Deliveries that may run at once, for all users. */
  public static final int THREADS = 2;

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryExecutor.class);
  private static final Duration DEFAULT_SHUTDOWN_WAIT = Duration.ofSeconds(30);

  private final ExecutorService pool;
  private final AtomicInteger open = new AtomicInteger();
  private final Duration shutdownWait;

  public DeliveryExecutor() {
    this(THREADS, DEFAULT_SHUTDOWN_WAIT);
  }

  /**
   * @throws IllegalArgumentException if {@code threads} is below 1 (from the thread pool)
   */
  public DeliveryExecutor(int threads, Duration shutdownWait) {
    AtomicInteger counter = new AtomicInteger();
    this.pool =
        Executors.newFixedThreadPool(
            threads,
            task -> {
              Thread thread = new Thread(task, "delivery-" + counter.incrementAndGet());
              thread.setDaemon(true);
              return thread;
            });
    this.shutdownWait = shutdownWait;
  }

  /**
   * Queues a task without blocking.
   *
   * @throws RejectedExecutionException after {@link #close()} began
   */
  public void submit(Runnable task) {
    open.incrementAndGet();
    try {
      pool.execute(() -> run(task));
    } catch (RejectedExecutionException e) {
      open.decrementAndGet();
      throw e;
    }
  }

  /** Tasks waiting or running. */
  public int size() {
    return open.get();
  }

  private void run(Runnable task) {
    try {
      task.run();
    } catch (RuntimeException e) {
      LOG.error("Delivery task failed", e);
    } finally {
      open.decrementAndGet();
    }
  }

  /** Stops accepting, waits for queued and running tasks, then interrupts and drops the rest. */
  @Override
  public void close() {
    pool.shutdown();
    try {
      if (!pool.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
        LOG.warn("Delivery executor did not finish within {}, stopping it", shutdownWait);
        drop();
      }
    } catch (InterruptedException e) {
      drop();
      Thread.currentThread().interrupt();
    }
  }

  /** Interrupts running tasks; the queued ones will never run, so they stop counting. */
  private void drop() {
    open.addAndGet(-pool.shutdownNow().size());
  }
}
