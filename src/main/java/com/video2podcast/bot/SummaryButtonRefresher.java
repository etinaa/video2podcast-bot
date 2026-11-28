package com.video2podcast.bot;

import com.video2podcast.job.ButtonRefresher;
import com.video2podcast.job.FileKind;
import com.video2podcast.job.FileState;
import com.video2podcast.job.JobFile;
import com.video2podcast.job.JobRecord;
import com.video2podcast.job.JobStore;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shows the stored file states on the buttons of a job's summary message. Every edit is built from
 * the record loaded under the job's lock, and the lock is held until Telegram answers, so edits of
 * one job reach Telegram in the order of their loads and the last one matches the last stored
 * state.
 */
public class SummaryButtonRefresher implements ButtonRefresher {

  private static final Logger LOG = LoggerFactory.getLogger(SummaryButtonRefresher.class);
  private static final int STRIPES = 64;

  private final TelegramGateway gateway;
  private final JobStore store;
  private final ReentrantLock[] locks = new ReentrantLock[STRIPES];

  public SummaryButtonRefresher(TelegramGateway gateway, JobStore store) {
    this.gateway = gateway;
    this.store = store;
    for (int i = 0; i < STRIPES; i++) {
      locks[i] = new ReentrantLock();
    }
  }

  @Override
  public void refresh(JobRecord fallback) {
    String jobId = fallback.jobId();
    ReentrantLock lock = locks[Math.floorMod(jobId.hashCode(), STRIPES)];
    lock.lock();
    try {
      JobRecord job = current(fallback);
      if (job == null || job.summaryMessageId() == null) {
        return;
      }
      gateway.editButtons(
          job.chatId(),
          job.summaryMessageId(),
          Keyboards.delivery(jobId, state(job, FileKind.AUDIO), state(job, FileKind.TRANSCRIPT)));
    } catch (RuntimeException e) {
      LOG.warn("Could not update the buttons of job {}", jobId, e);
    } finally {
      lock.unlock();
    }
  }

  /** The stored job; the fallback only when the job is gone and the fallback is all terminal. */
  private JobRecord current(JobRecord fallback) {
    Optional<JobRecord> stored = store.load(fallback.jobId());
    if (stored.isPresent()) {
      return stored.get();
    }
    return allTerminal(fallback) ? fallback : null;
  }

  private static boolean allTerminal(JobRecord job) {
    return job.files().values().stream()
        .allMatch(file -> file.state() == FileState.SENT || file.state() == FileState.EXPIRED);
  }

  private static FileState state(JobRecord job, FileKind kind) {
    JobFile file = job.files().get(kind);
    return file == null ? FileState.AVAILABLE : file.state();
  }
}
