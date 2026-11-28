package com.video2podcast.support;

import com.video2podcast.job.DeliveryExecutor;

/** Runs every delivery on the calling thread, so a test sees its result right after the tap. */
public class InlineDeliveryExecutor extends DeliveryExecutor {

  @Override
  public void submit(Runnable task) {
    task.run();
  }
}
