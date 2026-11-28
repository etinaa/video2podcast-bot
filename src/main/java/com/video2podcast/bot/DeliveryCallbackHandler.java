package com.video2podcast.bot;

import com.video2podcast.job.ButtonRefresher;
import com.video2podcast.job.DeliveryExecutor;
import com.video2podcast.job.DeliveryService;
import com.video2podcast.job.DeliveryService.Claim;
import com.video2podcast.job.FileKind;
import com.video2podcast.job.JobRecord;
import com.video2podcast.job.JobStoreException;
import com.video2podcast.media.AudioPreparer;
import com.video2podcast.media.PreparedAudio;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;

/** Handles a tap on a download button: checks it, sends the file once and updates the buttons. */
public class DeliveryCallbackHandler {

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryCallbackHandler.class);

  static final String SENDING = "Sending transcript…";
  static final String PREPARING = "Preparing audio…";
  static final String EXPIRED = "Files already downloaded or expired, please resend the link.";
  static final String NOT_OWNER = "This button is not for you.";
  static final String ALREADY_SENT = "Already sent.";
  static final String IN_PROGRESS = "Already being sent.";
  static final String ERROR = "Something went wrong, please try again.";
  static final String SEND_FAILED = "Could not send the transcript. Tap the button to try again.";
  static final String AUDIO_SEND_FAILED = "Could not send the audio. Tap the button to try again.";
  static final String PERFORMER = "Video2Podcast";
  private static final int MAX_TITLE = 256;

  private final TelegramGateway gateway;
  private final DeliveryService delivery;
  private final AudioPreparer audio;
  private final DeliveryExecutor executor;
  private final ButtonRefresher buttons;

  public DeliveryCallbackHandler(
      TelegramGateway gateway,
      DeliveryService delivery,
      AudioPreparer audio,
      DeliveryExecutor executor,
      ButtonRefresher buttons) {
    this.gateway = gateway;
    this.delivery = delivery;
    this.audio = audio;
    this.executor = executor;
    this.buttons = buttons;
  }

  /**
   * Called only by {@link BotUpdateHandler} for data that starts with {@link
   * Keyboards#TRANSCRIPT_PREFIX} or {@link Keyboards#AUDIO_PREFIX}. Answers the tap exactly once
   * and never throws for a failed Telegram call or a job store error.
   */
  void handle(CallbackQuery callback) {
    boolean isAudio = callback.getData().startsWith(Keyboards.AUDIO_PREFIX);
    FileKind kind = isAudio ? FileKind.AUDIO : FileKind.TRANSCRIPT;
    String jobId =
        callback
            .getData()
            .substring((isAudio ? Keyboards.AUDIO_PREFIX : Keyboards.TRANSCRIPT_PREFIX).length());
    Claim claim;
    try {
      claim = delivery.claim(jobId, callback.getFrom().getId(), kind);
    } catch (JobStoreException e) {
      LOG.error("Could not claim the {} of job {}", kind, jobId, e);
      answer(callback, ERROR);
      return;
    }
    switch (claim.outcome()) {
      case EXPIRED -> answer(callback, EXPIRED);
      case NOT_OWNER -> answer(callback, NOT_OWNER);
      case ALREADY_SENT -> answer(callback, ALREADY_SENT);
      case IN_PROGRESS -> answer(callback, IN_PROGRESS);
      case GRANTED -> {
        if (isAudio) {
          startAudio(callback, jobId, claim);
        } else {
          send(callback, jobId, claim);
        }
      }
    }
  }

  private void startAudio(CallbackQuery callback, String jobId, Claim claim) {
    answer(callback, PREPARING);
    buttons.refresh(claim.job());
    try {
      executor.submit(() -> deliverAudio(jobId, claim));
    } catch (RejectedExecutionException e) {
      LOG.error("Could not queue the audio of job {}", jobId, e);
      failAudio(claim.job(), jobId);
    }
  }

  /** Runs on a delivery thread. Never throws. */
  private void deliverAudio(String jobId, Claim claim) {
    JobRecord job = claim.job();
    PreparedAudio prepared = null;
    boolean sent = false;
    try {
      prepared = audio.prepare(claim.file(), job.durationSeconds());
      String title = FileNames.limit(job.title() == null ? "" : job.title(), MAX_TITLE);
      gateway.sendAudio(
          job.chatId(),
          prepared.file(),
          FileNames.audioName(title, extensionOf(prepared.file())),
          title,
          PERFORMER,
          caption(prepared),
          job.durationSeconds());
      sent = true;
    } catch (RuntimeException e) {
      LOG.error("Could not send the audio of job {}", jobId, e);
    } finally {
      // Before the claim is released: a retry on the other worker writes the same out.m4a.
      if (prepared != null && !prepared.file().equals(claim.file())) {
        deleteQuietly(prepared.file());
      }
    }
    if (!sent) {
      failAudio(job, jobId);
      return;
    }
    Optional<JobRecord> done;
    try {
      done = delivery.complete(jobId, FileKind.AUDIO);
    } catch (RuntimeException e) {
      LOG.error("The audio of job {} was sent but could not be marked as sent", jobId, e);
      return;
    }
    buttons.refresh(done.orElse(job));
  }

  private void failAudio(JobRecord job, String jobId) {
    fail(job, jobId, FileKind.AUDIO, AUDIO_SEND_FAILED);
  }

  private void fail(JobRecord job, String jobId, FileKind kind, String message) {
    try {
      delivery.release(jobId, kind);
    } catch (RuntimeException e) {
      LOG.error("Could not release the {} of job {}", kind, jobId, e);
    }
    buttons.refresh(job);
    try {
      gateway.sendMessage(job.chatId(), message, List.of());
    } catch (RuntimeException e) {
      LOG.warn("Could not tell the user that the {} of job {} failed", kind, jobId, e);
    }
  }

  private static String caption(PreparedAudio prepared) {
    return switch (prepared.mode()) {
      case UNCHANGED -> "Original audio, not compressed.";
      case CONVERTED -> "Converted to M4A, 128 kbps.";
      case COMPRESSED ->
          "Compressed to mono AAC, " + prepared.kbps() + " kbps, to fit Telegram's 50 MB limit.";
    };
  }

  /** The lower-case extension of the file, or "m4a" when it has no file name or no extension. */
  static String extensionOf(Path file) {
    Path fileName = file.getFileName();
    if (fileName == null) {
      return "m4a";
    }
    String name = fileName.toString();
    int dot = name.lastIndexOf('.');
    return dot < 0 ? "m4a" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      LOG.warn("Could not delete {}", file, e);
    }
  }

  private void send(CallbackQuery callback, String jobId, Claim claim) {
    answer(callback, SENDING);
    buttons.refresh(claim.job());
    try {
      executor.submit(() -> deliverTranscript(jobId, claim));
    } catch (RejectedExecutionException e) {
      LOG.error("Could not queue the transcript of job {}", jobId, e);
      fail(claim.job(), jobId, FileKind.TRANSCRIPT, SEND_FAILED);
    }
  }

  /** Runs on a delivery thread. Never throws. */
  private void deliverTranscript(String jobId, Claim claim) {
    JobRecord job = claim.job();
    try {
      gateway.sendDocument(job.chatId(), claim.file(), FileNames.transcriptName(job.title()), null);
    } catch (RuntimeException e) {
      LOG.error("Could not send the transcript of job {}", jobId, e);
      fail(job, jobId, FileKind.TRANSCRIPT, SEND_FAILED);
      return;
    }
    Optional<JobRecord> done;
    try {
      done = delivery.complete(jobId, FileKind.TRANSCRIPT);
    } catch (RuntimeException e) {
      LOG.error("The transcript of job {} was sent but could not be marked as sent", jobId, e);
      return;
    }
    buttons.refresh(done.orElse(job));
  }

  private void answer(CallbackQuery callback, String text) {
    String callbackId = callback.getId();
    try {
      gateway.answerCallback(callbackId, text);
    } catch (RuntimeException e) {
      LOG.warn("Could not answer callback {}", callbackId, e);
    }
  }
}
