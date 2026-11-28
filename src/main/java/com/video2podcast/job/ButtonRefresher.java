package com.video2podcast.job;

/** Best effort: shows the current file states on the summary message buttons. Never throws. */
public interface ButtonRefresher {

  /**
   * Shows the stored file states of {@code fallback.jobId()}. Under a per-job lock that is held
   * until the edit returns, it loads the job now and builds the keyboard from that record. {@code
   * fallback} is used only when the job is gone and every file in it is SENT or EXPIRED; if the job
   * is gone and any file is AVAILABLE or SENDING, or the load fails, nothing is edited. Does
   * nothing when the record used has no summary message id.
   */
  void refresh(JobRecord fallback);
}
