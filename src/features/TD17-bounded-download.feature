@TD17
Feature: Acquire metadata and a size-bounded source in one yt-dlp run
  Drive Telegram updates and observe tool invocations, local HTTP requests and job files.
  Fake-process scenarios check wiring and failure classification.
  Real-tool scenarios use local media fixtures to prove pre-download guards and active cancellation.

  Background:
    Given an allowed Telegram user
    And the Whisper and Ollama mocks return successful answers

  @R1 @R7
  Scenario: Use the same yt-dlp run for the downloaded source and summary metadata
    Given process mocks are enabled for tool argument checks
    And the yt-dlp mock returns title "Bounded talk" and duration 300 seconds
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And that invocation enables downloading and prints title and duration metadata
    And that invocation uses the guarded egress proxy and the existing protocol-restricted audio format preference
    And this submission produces a queued acknowledgement and a summary with both download buttons
    And the summary contains the bold title "Bounded talk", the duration line "Duration: 5m" and bullet "The budget meeting is on Tuesday."
    And this submission's job.json records title "Bounded talk" and durationSeconds 300
    And the Telegram mock receives no sendAudio or sendDocument request

  @R1 @R7
  Scenario: Keep a URL with punctuation literal in the single invocation
    Given process mocks are enabled for tool argument checks
    When the user sends "http://videos.example/video?q=a;b&value=$(id)" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And the yt-dlp mock records "http://videos.example/video?q=a;b&value=$(id)" as one final argument immediately after "--"
    And that invocation uses the guarded egress proxy

  @R1
  Scenario: A video URL with playlist context still downloads only one video
    Given process mocks are enabled for tool argument checks
    When the user sends "https://www.youtube.com/watch?v=abc&list=xyz" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And that invocation records "--no-playlist"
    And exactly one completed source file exists for this submission

  @R2 @R6
  Scenario Outline: A duration filter skip retains the configured explanation
    Given process mocks are enabled for tool argument checks
    And MAX_VIDEO_DURATION is "<limit>"
    And the single yt-dlp mock prints metadata with title "Long talk" and duration <seconds> seconds and skips media with exit code 0
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And that invocation contains a pre-download duration guard for "<limit>"
    And the bot replies with "<message>"
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    And no successful Telegram summary or download keyboard is sent for it
    Examples:
      | limit | seconds | message                               |
      | PT3H  | 10800.1 | The video is longer than 3 hours.      |
      | PT3H  | 10801   | The video is longer than 3 hours.      |
      | PT2H  | 7201    | The video is longer than 2 hours.      |

  @R2 @R7
  Scenario Outline: Accept a recording exactly at the configured duration limit
    Given process mocks are enabled for tool argument checks
    And MAX_VIDEO_DURATION is "<limit>"
    And the yt-dlp mock returns title "Boundary talk" and duration <seconds> seconds
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And this submission produces a queued acknowledgement and a summary with both download buttons
    Examples:
      | limit | seconds |
      | PT3H  | 10800   |
      | PT2H  | 7200    |

  @R2 @R6 @real_media
  Scenario Outline: Reject ineligible real-tool metadata before fetching any media payload
    Given real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And MAX_VIDEO_DURATION is "PT3H"
    And the local media page exposes <metadata> with a separately observable media payload URL
    When the user sends "http://videos.example/video" in a private chat
    Then the local media HTTP mock receives no request for the media payload
    And the bot replies with "<message>"
    And no working directory for this submission remains
    Examples:
      | metadata                         | message                              |
      | duration 10800.1 seconds          | The video is longer than 3 hours.     |
      | duration 0 seconds                | This link is not a supported video. |
      | duration -1 seconds               | This link is not a supported video. |
      | no duration                      | This link is not a supported video. |
      | a live stream                    | Live streams are not supported.     |
      | a playlist-only collection        | This link is not a supported video. |

  @R2 @R6
  Scenario Outline: Preserve safe messages for unusable single-run metadata
    Given process mocks are enabled for tool argument checks
    And the single yt-dlp mock exits with code 0 and metadata <metadata> without a completed source
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "<message>"
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    Examples:
      | metadata                                       | message                                              |
      | {"title":"Live","duration":300,"is_live":true} | Live streams are not supported.                      |
      | {"title":"Talk"}                               | This link is not a supported video.                  |
      | {"title":"Talk","duration":null}               | This link is not a supported video.                  |
      | {"title":"Talk","duration":"unknown"}          | This link is not a supported video.                  |
      | {"title":"Talk","duration":0}                  | This link is not a supported video.                  |
      | {"title":"Talk","duration":-1}                 | This link is not a supported video.                  |
      | not-json                                       | Could not process this video. Please try again later. |
      | []                                             | Could not process this video. Please try again later. |
      | {"duration":300}                               | Could not process this video. Please try again later. |
      | {"title":" ","duration":300}                   | Could not process this video. Please try again later. |

  @R3 @R5
  Scenario: The default size refusal names the 2 GB limit
    Given process mocks are enabled for tool argument checks
    And MAX_DOWNLOAD_SIZE is not overridden
    And the single yt-dlp mock reports an exact source size of 2147483649 bytes and a max-filesize refusal with exit code 0
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records a maximum file size of 2147483648 bytes in its only invocation
    And the single yt-dlp invocation prints tagged valid metadata and stdout line "[download] File is larger than max-filesize (2147483649 bytes > 2147483648 bytes). Aborting." without a completed source file
    And the bot replies with "The video file is larger than 2 GB."
    And the Telegram reply contains neither the actual size "2147483649" nor raw yt-dlp output
    And this size failure offers no retry button and creates no deferred entry for this submission
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    And no successful Telegram summary or download keyboard is sent for it
    And the Telegram mock receives no sendAudio or sendDocument request

  @R3 @R5 @real_media
  Scenario: Refuse a known oversized combined-video source before reading its payload
    Given real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And the local media page offers only combined video with sound with exact size 1048577 bytes
    When the user sends "http://videos.example/video" in a private chat
    Then the local media HTTP mock has sent no media payload bytes for this submission
    And the bot replies with "The video file is larger than 1 MB."
    And no working directory for this submission remains
    And this size failure offers no retry button and creates no deferred entry for this submission

  @R3 @R7
  Scenario Outline: Allow source bytes up to and including the configured limit
    Given process mocks are enabled for tool argument checks
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And the single yt-dlp mock writes one completed source of <bytes> bytes with valid 300 second metadata
    When the user sends "http://videos.example/video" in a private chat
    Then this submission produces a queued acknowledgement and a summary with both download buttons
    And the Telegram mock receives no sendAudio or sendDocument request
    Examples:
      | bytes   |
      | 1048575 |
      | 1048576 |

  @R3 @R4 @R5
  Scenario: Refuse a source that finishes above the limit between growth checks
    Given process mocks are enabled for tool argument checks
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And the single yt-dlp mock writes one completed source of 1048577 bytes with valid 300 second metadata immediately before exit
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "The video file is larger than 1 MB."
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    And this size failure offers no retry button and creates no deferred entry for this submission

  @R3 @R4 @R5 @real_media
  Scenario Outline: Stop an unknown-size download before the source finishes
    Given real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And DOWNLOAD_TIMEOUT is "PT30S"
    And the local media page offers a finite 300 second <source> with no exact total size
    And its media HTTP mock sends more than 1048576 source bytes and holds the remaining response open
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "The video file is larger than 1 MB." while the remaining media response is still held
    And that refusal arrives before the configured download deadline
    And no working directory for this submission remains
    And the downloader process and its children have stopped
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    And this size failure offers no retry button and creates no deferred entry for this submission
    And no successful Telegram summary or download keyboard is sent for it
    And the Telegram mock receives no sendAudio or sendDocument request
    Examples:
      | source                                 |
      | audio-only chunked HTTP recording       |
      | combined-video chunked HTTP recording   |
      | fragmented HLS recording                |
      | fragmented DASH recording               |

  @R3 @R4 @R7 @real_media
  Scenario: Finish an unknown-size source that stays below the limit
    Given real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And the local media page offers a finite 30 second audio recording of 524288 bytes without an exact total size
    When the user sends "http://videos.example/video" in a private chat
    Then this submission produces a queued acknowledgement and a summary with both download buttons
    And the Telegram mock receives no sendAudio or sendDocument request

  @R3 @R4 @R5 @real_media
  Scenario: An underestimated source remains bounded by actual downloaded bytes
    Given real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And the local media page estimates 524288 bytes for a finite 300 second fragmented source
    And its media HTTP mock sends more than 1048576 source bytes and holds the remaining response open
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "The video file is larger than 1 MB." while the remaining media response is still held
    And no working directory for this submission remains
    And the downloader process and its children have stopped

  @R5 @R7
  Scenario: Size cancellation frees the worker and leaves unrelated files intact
    Given user 101 has a retained unexpired published job with audio and transcript files
    And user 202 is allowed and has a distinct private chat
    And snapshots of user 101's job files and the access file have been recorded
    And an unrelated deferred entry has been recorded
    And process mocks are enabled for tool argument checks
    And MAX_DOWNLOAD_SIZE is "1048576B"
    And user 202's first download writes source partial and fragment files whose total exceeds 1048576 bytes while the process is still running
    When user 202 sends "http://videos.example/oversized" in a private chat
    Then user 202 receives "The video file is larger than 1 MB."
    And no working directory for the oversized submission remains
    And user 101's retained files and the access file match their snapshots
    And the unrelated deferred entry matches its snapshot
    When user 202 sends "http://videos.example/following" in a private chat with successful small-source mocks
    Then the following submission receives a successful summary
    And after a deferred retry interval the yt-dlp mock records no further invocation for "http://videos.example/oversized"

  @R6
  Scenario Outline: Retain media error messages from the single invocation
    Given process mocks are enabled for tool argument checks
    And the single yt-dlp mock exits with code 1 and stderr "<stderr>"
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "<message>"
    And no Telegram message contains "<stderr>"
    And no working directory for this submission remains
    And no successful Telegram summary or download keyboard is sent for it
    And the Telegram mock receives no sendAudio or sendDocument request
    Examples:
      | stderr                                  | message                                              |
      | ERROR: This video is private             | This video is private or needs a sign-in.            |
      | ERROR: Sign in to confirm your account   | This video is private or needs a sign-in.            |
      | ERROR: This video is members-only        | This video is private or needs a sign-in.            |
      | ERROR: Confirm your age                  | This video is private or needs a sign-in.            |
      | ERROR: Unsupported URL                   | This link is not a supported video.                  |
      | ERROR: connection reset /tmp/secret  | Could not process this video. Please try again later. |

  @R1 @R6
  Scenario Outline: A zero exit without one completed nonempty source is not success
    Given process mocks are enabled for tool argument checks
    And the single yt-dlp mock prints valid 300 second metadata and exits with code 0 leaving <files> without a size-refusal marker
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    Examples:
      | files                       |
      | no files                    |
      | only source.m4a.part        |
      | only source.m4a.ytdl        |
      | an empty source.m4a         |
      | source.m4a and source.webm  |

  @R6 @R7
  Scenario: One download deadline covers a stalled extraction too
    Given process mocks are enabled for tool argument checks
    And DOWNLOAD_TIMEOUT is "PT1S"
    And a stale METADATA_TIMEOUT environment value is "PT1M"
    And the single yt-dlp mock reports a deadline expiry before printing metadata
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records exactly one invocation with deadline "PT1S" for this submission
    And the bot replies with "Processing took too long and was stopped."
    And no working directory for this submission remains
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
