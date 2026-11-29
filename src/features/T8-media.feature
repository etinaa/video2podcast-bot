@T8
Feature: Prepare audio after a video link message
  Drive the bot through Telegram; observe HTTP requests, tool arguments and files.
  Success paths use real yt-dlp and ffmpeg with WireMock fixtures and no external DNS.
  Process mocks are limited to failures and argument checks; manual audio checks stay manual.
  One acquisition invocation may reject metadata without fetching any media payload.

  Background:
    Given an allowed Telegram user
    And real yt-dlp and ffmpeg are enabled with the local WireMock media proxy
    And WireMock serves an ffmpeg-generated 300 second m4a recording at "http://videos.example/video"
    And the Whisper and Ollama mocks return successful answers

  @R1 @R2
  Scenario Outline: Pass public link messages unchanged to yt-dlp
    Given process mocks are enabled for tool argument checks
    When the user sends "<url>" in a private chat
    Then the yt-dlp mock records "<url>" as one final argument immediately after "--"

    Examples:
      | url                                          |
      | https://www.youtube.com/watch?v=abc&list=xyz |
      | http://example.com/video                     |
      | HTTPS://example.com/video                    |
      | https://8.8.8.8/video                        |
      | https://[2606:4700:4700::1111]/video         |
      | https://unresolvable.example/video           |
      | http://172.15.1.1/video                      |
      | http://172.32.1.1/video                      |
      | http://192.169.1.1/video                     |

  @R2
  Scenario Outline: Reject restricted link messages before invoking yt-dlp
    Given process mocks are enabled for the rejected link
    When the user sends "http://<host>/video" in a private chat
    Then the bot replies with "This link is not a supported video."
    And the yt-dlp mock records no invocation

    Examples:
      | host                 |
      | localhost            |
      | LOCALHOST.           |
      | a.localhost          |
      | 127.0.0.1            |
      | 127.0.0.2            |
      | 10.1.2.3             |
      | 172.16.0.1           |
      | 172.31.255.254       |
      | 192.168.1.1          |
      | 169.254.1.1          |
      | [::1]                |
      | [fc00::1]            |
      | [fd12::1]            |
      | [fe80::1]            |
      | [::ffff:127.0.0.1]   |
      | [::ffff:192.168.1.1] |
      | 0.0.0.0              |
      | [::]                 |
      | 100.64.0.1           |
      | 127.1                |
      | 2130706433           |

  @R3
  Scenario: Pass URL punctuation literally to yt-dlp
    Given process mocks are enabled for tool argument checks
    When the user sends "http://videos.example/video?q=a;b&value=$(id)" in a private chat
    Then the yt-dlp mock records the complete URL as one final argument immediately after "--" in the single acquisition invocation

  @R4 @TD18
  Scenario Outline: Report media stage timeouts in chat
    Given the process mock reports a deadline expiry for "<stage>"
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Processing took too long and was stopped."

    Examples:
      | stage       |
      | acquisition |
      | chunks      |

  @R5
  Scenario Outline: Enforce the duration limit before downloading
    Given process mocks are enabled for tool argument checks
    And MAX_VIDEO_DURATION is "<limit>"
    And the single yt-dlp mock prints metadata with title "Example talk" and duration <seconds> seconds and skips media with exit code 0
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records exactly one invocation for this submission
    And that invocation contains a pre-download duration guard for "<limit>"
    And the bot replies with "<message>"
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request

    Examples:
      | limit | seconds | message                          |
      | PT3H  | 10800.1 | The video is longer than 3 hours. |
      | PT3H  | 10801   | The video is longer than 3 hours. |
      | PT2H  | 7201    | The video is longer than 2 hours. |

  @R5 @TD18
  Scenario Outline: Accept recordings exactly at the duration limit
    Given MAX_VIDEO_DURATION is "<limit>"
    And WireMock serves an ffmpeg-generated <seconds> second m4a recording at "http://videos.example/video"
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then "source.m4a" and "chunks/chunk-000.wav" are nonempty files in the job directory
    And "audio.wav" does not exist in the job directory
    And the Whisper mock receives "chunk-000.wav"

    Examples:
      | limit | seconds |
      | PT3H  | 10800   |
      | PT2H  | 7200    |

  @R5 @R10
  Scenario: Explain the configured duration limit
    Given MAX_VIDEO_DURATION is "PT2H"
    And the yt-dlp mock returns title "Example talk" and duration 7201 seconds
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "The video is longer than 2 hours."

  @R5
  Scenario Outline: Reject live or unusable duration metadata in chat
    Given process mocks are enabled for tool argument checks
    And the single yt-dlp mock exits with code 0 and metadata <metadata> without a completed source
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "<message>"
    And the yt-dlp mock records exactly one invocation for this submission
    And that invocation contains pre-download guards for live streams, positive available duration and playlist entries
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request

    Examples:
      | metadata                                       | message                                               |
      | {"title":"Live"}                               | This link is not a supported video.                   |
      | {"title":"Live","duration":null}               | This link is not a supported video.                   |
      | {"title":"Live","duration":300,"is_live":true} | Live streams are not supported.                       |
      | {"title":"Talk","duration":"unknown"}          | This link is not a supported video.                   |
      | {"title":"Talk","duration":0}                  | This link is not a supported video.                   |
      | {"title":"Talk","duration":-1}                 | This link is not a supported video.                   |

  @R5 @R10
  Scenario Outline: Report malformed or title-invalid acquisition metadata
    Given process mocks are enabled for tool argument checks
    And the single yt-dlp mock exits with code 0 and metadata <metadata> without a completed source
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."
    And the yt-dlp mock records exactly one invocation for this submission
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request
    And no successful Telegram summary or download keyboard is sent for it

    Examples:
      | metadata                     |
      | not-json                     |
      | []                           |
      | {"duration":300}             |
      | {"title":" ","duration":300} |

  @R6 @R7 @R8 @TD18
  Scenario: Download a separate m4a audio track and prepare WAV chunks
    Given WireMock serves a media page with a separate ffmpeg-generated 300 second m4a audio track at "http://videos.example/video"
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then the job directory contains exactly one completed source file named "source.m4a"
    And "source.m4a" has the same hash as the m4a fixture served by WireMock
    And "chunks/chunk-000.wav" in the job directory contains 16000 Hz mono PCM signed 16-bit little-endian audio
    And "audio.wav" does not exist in the job directory
    And "chunks/chunk-000.wav" contains the full recording
    And the Whisper mock receives the bytes of "chunks/chunk-000.wav"

  @R6 @R7 @R8 @TD5 @TD18
  Scenario: Download combined mp4 video with sound using the best fallback
    Given WireMock serves a media page with only an ffmpeg-generated 300 second combined mp4 video with sound at "http://videos.example/video"
    And that page offers no separate audio-only format
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then the job directory contains exactly one completed source file named "source.mp4"
    And "source.mp4" has the same hash as the mp4 fixture served by WireMock
    And "chunks/chunk-000.wav" in the job directory contains 16000 Hz mono PCM signed 16-bit little-endian audio
    And "audio.wav" does not exist in the job directory
    And "chunks/chunk-000.wav" contains the full recording
    And the Whisper mock receives the bytes of "chunks/chunk-000.wav"

  @R6 @stubbed_media @TD5
  Scenario: Request the audio format preference for a link message
    Given process mocks are enabled for tool argument checks
    When the user sends "http://videos.example/video" in a private chat
    Then the yt-dlp mock records format selector "bestaudio[ext=m4a]/bestaudio/best"
    And the process mock records no audio delivery re-encoding invocation

  @R6
  Scenario: Process one video when its URL also includes playlist context
    Given process mocks are enabled for tool argument checks
    When the user sends "https://www.youtube.com/watch?v=abc&list=xyz" in a private chat
    Then the yt-dlp mock records "--no-playlist" in the single acquisition invocation
    And the yt-dlp mock records exactly one invocation for this submission
    And exactly one completed source file exists for this submission

  @R5 @R6
  Scenario: Do not expand a playlist-only URL into audio downloads
    Given process mocks are enabled for tool argument checks
    And the yt-dlp mock returns metadata for a playlist rather than one video
    When the user sends "https://www.youtube.com/playlist?list=xyz" in a private chat
    Then the bot replies with "This link is not a supported video."
    And the yt-dlp mock records exactly one invocation for this submission
    And that invocation contains pre-download guards for live streams, positive available duration and playlist entries
    And this submission produces no ffmpeg, Whisper inference or Ollama chat request

  @R6 @R10
  Scenario Outline: Report a download without a completed source file
    Given the yt-dlp mock exits with code 0 and leaves <files> after download
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."

    Examples:
      | files                |
      | no files             |
      | only source.m4a.part |
      | only source.m4a.ytdl |

  @R7 @manual_media @TD18
  Scenario: Produce Whisper-compatible WAV chunks while retaining the source
    Given WireMock serves an ffmpeg-generated 300 second WebM recording at "http://videos.example/video"
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then "chunks/chunk-000.wav" in the job directory contains 16000 Hz mono PCM signed 16-bit little-endian audio
    And "audio.wav" does not exist in the job directory
    And "source.webm" has the same hash as the downloaded source

  @R8 @manual_media @TD18
  Scenario: Split audio into ordered chunks including the final remainder
    Given WireMock serves an ffmpeg-generated 1250 second m4a recording at "http://videos.example/video"
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then "chunks/chunk-000.wav", "chunks/chunk-001.wav" and "chunks/chunk-002.wav" contain approximately 600, 600 and 50 seconds of 16000 Hz mono PCM audio
    And concatenating their decoded audio in filename order reproduces the downloaded source decoded as 16000 Hz mono PCM signed 16-bit little-endian audio without dropped or duplicated intervals
    And "audio.wav" does not exist in the job directory

  @R8 @manual_media
  Scenario Outline: Keep short recordings as one nonempty chunk
    Given WireMock serves an ffmpeg-generated <seconds> second m4a recording at "http://videos.example/video"
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then "chunks/chunk-000.wav" contains the full recording
    And the chunks directory contains no other WAV files

    Examples:
      | seconds |
      | 59      |
      | 45      |
      | 600     |

  @R8
  Scenario: Send numbered chunk files in playback order
    Given WireMock serves an ffmpeg-generated 1250 second m4a recording at "http://videos.example/video"
    When the user sends "http://videos.example/video" in a private chat
    Then the Whisper mock receives chunks in order "chunk-000.wav, chunk-001.wav, chunk-002.wav"

  @R8 @R10
  Scenario: Report a split without chunks
    Given the ffmpeg mock exits with code 0 but creates no chunk files
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."

  @R7 @R8 @R10 @TD18
  Scenario: Report ffmpeg errors safely in chat
    Given the ffmpeg mock for "chunks" exits with code 1 and stderr "private /tmp/secret"
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."
    And no Telegram message contains "private /tmp/secret"

  @R9 @R10
  Scenario Outline: Explain yt-dlp failures safely in chat
    Given the yt-dlp mock exits with code 1 and stderr "<stderr>"
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "<message>"

    Examples:
      | stderr                    | message                                               |
      | PRIVATE content           | This video is private or needs a sign-in.             |
      | Please SIGN IN            | This video is private or needs a sign-in.             |
      | MEMBERS-ONLY video        | This video is private or needs a sign-in.             |
      | AGE restriction           | This video is private or needs a sign-in.             |
      | Unsupported URL           | This link is not a supported video.                   |
      | PRIVATE: Unsupported URL  | This video is private or needs a sign-in.             |
      | Network connection failed | Could not process this video. Please try again later. |
      |                           | Could not process this video. Please try again later. |

  @R9
  Scenario: Explain sign-in failures from the single yt-dlp acquisition
    Given the yt-dlp mock for "acquisition" exits with code 1 and stderr "Please sign in"
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "This video is private or needs a sign-in."

  @R7 @TD18
  Scenario: Report conversion without the expected chunks
    Given the ffmpeg mock exits with code 0 but creates no chunk files
    When the user sends "http://videos.example/video" in a private chat
    Then the bot replies with "Could not process this video. Please try again later."

  @R7 @stubbed_media @TD18
  Scenario: Request Whisper WAV options for a link message
    Given process mocks are enabled for tool argument checks
    And the ffmpeg mock creates an output fixture at "chunks/chunk-000.wav" with exit code 0
    And the Whisper mock holds its first answer
    When the user sends "http://videos.example/video" in a private chat
    Then the ffmpeg mock records exactly one invocation reading "source.m4a" and writing "chunks/chunk-%03d.wav" as separate path arguments
    And the ffmpeg mock records "-vn", "-ar 16000", "-ac 1" and "-c:a pcm_s16le" as options and values
    And "chunks/chunk-000.wav" in the job directory contains the fixture bytes
    And "audio.wav" does not exist in the job directory

  @R8 @stubbed_media @TD18
  Scenario: Request ten-minute segments for a link message
    Given process mocks are enabled for tool argument checks
    And the ffmpeg mock creates "chunk-002.wav", "chunk-000.wav" and "chunk-001.wav" fixtures with exit code 0
    When the user sends "http://videos.example/video" in a private chat
    Then the ffmpeg mock records exactly one invocation reading "source.m4a" and writing "chunks/chunk-%03d.wav" as separate path arguments
    And the ffmpeg mock records a segment duration of 600 seconds and audio codec "pcm_s16le"
    And the Whisper mock receives chunks in order "chunk-000.wav, chunk-001.wav, chunk-002.wav"
