package com.video2podcast.bot;

import static org.assertj.core.api.Assertions.assertThat;

import com.video2podcast.job.FileKind;
import com.video2podcast.job.FileState;
import com.video2podcast.job.JobFile;
import com.video2podcast.job.JobRecord;
import com.video2podcast.job.JobStore;
import com.video2podcast.job.JobStoreException;
import com.video2podcast.support.MutableClock;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SummaryButtonRefresherTest {

  private static final Instant T0 = Instant.parse("2026-11-21T12:00:00Z");
  private static final String ID = "job-1";

  @TempDir Path dir;

  private final RecordingGateway gateway = new RecordingGateway();
  private JobStore store;
  private SummaryButtonRefresher refresher;

  @BeforeEach
  void setUp() {
    store = new JobStore(dir.resolve("work"), new MutableClock(T0));
    refresher = new SummaryButtonRefresher(gateway, store);
  }

  private static JobRecord job(Integer messageId, Map<FileKind, JobFile> files) {
    return new JobRecord(ID, 42L, 4242L, messageId, "Title", 60, T0, files);
  }

  private static JobFile file(FileState state) {
    return new JobFile("f", state, T0, null);
  }

  private static Map<FileKind, JobFile> files(FileState audio, FileState transcript) {
    return Map.of(FileKind.AUDIO, file(audio), FileKind.TRANSCRIPT, file(transcript));
  }

  @Test
  void showsTheStoredStatesOnTheSummaryMessage() {
    JobRecord stored = job(700, files(FileState.SENT, FileState.EXPIRED));
    store.create(stored);

    refresher.refresh(stored);

    assertThat(gateway.buttonEdits).hasSize(1);
    RecordingGateway.Buttons edit = gateway.buttonEdits.get(0);
    assertThat(edit.chatId()).isEqualTo(4242L);
    assertThat(edit.messageId()).isEqualTo(700);
    assertThat(edit.buttons()).isEqualTo(Keyboards.delivery(ID, FileState.SENT, FileState.EXPIRED));
  }

  @Test
  void buildsTheKeyboardFromTheCurrentRecordNotFromTheOneItWasGiven() {
    store.create(job(700, files(FileState.AVAILABLE, FileState.AVAILABLE)));
    store.transition(ID, FileKind.AUDIO, FileState.AVAILABLE, FileState.SENDING);
    store.transition(ID, FileKind.AUDIO, FileState.SENDING, FileState.SENT);
    JobRecord old = job(700, files(FileState.AVAILABLE, FileState.SENDING));

    refresher.refresh(old);

    assertThat(gateway.buttonEdits.get(0).buttons())
        .isEqualTo(Keyboards.delivery(ID, FileState.SENT, FileState.AVAILABLE));
  }

  @Test
  void countsAMissingFileAsAvailable() {
    Map<FileKind, JobFile> only = new HashMap<>();
    only.put(FileKind.TRANSCRIPT, file(FileState.EXPIRED));
    store.create(job(700, only));

    refresher.refresh(job(700, only));

    assertThat(gateway.buttonEdits.get(0).buttons())
        .isEqualTo(Keyboards.delivery(ID, FileState.AVAILABLE, FileState.EXPIRED));
  }

  @Test
  void countsAMissingTranscriptAsAvailable() {
    Map<FileKind, JobFile> only = new HashMap<>();
    only.put(FileKind.AUDIO, file(FileState.EXPIRED));
    store.create(job(700, only));

    refresher.refresh(job(700, only));

    assertThat(gateway.buttonEdits.get(0).buttons())
        .isEqualTo(Keyboards.delivery(ID, FileState.EXPIRED, FileState.AVAILABLE));
  }

  @Test
  void doesNothingWithoutASummaryMessage() {
    JobRecord stored = job(null, files(FileState.AVAILABLE, FileState.AVAILABLE));
    store.create(stored);

    refresher.refresh(stored);

    assertThat(gateway.buttonEdits).isEmpty();
  }

  @Test
  void neverThrowsWhenTelegramRejectsTheEdit() {
    JobRecord stored = job(700, files(FileState.AVAILABLE, FileState.AVAILABLE));
    store.create(stored);
    gateway.failButtons = true;

    refresher.refresh(stored);

    assertThat(gateway.buttonEdits).isEmpty();
  }

  @Test
  void aGoneJobIsShownFromATerminalFallback() {
    refresher.refresh(job(700, files(FileState.SENT, FileState.EXPIRED)));

    assertThat(gateway.buttonEdits).hasSize(1);
    assertThat(gateway.buttonEdits.get(0).buttons())
        .isEqualTo(Keyboards.delivery(ID, FileState.SENT, FileState.EXPIRED));
  }

  @Test
  void aGoneJobWithAnUnfinishedFallbackIsNotEdited() {
    refresher.refresh(job(700, files(FileState.SENT, FileState.AVAILABLE)));
    refresher.refresh(job(700, files(FileState.SENDING, FileState.SENT)));

    assertThat(gateway.buttonEdits).isEmpty();
  }

  @Test
  void aGoneJobWithoutASummaryMessageIsNotEdited() {
    refresher.refresh(job(null, files(FileState.SENT, FileState.SENT)));

    assertThat(gateway.buttonEdits).isEmpty();
  }

  @Test
  void aStoreFailureMeansNoEditAndNoException() {
    JobStore broken =
        new JobStore(dir.resolve("broken"), new MutableClock(T0)) {
          @Override
          public Optional<JobRecord> load(String jobId) {
            throw new JobStoreException("disk", new IOException("disk"));
          }
        };

    new SummaryButtonRefresher(gateway, broken)
        .refresh(job(700, files(FileState.SENT, FileState.SENT)));

    assertThat(gateway.buttonEdits).isEmpty();
  }

  @Test
  void aFailedEditDoesNotBlockTheNextEditOfTheJob() {
    JobRecord stored = job(700, files(FileState.AVAILABLE, FileState.AVAILABLE));
    store.create(stored);
    gateway.failButtons = true;
    refresher.refresh(stored);
    gateway.failButtons = false;

    refresher.refresh(stored);

    assertThat(gateway.buttonEdits).hasSize(1);
  }

  @Test
  void editsOfOneJobAreLoadedAndSentOneAtATime() throws Exception {
    JobRecord stored = job(700, files(FileState.AVAILABLE, FileState.AVAILABLE));
    store.create(stored);
    CountDownLatch inEdit = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    List<String> order = new java.util.concurrent.CopyOnWriteArrayList<>();
    RecordingGateway holding =
        new RecordingGateway() {
          @Override
          public void editButtons(long chatId, int messageId, List<InlineButton> buttons) {
            order.add(buttons.get(0).text());
            if (inEdit.getCount() > 0) {
              inEdit.countDown();
              try {
                release.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }
          }
        };
    SummaryButtonRefresher shared = new SummaryButtonRefresher(holding, store);

    CompletableFuture<Void> first = CompletableFuture.runAsync(() -> shared.refresh(stored));
    assertThat(inEdit.await(10, TimeUnit.SECONDS)).isTrue();
    store.transition(ID, FileKind.AUDIO, FileState.AVAILABLE, FileState.SENDING);
    CompletableFuture<Void> second = CompletableFuture.runAsync(() -> shared.refresh(stored));

    assertThat(order).containsExactly("Download audio");
    release.countDown();
    first.get(10, TimeUnit.SECONDS);
    second.get(10, TimeUnit.SECONDS);

    assertThat(order).containsExactly("Download audio", "Preparing audio…");
  }
}
