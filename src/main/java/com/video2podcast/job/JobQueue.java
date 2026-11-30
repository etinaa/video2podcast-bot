package com.video2podcast.job;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs tasks one at a time, in the order they were submitted. The local models are the bottleneck,
 * so summaries and deferred retries share this one worker. Deliveries run on {@link
 * DeliveryExecutor}. A task that throws is logged and does not stop the tasks behind it.
 */
public class JobQueue implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(JobQueue.class);
  private static final Duration DEFAULT_SHUTDOWN_WAIT = Duration.ofSeconds(30);

  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(task -> new Thread(task, "job-worker"));

  /**
   * Guards {@link #open} and {@link #counted}; held for a few field updates, never across a task.
   */
  private final Object lock = new Object();

  /** Every submission without a final outcome yet. */
  private final Map<CompletableFuture<Void>, Entry> open = new HashMap<>();

  private int counted;

  /** A submission's bookkeeping; guarded by {@link #lock}. */
  private static final class Entry {
    boolean running;
    boolean counted = true;
  }

  private final Duration shutdownWait;

  public JobQueue() {
    this(DEFAULT_SHUTDOWN_WAIT);
  }

  /** {@code shutdownWait} is how long {@link #close()} lets queued tasks finish. */
  public JobQueue(Duration shutdownWait) {
    this.shutdownWait = shutdownWait;
  }

  /**
   * Queues a task. The returned future completes when the task has run, exceptionally if it threw,
   * and is cancelled if the queue is stopped before the task could finish. When the queue completes
   * the future, the task has already stopped counting toward {@link #size()}, so a waiter or a
   * {@code whenComplete} callback sees the updated size.
   *
   * @throws RejectedExecutionException after {@link #close()}
   */
  public CompletableFuture<Void> submit(Runnable task) {
    CompletableFuture<Void> result = new CompletableFuture<>();
    synchronized (lock) {
      open.put(result, new Entry());
      counted++;
    }
    try {
      worker.execute(() -> run(task, result));
    } catch (RejectedExecutionException e) {
      synchronized (lock) {
        release(open.remove(result));
      }
      throw e;
    }
    return result;
  }

  /**
   * Releases the position of a submission nobody will wait for, such as a link whose "Queued"
   * message Telegram rejected. A task that has not started is removed and its future cancelled in
   * one step, so it never runs. A task that is running is neither cancelled nor interrupted: it
   * only stops counting in {@link #size()} and ends by itself. Dependents of the cancelled future
   * run under this queue's lock (it is reentrant): they must not block or wait for another thread
   * that needs the queue.
   *
   * @return true if this call released the submission; false if it was finished, cancelled by
   *     {@link #close()}, withdrawn before, or not submitted here
   */
  public boolean withdraw(CompletableFuture<Void> submission) {
    synchronized (lock) {
      Entry entry = open.get(submission);
      if (entry == null) {
        return false;
      }
      if (entry.running) {
        boolean released = entry.counted;
        release(entry);
        return released;
      }
      open.remove(submission);
      release(entry);
      submission.cancel(false);
      return true;
    }
  }

  /**
   * How many submissions will still do work, which is also the position a new task would get. A
   * withdrawn task and a finished one no longer count, and a task stops counting before the queue
   * completes its future.
   */
  public int size() {
    synchronized (lock) {
      return counted;
    }
  }

  /** Must be called under {@link #lock}. */
  private void release(Entry entry) {
    if (entry != null && entry.counted) {
      entry.counted = false;
      counted--;
    }
  }

  private void run(Runnable task, CompletableFuture<Void> result) {
    synchronized (lock) {
      Entry entry = open.get(result);
      if (entry == null) {
        // Withdrawn or cancelled by close(): that party already ended the future, complete nothing.
        return;
      }
      entry.running = true;
    }
    Throwable failure = new IllegalStateException("Queued task ended abnormally");
    try {
      if (!result.isDone()) {
        task.run();
        failure = null;
      }
    } catch (RuntimeException e) {
      LOG.error("Queued task failed", e);
      failure = e;
    } finally {
      // Leave the open map first, so size() is already correct when the future's waiters run.
      synchronized (lock) {
        release(open.remove(result));
      }
      // An Error skips both branches above and keeps the "abnormal" failure; the future must still
      // complete so nobody waits forever.
      if (failure == null) {
        result.complete(null);
      } else {
        result.completeExceptionally(failure);
      }
    }
  }

  /** Stops accepting tasks and waits for the queued ones to finish. */
  @Override
  public void close() {
    worker.shutdown();
    try {
      if (!worker.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
        LOG.warn("Job queue did not finish within {}, stopping it", shutdownWait);
        abandonUnfinished();
      } else {
        cancelUnfinished();
      }
    } catch (InterruptedException e) {
      abandonUnfinished();
      Thread.currentThread().interrupt();
    }
  }

  /**
   * Interrupts the running task and drops the waiting ones. Their futures are cancelled, so nothing
   * that waits for a result hangs, and they stop counting toward {@link #size()}.
   */
  private void abandonUnfinished() {
    // Cancel first: once the worker is interrupted a fast task could end and complete its future
    // with the interrupt's exception before the cancel, and the future must read "stopped".
    cancelUnfinished();
    worker.shutdownNow();
  }

  /** Cancels every future that still has no outcome, a withdrawn running one included. */
  private void cancelUnfinished() {
    synchronized (lock) {
      // Copy first: a dependent of a cancelled future may call back into this queue.
      List<CompletableFuture<Void>> unfinished = new ArrayList<>(open.keySet());
      open.values().forEach(this::release);
      open.clear();
      unfinished.forEach(result -> result.cancel(false));
    }
  }
}
