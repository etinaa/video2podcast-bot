package com.video2podcast.media;

import com.video2podcast.job.JobFailure;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/** The only seam to the operating system; tests and the functional harness replace it. */
public interface ProcessRunner {

  /** As {@code run(args, timeout, () -> null)}. */
  default ProcessResult run(List<String> args, Duration timeout) {
    return run(args, timeout, () -> null);
  }

  /**
   * Runs {@code args[0]} with {@code args[1..]} (no shell) and waits at most {@code timeout}. A
   * non-zero exit is reported in the result, not thrown. While the process runs, {@code watchdog}
   * is called about every 250 ms on the calling thread; a non-null result is thrown after the whole
   * process tree was killed and the streams were closed (the cleanup of a timeout). The watchdog is
   * not called after the process ended. If it throws a RuntimeException the run is stopped the same
   * way and the call fails with {@code FAILED}.
   *
   * @throws JobFailure {@code TIMEOUT} when the process had to be killed, {@code FAILED} when it
   *     cannot start, the thread is interrupted or the watchdog threw, else the failure the
   *     watchdog returned
   */
  ProcessResult run(List<String> args, Duration timeout, Supplier<JobFailure> watchdog);
}
