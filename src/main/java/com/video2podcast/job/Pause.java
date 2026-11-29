package com.video2podcast.job;

import java.time.Duration;

/** A wait between two tries. A fake in tests spares them the real sleep. */
@FunctionalInterface
public interface Pause {

  void sleep(Duration duration) throws InterruptedException;
}
