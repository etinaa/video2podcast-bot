package com.video2podcast.bot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.video2podcast.job.DeferredJobs;
import com.video2podcast.job.DeferredJobsException;
import com.video2podcast.job.JobFailure;
import com.video2podcast.job.JobProgress;
import com.video2podcast.job.JobQueue;
import com.video2podcast.job.JobRequest;
import com.video2podcast.job.PipelineService;
import com.video2podcast.media.UrlValidator;
import com.video2podcast.support.MutableClock;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class UrlMessageHandlerTest {

  private static final String URL = "https://videos.example/v";
  private static final Sender SENDER = new Sender(7, 555, "ann", "Ann");
  private static final Instant NOW = Instant.parse("2026-11-19T10:00:00Z");
  private static final String UNSUPPORTED = "This link is not a supported video.";
  private static final String FAILED = "Could not process this video. Please try again later.";

  private final ThreadSafeGateway gateway = new ThreadSafeGateway();
  private final JobQueue queue = new JobQueue(Duration.ofMillis(100));
  private final PipelineService pipeline = mock(PipelineService.class);
  private final DeferredJobs deferred = mock(DeferredJobs.class);
  private final UrlMessageHandler handler =
      new UrlMessageHandler(
          gateway, new UrlValidator(), queue, pipeline, deferred, new MutableClock(NOW));

  /** The gateway is called from the worker and from the completion thread. */
  private static class ThreadSafeGateway implements TelegramGateway {
    final List<String> calls = new CopyOnWriteArrayList<>();
    final List<RecordingGateway.Sent> sent = new CopyOnWriteArrayList<>();
    final List<RecordingGateway.Edit> edits = new CopyOnWriteArrayList<>();
    volatile boolean failSends;
    volatile boolean failEdits;
    volatile long editDelayMillis;
    volatile String rejectedText;
    volatile CountDownLatch blockSend;
    volatile boolean blocked;

    @Override
    public int sendMessage(long chatId, String html, List<InlineButton> buttons) {
      awaitBlock();
      if (failSends || html.equals(rejectedText)) {
        throw new TelegramGatewayException("down", null);
      }
      calls.add("send " + html);
      sent.add(new RecordingGateway.Sent(chatId, html, buttons));
      return 70 + sent.size();
    }

    @Override
    public void editMessage(long chatId, int messageId, String html, List<InlineButton> buttons) {
      if (editDelayMillis > 0) {
        try {
          Thread.sleep(editDelayMillis);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      if (failEdits) {
        throw new TelegramGatewayException("cannot edit", null);
      }
      calls.add("edit " + html);
      edits.add(new RecordingGateway.Edit(chatId, messageId, html, buttons));
    }

    private void awaitBlock() {
      CountDownLatch latch = blockSend;
      if (latch != null) {
        blocked = true;
        try {
          latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }

    @Override
    public void editButtons(long chatId, int messageId, List<InlineButton> buttons) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void sendDocument(long chatId, Path file, String fileName, String caption) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void sendAudio(
        long chatId,
        Path file,
        String fileName,
        String title,
        String performer,
        String caption,
        long duration) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void answerCallback(String callbackQueryId, String text) {
      throw new UnsupportedOperationException();
    }
  }

  @AfterEach
  void tearDown() {
    queue.close();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("condition not reached in 10 s");
      }
      Thread.sleep(5);
    }
  }

  @Test
  void aRejectedLinkGetsOneMessageAndNothingIsQueued() {
    handler.handle(SENDER, "http://localhost/video");

    assertThat(gateway.sent)
        .containsExactly(new RecordingGateway.Sent(555, UNSUPPORTED, List.of()));
    assertThat(gateway.edits).isEmpty();
    assertThat(queue.size()).isZero();
    verify(pipeline, never()).run(any(), any());
  }

  @Test
  void textThatIsNotALinkIsRejectedToo() {
    handler.handle(SENDER, "hello there");

    assertThat(gateway.calls).containsExactly("send " + UNSUPPORTED);
  }

  @Test
  void aRejectedLinkWhoseReplyCannotBeSentDoesNotThrow() {
    gateway.failSends = true;

    handler.handle(SENDER, "hello");

    assertThat(gateway.calls).isEmpty();
  }

  @Test
  void aSuccessfulJobShowsQueuedThenDone() throws Exception {
    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls).containsExactly("send Queued: position 1", "edit Done.");
    assertThat(gateway.sent.get(0).buttons()).isEmpty();
    assertThat(gateway.edits.get(0))
        .isEqualTo(new RecordingGateway.Edit(555, 71, "Done.", List.of()));
  }

  @Test
  void theJobGetsTheStrippedLinkTheSenderAndTheAcceptanceTime() throws Exception {
    handler.handle(SENDER, "  " + URL + " \n");

    await(() -> gateway.edits.size() == 1);
    ArgumentCaptor<JobRequest> request = ArgumentCaptor.forClass(JobRequest.class);
    verify(pipeline).run(request.capture(), any());
    assertThat(request.getValue().url()).isEqualTo(URL);
    assertThat(request.getValue().ownerUserId()).isEqualTo(7);
    assertThat(request.getValue().chatId()).isEqualTo(555);
    assertThat(request.getValue().createdAt()).isEqualTo(NOW);
    assertThat(request.getValue().jobId()).isNotBlank();
  }

  @Test
  void stageReportsEditTheStatusMessageBetweenQueuedAndDone() throws Exception {
    doAnswer(
            call -> {
              JobProgress progress = call.getArgument(1);
              progress.downloading();
              progress.transcribing(1, 1);
              progress.summarizing();
              return null;
            })
        .when(pipeline)
        .run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 4);
    assertThat(gateway.calls)
        .containsExactly(
            "send Queued: position 1",
            "edit Downloading…",
            "edit Transcribing 1/1…",
            "edit Summarizing…",
            "edit Done.");
    assertThat(gateway.edits).extracting(RecordingGateway.Edit::messageId).containsOnly(71);
  }

  @Test
  void aJobFailureIsSentBeforeTheFailedStatus() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.NO_SPEECH)).when(pipeline).run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls)
        .containsExactly(
            "send Queued: position 1", "send No speech was found in this video.", "edit Failed.");
  }

  @Test
  void aFailedJobIsLoggedOnceWithItsIdKindAndASanitizedCauseMessage() throws Exception {
    Logger logger = (Logger) LoggerFactory.getLogger(UrlMessageHandler.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      doThrow(
              JobFailure.of(
                  JobFailure.Kind.FAILED,
                  new IllegalStateException(
                      "bad /secret/path at https://x.y/z\nsecond line C:\\dir\\f")))
          .when(pipeline)
          .run(any(), any());

      handler.handle(SENDER, URL);

      await(() -> gateway.edits.size() == 1);
    } finally {
      logger.detachAppender(appender);
    }
    ArgumentCaptor<JobRequest> request = ArgumentCaptor.forClass(JobRequest.class);
    verify(pipeline).run(request.capture(), any());
    assertThat(appender.list)
        .filteredOn(e -> e.getLevel() == Level.WARN)
        .extracting(ILoggingEvent::getFormattedMessage)
        .filteredOn(m -> m.startsWith("Job " + request.getValue().jobId() + " "))
        .containsExactly(
            "Job "
                + request.getValue().jobId()
                + " failed: FAILED (cause: IllegalStateException: bad <redacted> at <redacted>)");
  }

  @Test
  void aLongCauseMessageIsCutAndABlankOneIsLeftOut() throws Exception {
    Logger logger = (Logger) LoggerFactory.getLogger(UrlMessageHandler.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      doThrow(JobFailure.of(JobFailure.Kind.FAILED, new IllegalStateException("x".repeat(500))))
          .doThrow(JobFailure.of(JobFailure.Kind.FAILED, new IllegalStateException("  ")))
          .when(pipeline)
          .run(any(), any());

      handler.handle(SENDER, URL);
      await(() -> gateway.edits.size() == 1);
      handler.handle(SENDER, URL);
      await(() -> gateway.edits.size() == 2);
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .anyMatch(m -> m.endsWith("(cause: IllegalStateException: " + "x".repeat(200) + "...)"))
        .anyMatch(m -> m.endsWith("(cause: IllegalStateException)"));
  }

  @Test
  void aFailureWithoutACauseIsLoggedAsSuch() throws Exception {
    Logger logger = (Logger) LoggerFactory.getLogger(UrlMessageHandler.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      doThrow(JobFailure.of(JobFailure.Kind.NO_SPEECH)).when(pipeline).run(any(), any());

      handler.handle(SENDER, URL);

      await(() -> gateway.edits.size() == 1);
    } finally {
      logger.detachAppender(appender);
    }
    assertThat(appender.list)
        .extracting(ILoggingEvent::getFormattedMessage)
        .anyMatch(m -> m.endsWith(" failed: NO_SPEECH (cause: none)"));
  }

  @Test
  void theFailureMessageIsHtmlEscaped() throws Exception {
    doThrow(new JobFailure(JobFailure.Kind.FAILED, "a <b> & c")).when(pipeline).run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.sent.get(1).html()).isEqualTo("a &lt;b&gt; &amp; c");
  }

  @Test
  void anUnexpectedExceptionIsReportedAsTheGenericFailure() throws Exception {
    doThrow(new IllegalStateException("secret path /tmp/x")).when(pipeline).run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls)
        .containsExactly("send Queued: position 1", "send " + FAILED, "edit Failed.");
  }

  @Test
  void theJobHasLeftTheQueueWhenTheFinalStatusIsEdited() throws Exception {
    AtomicBoolean queueEmptyAtDone = new AtomicBoolean();
    TelegramGateway watching =
        new ThreadSafeGateway() {
          @Override
          public void editMessage(long chatId, int id, String html, List<InlineButton> buttons) {
            queueEmptyAtDone.set(queue.size() == 0);
            super.editMessage(chatId, id, html, buttons);
          }
        };
    UrlMessageHandler other =
        new UrlMessageHandler(
            watching, new UrlValidator(), queue, pipeline, deferred, new MutableClock(NOW));

    other.handle(SENDER, URL);

    await(() -> !((ThreadSafeGateway) watching).edits.isEmpty());
    assertThat(queueEmptyAtDone).isTrue();
  }

  @Test
  void aSecondLinkWhileTheFirstRunsShowsPosition2() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            call -> {
              release.await(10, TimeUnit.SECONDS);
              return null;
            })
        .when(pipeline)
        .run(any(), any());

    handler.handle(SENDER, URL);
    handler.handle(SENDER, URL + "2");
    release.countDown();

    await(() -> gateway.edits.size() == 2);
    assertThat(gateway.sent)
        .extracting(RecordingGateway.Sent::html)
        .containsExactly("Queued: position 1", "Queued: position 2");
  }

  @Test
  void aFailedQueuedMessageStopsTheJobWithoutRunningItOrSayingAnything() throws Exception {
    gateway.failSends = true;

    handler.handle(SENDER, URL);

    await(() -> queue.size() == 0);
    verify(pipeline, never()).run(any(), any());
    assertThat(gateway.calls).isEmpty();
  }

  @Test
  void aRejectedQueuedMessageBehindARunningJobDoesNotInflateTheNextPosition() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            call -> {
              started.countDown();
              release.await(30, TimeUnit.SECONDS);
              return null;
            })
        .doNothing()
        .when(pipeline)
        .run(any(), any());
    try {
      handler.handle(SENDER, URL);
      assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
      gateway.rejectedText = "Queued: position 2";

      handler.handle(SENDER, URL);

      assertThat(queue.size()).isEqualTo(1);
      gateway.rejectedText = null;
      handler.handle(SENDER, URL);
      assertThat(gateway.calls)
          .containsExactly("send Queued: position 1", "send Queued: position 2");
      assertThat(gateway.calls).doesNotContain("send " + FAILED);
    } finally {
      release.countDown();
    }
    await(() -> gateway.edits.size() == 2);
    verify(pipeline, org.mockito.Mockito.times(2)).run(any(), any());
  }

  @Test
  void aRejectedQueuedMessageOnAnIdleQueueLeavesTheNextPositionAtOne() throws Exception {
    gateway.rejectedText = "Queued: position 1";
    handler.handle(SENDER, URL);
    gateway.rejectedText = null;

    handler.handle(SENDER, URL);

    assertThat(gateway.calls).contains("send Queued: position 1");
    assertThat(gateway.sent)
        .extracting(RecordingGateway.Sent::html)
        .containsExactly("Queued: position 1");
    await(() -> gateway.edits.size() == 1);
    verify(pipeline).run(any(), any());
  }

  @Test
  void theNextJobStillRunsAfterAFailedQueuedMessage() throws Exception {
    gateway.failSends = true;
    handler.handle(SENDER, URL);
    await(() -> queue.size() == 0);
    gateway.failSends = false;

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    verify(pipeline).run(any(), any());
  }

  @Test
  void aFailedFinalEditIsSwallowedAndTheQueueIsFree() throws Exception {
    gateway.failEdits = true;

    handler.handle(SENDER, URL);

    await(() -> queue.size() == 0);
    verify(pipeline).run(any(), any());
    gateway.failEdits = false;
    handler.handle(SENDER, URL);
    await(() -> gateway.edits.size() == 1);
  }

  @Test
  void aRejectedFailureMessageIsSwallowedAndFailedIsStillShown() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.FAILED)).doNothing().when(pipeline).run(any(), any());
    gateway.rejectedText = FAILED;

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls).containsExactly("send Queued: position 1", "edit Failed.");
    handler.handle(SENDER, URL);
    await(() -> gateway.edits.size() == 2);
    assertThat(gateway.edits.get(1).html()).isEqualTo("Done.");
  }

  @Test
  void aJobCancelledWhileRunningIsReportedAsTheGenericFailure() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    doAnswer(
            call -> {
              started.countDown();
              awaitUninterruptibly(release);
              return null;
            })
        .when(pipeline)
        .run(any(), any());
    handler.handle(SENDER, URL);
    started.await(10, TimeUnit.SECONDS);

    queue.close();

    await(() -> gateway.edits.size() == 1);
    release.countDown();
    assertThat(gateway.calls)
        .containsExactly("send Queued: position 1", "send " + FAILED, "edit Failed.");
  }

  private static void awaitUninterruptibly(CountDownLatch latch) {
    boolean interrupted = false;
    while (latch.getCount() > 0) {
      try {
        latch.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        interrupted = true;
      }
    }
    if (interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void aClosedQueueGetsTheGenericFailureAndNoStatusMessage() {
    queue.close();

    handler.handle(SENDER, URL);

    assertThat(gateway.calls).containsExactly("send " + FAILED);
  }

  @Test
  void aStatusMessageThatNeverArrivesStopsTheJobAndReportsAFailure() throws Exception {
    JobQueue shortQueue = new JobQueue(Duration.ofMillis(100));
    UrlMessageHandler impatient =
        new UrlMessageHandler(
            gateway,
            new UrlValidator(),
            shortQueue,
            pipeline,
            deferred,
            new MutableClock(NOW),
            Duration.ofMillis(50));
    CountDownLatch slowSend = new CountDownLatch(1);
    gateway.blockSend = slowSend;
    Thread sender = Thread.ofVirtual().start(() -> impatient.handle(SENDER, URL));
    await(() -> gateway.blocked);
    Thread.sleep(1000); // 20x the status wait; a longer sleep cannot fail the test
    gateway.blockSend = null;
    slowSend.countDown();
    sender.join(10_000);

    await(() -> gateway.edits.size() == 1);
    verify(pipeline, never()).run(any(), any());
    assertThat(gateway.calls).contains("send " + FAILED, "edit Failed.");
    shortQueue.close();
  }

  @Test
  void aWorkerStoppedWhileWaitingForTheStatusMessageDoesNotRunTheJob() throws Exception {
    JobQueue closing = new JobQueue(Duration.ofMillis(100));
    UrlMessageHandler other =
        new UrlMessageHandler(
            gateway, new UrlValidator(), closing, pipeline, deferred, new MutableClock(NOW));
    CountDownLatch slowSend = new CountDownLatch(1);
    gateway.blockSend = slowSend;
    Thread sender = Thread.ofVirtual().start(() -> other.handle(SENDER, URL));
    await(() -> closing.size() == 1);
    Thread.sleep(100);
    closing.close();
    gateway.blockSend = null;
    slowSend.countDown();
    sender.join(10_000);

    await(() -> gateway.edits.size() == 1);
    verify(pipeline, never()).run(any(), any());
    assertThat(gateway.calls).contains("send " + FAILED, "edit Failed.");
  }

  @Test
  void anOutageParksTheJobAndOnlyEditsTheStatusMessage() throws Exception {
    for (JobFailure.Kind kind :
        List.of(JobFailure.Kind.SERVICE_UNREACHABLE, JobFailure.Kind.SUMMARY_UNREACHABLE)) {
      gateway.calls.clear();
      gateway.edits.clear();
      doThrow(JobFailure.of(kind)).when(pipeline).run(any(), any());

      handler.handle(SENDER, URL);

      await(() -> gateway.edits.size() == 1);
      assertThat(gateway.calls)
          .containsExactly(
              "send Queued: position 1",
              "edit Service temporarily unavailable. We will send the result after it recovers.");
    }
    ArgumentCaptor<JobRequest> request = ArgumentCaptor.forClass(JobRequest.class);
    verify(deferred, org.mockito.Mockito.times(2))
        .park(request.capture(), org.mockito.ArgumentMatchers.anyInt());
    assertThat(request.getValue().url()).isEqualTo(URL);
    assertThat(request.getValue().ownerUserId()).isEqualTo(7);
    assertThat(request.getValue().chatId()).isEqualTo(555);
  }

  @Test
  void aBotCheckParksTheJobWithItsOwnStatusText() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.BOT_CHECK)).when(pipeline).run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls)
        .containsExactly(
            "send Queued: position 1",
            "edit YouTube temporarily refused the download. I will try again later.");
    verify(deferred).park(any(), org.mockito.ArgumentMatchers.anyInt());
  }

  @Test
  void aBotCheckThatCannotBeParkedIsReportedAsAFailure() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.BOT_CHECK)).when(pipeline).run(any(), any());
    doThrow(new DeferredJobsException("disk", null))
        .when(deferred)
        .park(any(), org.mockito.ArgumentMatchers.anyInt());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls)
        .containsExactly(
            "send Queued: position 1",
            "send YouTube temporarily refused the download. Please try again later.",
            "edit Failed.");
  }

  @Test
  void anOutageThatCannotBeParkedIsReportedAsAFailure() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.SERVICE_UNREACHABLE)).when(pipeline).run(any(), any());
    doThrow(new DeferredJobsException("disk", null))
        .when(deferred)
        .park(any(), org.mockito.ArgumentMatchers.anyInt());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    assertThat(gateway.calls)
        .containsExactly(
            "send Queued: position 1",
            "send The transcription server is unreachable.",
            "edit Failed.");
  }

  @Test
  void aFailureThatIsNotAnOutageIsNotParked() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.PRIVATE)).when(pipeline).run(any(), any());

    handler.handle(SENDER, URL);

    await(() -> gateway.edits.size() == 1);
    verify(deferred, never()).park(any(), org.mockito.ArgumentMatchers.anyInt());
  }

  @Test
  void theParkedStatusIsEditedBeforeAnyLaterTaskCanRetryTheEntry() throws Exception {
    doThrow(JobFailure.of(JobFailure.Kind.SERVICE_UNREACHABLE)).when(pipeline).run(any(), any());
    gateway.editDelayMillis = 200;
    List<String> seenByNextTask = new CopyOnWriteArrayList<>();

    handler.handle(SENDER, URL);
    // stands in for the retry of the parked entry, which runs on the same worker
    queue.submit(() -> seenByNextTask.addAll(gateway.calls)).get(10, TimeUnit.SECONDS);

    assertThat(seenByNextTask)
        .contains(
            "edit Service temporarily unavailable. We will send the result after it recovers.");
  }
}
