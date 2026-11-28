@TD16
Feature: Deliver retained files independently and keep summary buttons current
  Requirement tags refer to tasks/TD16/requirements.md.
  Updates enter through the normal sequential Telegram update consumer.
  Held HTTP responses are released only after the stated observations.

  Background:
    Given an allowed Telegram user with id 101
    And the application clock is "2026-11-28T12:00:00Z"
    And a published job "11111111-1111-4111-8111-111111111111" exists on disk for user 101 in private chat 101 with summary message id 701
    And the stored job title is "Budget meeting"
    And the stored job duration is 60 seconds
    And the job's AUDIO and TRANSCRIPT entries are "AVAILABLE" with expiresAt "2026-11-28T13:00:00Z" and null sentAt
    And the job directory contains a real ffmpeg-generated 60 second AAC audio-only "source.m4a" below 1000000 bytes
    And the job directory contains UTF-8 "transcript.txt" with content "The budget meeting is on Tuesday.\n"
    And the Telegram mock accepts audio uploads, document uploads, messages and keyboard edits

  @R1 @R3
  Scenario Outline: A held upload leaves link updates responsive
    Given the Telegram mock holds the <upload> upload response
    And the user has tapped "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received the <upload> upload and holds its response
    And Telegram user 202 is allowed and is not the bot administrator
    And the Whisper and Ollama mocks return successful answers
    When user 202 sends a private message with a valid video link
    Then user 202 receives a queued acknowledgement before the held upload response is released
    And that video publishes its summary with both download buttons before the held upload response is released
    Examples:
      | kind       | upload   |
      | transcript | document |
      | audio      | audio    |

  @R1 @R3
  Scenario: A new video publishes at position one while both delivery slots are occupied
    Given both delivery slots are occupied by held uploads for other published jobs
    And no video job is running or waiting
    And Telegram user 202 is allowed and is not the bot administrator
    And the Whisper and Ollama mocks return successful answers
    When user 202 sends a private message with a valid video link
    Then user 202 receives a queued acknowledgement before either held upload response is released
    And user 202's queued acknowledgement shows position 1 while both upload responses remain held
    And that video publishes its summary with both download buttons before either held upload response is released
    And both original upload responses remain held after the summary is published

  @R1 @R4
  Scenario Outline: A double tap through the update stream cannot duplicate held work
    Given the Telegram mock holds the <upload> upload response
    And the user has tapped "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received the <upload> upload and holds its response
    When the user taps "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101 again
    Then the second tap produces only answerCallbackQuery with "Already being sent." before the held upload response is released
    And the Telegram mock has received exactly one <method> request in total
    When the Telegram mock releases the successful upload response
    Then job.json records <fileKind> state "SENT" and nonnull sentAt
    And the Telegram mock has received exactly one <method> request in total
    Examples:
      | kind       | upload   | method       | fileKind   |
      | transcript | document | sendDocument | TRANSCRIPT |
      | audio      | audio    | sendAudio    | AUDIO      |

  @R1
  Scenario Outline: Owner access decisions are answered during a held transcript upload
    Given the Telegram mock holds the document upload response
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received the document upload and holds its response
    And user 999 is the bot administrator
    And user 303 has a pending access request with owner notification message 803
    When user 999 taps "access:<decision>:303" on private message 803 in chat 999
    Then the access callback is answered and user 303 receives the existing <notification> notification before the held upload response is released
    And the access store records user 303 as <outcome>
    Examples:
      | decision | notification | outcome                              |
      | approve  | approval     | allowed with no pending request      |
      | deny     | denial       | denied with no pending request       |

  @R2 @R4
  Scenario: Two users share two delivery slots and later taps advance in acceptance order
    Given published unexpired jobs "22222222-2222-4222-8222-222222222222", "33333333-3333-4333-8333-333333333333" and "44444444-4444-4444-8444-444444444444" exist for allowed users 202, 303 and 404 with summary messages 702, 703 and 704 in their private chats
    And the Telegram mock holds every audio and document upload response independently
    And user 101 has tapped "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received the audio upload for chat 101 and holds its response
    And user 202 has tapped "transcript:22222222-2222-4222-8222-222222222222" on private message 702 in chat 202
    And the Telegram mock has received the document upload for chat 202 and holds its response
    When user 303 taps "audio:33333333-3333-4333-8333-333333333333" on private message 703 in chat 303
    And user 404 taps "transcript:44444444-4444-4444-8444-444444444444" on private message 704 in chat 404
    Then both later taps are answered with their normal progress text while the first two responses remain held
    And both waiting entries in their job.json files are SENDING with null sentAt
    And no audio preparation output or upload for chats 303 and 404 occurs while both slots remain held
    When the Telegram mock releases only the successful audio upload response for chat 101
    Then the Telegram mock receives the audio upload for chat 303 and holds its response
    And the Telegram mock receives no upload for chat 404 while chats 202 and 303 remain held
    When the Telegram mock releases only the successful document upload response for chat 202
    Then the Telegram mock receives the document upload for chat 404

  @R2 @R4
  Scenario Outline: A duplicate waiting tap creates no additional delivery
    Given both delivery slots are occupied by held uploads for other published jobs
    And the user has tapped "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And job.json records <fileKind> state "SENDING" and null sentAt
    When the user taps "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101 again
    Then the second tap produces only answerCallbackQuery with "Already being sent."
    And the Telegram mock receives no upload for chat 101 while both slots remain occupied
    When the Telegram mock releases the successful uploads occupying both delivery slots
    Then the Telegram mock receives exactly one successful <method> for chat 101
    Examples:
      | kind       | fileKind   | method       |
      | audio      | AUDIO      | sendAudio    |
      | transcript | TRANSCRIPT | sendDocument |

  @R3
  Scenario: Audio conversion completes during a held video transcription
    Given another allowed user's earlier video link is waiting for a held Whisper HTTP response
    And the retained audio source is a real ffmpeg-generated 60 second "source.webm" below 1000000 bytes with an Opus audio stream
    When the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    Then the Telegram mock receives one successful sendAudio before the Whisper response is released
    And the uploaded bytes form a nonempty M4A with an AAC audio stream and no video stream
    And job.json records AUDIO state "SENT" and nonnull sentAt
    And the final summary keyboard shows "Audio sent" and "Download transcript"

  @R4
  Scenario Outline: An accepted waiting delivery survives expiry and scheduled cleanup
    Given both delivery slots are occupied by held uploads for other published jobs
    And the <fileKind> expiresAt in job.json is "2026-11-28T12:01:00Z"
    And the user has tapped "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And job.json records <fileKind> state "SENDING" and null sentAt
    And the application clock is "2026-11-28T12:02:00Z"
    When the next scheduled minute elapses without any Telegram update
    Then the job directory still contains "source.m4a", "transcript.txt" and "job.json"
    And no summary keyboard edit labels either file as expired
    When the Telegram mock releases the successful uploads occupying both delivery slots
    Then the Telegram mock receives one successful <method> for chat 101
    And job.json records <fileKind> state "SENT" and nonnull sentAt
    And the <fileKind> expiresAt in job.json remains "2026-11-28T12:01:00Z"
    Examples:
      | kind       | fileKind   | method       |
      | audio      | AUDIO      | sendAudio    |
      | transcript | TRANSCRIPT | sendDocument |

  @R4 @R8
  Scenario Outline: Ineligible callbacks cannot enter a saturated delivery queue
    Given both delivery slots are occupied by held uploads for other published jobs
    And <restriction>
    When <callback>
    Then the tap produces only answerCallbackQuery with "<notice>"
    And the job files are unchanged
    When the Telegram mock releases the successful uploads occupying both delivery slots
    Then the Telegram mock receives no upload for chat 101
    Examples:
      | restriction                                                               | callback                                                                                                                            | notice                                                               |
      | user 101 has been removed from the allowlist and is not the bot administrator | the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101                                            | No access.                                                           |
      | Telegram user 202 is allowed and is not the bot administrator                 | Telegram user 202 taps "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101                                | This button is not for you.                                          |
      | the AUDIO expiresAt in job.json is "2026-11-28T12:00:00Z"                     | the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101                                            | Files already downloaded or expired, please resend the link.          |

  @R2 @R5
  Scenario Outline: Both buttons transfer concurrently and converge in either completion order
    Given the Telegram mock holds every audio and document upload response independently
    When the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the user taps "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    Then the Telegram mock receives both uploads before either response is released
    And job.json records both AUDIO and TRANSCRIPT entries as "SENDING" with null sentAt
    When the Telegram mock releases only the successful <first> upload response for chat 101
    Then the summary keyboard shows "<audioLabel>" and "<transcriptLabel>"
    When the Telegram mock releases only the successful <second> upload response for chat 101
    Then the final summary keyboard shows "Audio sent" and "Transcript sent"
    And after each sent label first appears no later edit for message 701 replaces it with a download or progress label
    And the Telegram mock has received exactly one sendAudio request and one sendDocument request in total
    Examples:
      | first    | second   | audioLabel       | transcriptLabel     |
      | audio    | document | Audio sent       | Sending transcript… |
      | document | audio    | Preparing audio… | Transcript sent     |

  @R5
  Scenario: A held older keyboard edit cannot overwrite a later terminal state
    Given the Telegram mock holds every audio and document upload response independently
    And the user has tapped "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received both uploads and holds their responses
    And the Telegram mock will hold the next reply-markup edit response for message 701
    When the Telegram mock releases only the successful audio upload response for chat 101
    Then the Telegram mock receives the reply-markup edit with "Audio sent" and "Sending transcript…" and holds its response
    When the Telegram mock releases only the successful document upload response for chat 101
    Then no second reply-markup request for message 701 arrives while the earlier edit response remains held
    When the Telegram mock releases the successful reply-markup edit response for message 701
    Then the final summary keyboard shows "Audio sent" and "Transcript sent"
    And after each sent label first appears no later edit for message 701 replaces it with a download or progress label

  @R5
  Scenario: Cleanup during a held final edit cannot resurrect a delivered button
    Given the Telegram mock holds every audio and document upload response independently
    And the user has tapped "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received both uploads and holds their responses
    And the Telegram mock will hold the next reply-markup edit response for message 701
    When the Telegram mock releases only the successful audio upload response for chat 101
    Then the Telegram mock receives the reply-markup edit with "Audio sent" and "Sending transcript…" and holds its response
    When the Telegram mock releases only the successful document upload response for chat 101
    Then job.json records both AUDIO and TRANSCRIPT entries as "SENT" with nonnull sentAt
    When the next scheduled minute elapses without any Telegram update
    Then the job directory no longer exists
    When the Telegram mock releases the successful reply-markup edit response for message 701
    Then the final summary keyboard shows "Audio sent" and "Transcript sent"
    And after each sent label first appears no later edit for message 701 replaces it with a download or progress label

  @R5 @R6
  Scenario Outline: A failed sibling never resurrects a delivered button
    Given the Telegram mock holds every audio and document upload response independently
    And the user has tapped "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received both uploads and holds their responses
    When the Telegram mock resolves the <first> upload for chat 101 with <firstResult>
    And the Telegram mock resolves the <second> upload for chat 101 with <secondResult>
    Then the final summary keyboard shows "<audioLabel>" and "<transcriptLabel>"
    And job.json records <sentKind> state "SENT" and nonnull sentAt
    And job.json records <failedKind> state "AVAILABLE" and null sentAt
    And after the sent label first appears no later edit for message 701 replaces it with a download or progress label
    And the Telegram mock receives the existing <failedKind> failure notification exactly once
    Examples:
      | first    | firstResult | second   | secondResult | audioLabel     | transcriptLabel     | sentKind   | failedKind |
      | audio    | success     | document | HTTP 400     | Audio sent     | Download transcript | AUDIO      | TRANSCRIPT |
      | document | HTTP 400    | audio    | success      | Audio sent     | Download transcript | AUDIO      | TRANSCRIPT |
      | document | success     | audio    | HTTP 400     | Download audio | Transcript sent     | TRANSCRIPT | AUDIO      |
      | audio    | HTTP 400    | document | success      | Download audio | Transcript sent     | TRANSCRIPT | AUDIO      |

  @R5 @R6
  Scenario: Failed audio preparation preserves the transcript in progress
    Given the Telegram mock holds the document upload response
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock has received the document upload and holds its response
    And the retained audio source is a real ffmpeg-generated 60 second "source.webm" below 1000000 bytes with an Opus audio stream
    And the ffmpeg fault fixture exits with code 1 and writes a partial file
    When the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    Then the summary keyboard shows "Download audio" and "Sending transcript…" before the document response is released
    And job.json records AUDIO state "AVAILABLE" and null sentAt
    And "out.m4a" does not exist in the job directory after delivery
    And the Telegram mock receives no sendAudio
    When the Telegram mock releases the successful upload response
    Then the final summary keyboard shows "Download audio" and "Transcript sent"

  @R2 @R6
  Scenario: A failed upload frees a slot for waiting delivery
    Given both delivery slots are occupied by held uploads for other published jobs
    And the user has tapped "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the Telegram mock receives no upload for chat 101 while both slots remain occupied
    When the Telegram mock rejects one occupying upload with HTTP 400 and keeps the other upload held
    Then the Telegram mock receives one successful sendDocument for chat 101 before the other held response is released
    And the rejected file is AVAILABLE with null sentAt in its job.json

  @R5 @R6
  Scenario: A rejected keyboard edit cannot strand following edits
    Given the Telegram mock rejects the next progress reply-markup edit for message 701 with HTTP 400 and a Bot API error response
    And the Telegram mock holds every audio and document upload response independently
    When the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And the user taps "transcript:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    Then the Telegram mock receives both uploads
    When the Telegram mock releases both successful upload responses
    Then the final summary keyboard shows "Audio sent" and "Transcript sent"
    And the Telegram mock has received exactly one sendAudio request and one sendDocument request in total

  @R7
  Scenario Outline: Startup releases interrupted sends without extra messages or automatic work
    Given job.json is preloaded with AUDIO state "<audioState>" and TRANSCRIPT state "<transcriptState>"
    When the application restarts using the same work directory and access store
    Then job.json records both AUDIO and TRANSCRIPT entries as "AVAILABLE" with expiresAt "2026-11-28T13:00:00Z" and null sentAt
    And the Telegram mock receives a reply-markup edit targeting chat 101 and message 701 with "Download audio" and "Download transcript"
    And the retained source and transcript bytes are unchanged
    And no automatic upload or media process occurs
    And the Telegram mock receives no sendMessage or editMessageText
    And the Whisper and Ollama mocks receive no requests
    When the user taps "<kind>:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    Then the Telegram mock receives one successful <method> targeting stored chat 101
    Examples:
      | audioState | transcriptState | kind       | method       |
      | SENDING    | AVAILABLE       | audio      | sendAudio    |
      | AVAILABLE  | SENDING         | transcript | sendDocument |
      | SENDING    | SENDING         | audio      | sendAudio    |

  @R7
  Scenario Outline: Startup preserves terminal siblings when releasing a send
    Given job.json is preloaded with <terminalKind> state "<terminalState>" and <sendingKind> state "SENDING"
    When the application restarts using the same work directory and access store
    Then job.json records <sendingKind> state "AVAILABLE" and null sentAt
    And the <terminalKind> entry and its timestamps are unchanged
    And the Telegram mock receives a reply-markup edit targeting chat 101 and message 701 with "<audioLabel>" and "<transcriptLabel>"
    And the Telegram mock receives no sendAudio, sendDocument, sendMessage or editMessageText
    Examples:
      | terminalKind | terminalState | sendingKind | audioLabel     | transcriptLabel     |
      | AUDIO        | SENT          | TRANSCRIPT  | Audio sent     | Download transcript |
      | TRANSCRIPT   | SENT          | AUDIO       | Download audio | Transcript sent     |
      | AUDIO        | EXPIRED       | TRANSCRIPT  | Audio expired  | Download transcript |
      | TRANSCRIPT   | EXPIRED       | AUDIO       | Download audio | Transcript expired  |

  @R4 @R7
  Scenario: Startup discards queued delivery intent and permits a fresh tap
    Given both delivery slots are occupied by held uploads for other published jobs
    And the user has tapped "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101
    And job.json records AUDIO state "SENDING" and null sentAt
    And the Telegram mock has received no upload for chat 101
    When the application process is stopped without releasing any held upload and a fresh application starts using the same work directory and access store
    Then job.json records AUDIO state "AVAILABLE" and null sentAt
    And the summary keyboard shows "Download audio" and "Download transcript"
    And no automatic upload or media process occurs in the new application
    And no extra sendMessage is received during recovery
    When the user taps "audio:11111111-1111-4111-8111-111111111111" on private message 701 in chat 101 again
    Then the new application sends exactly one successful sendAudio for chat 101

  @R7
  Scenario: Recovery at the exact expiry instant offers expired labels
    Given job.json is preloaded with AUDIO state "SENDING" and TRANSCRIPT state "SENDING"
    And the application clock is "2026-11-28T13:00:00Z"
    When the application restarts using the same work directory and access store
    Then the job directory no longer exists before the first scheduled minute elapses
    And the Telegram mock receives a reply-markup edit targeting chat 101 and message 701 with "Audio expired" and "Transcript expired"
    And the Telegram mock receives no sendAudio, sendDocument, sendMessage or editMessageText

  @R7
  Scenario: A missing summary id does not prevent durable startup release
    Given job.json is preloaded with AUDIO state "SENDING" and TRANSCRIPT state "AVAILABLE"
    And summaryMessageId in job.json is null
    When the application restarts using the same work directory and access store
    Then job.json records AUDIO state "AVAILABLE" and null sentAt
    And the Telegram mock receives no editMessageReplyMarkup, sendAudio, sendDocument or sendMessage

  @R7
  Scenario: A rejected recovery edit cannot stop release of another job
    Given job.json is preloaded with AUDIO state "SENDING" and TRANSCRIPT state "AVAILABLE"
    And another published unexpired job "22222222-2222-4222-8222-222222222222" exists on disk for user 101 with summary message id 702 and both entries SENDING
    And the Telegram mock rejects reply-markup edits for message 701 with HTTP 400 and a Bot API error response
    When the application restarts using the same work directory and access store
    Then both job.json files record both file entries AVAILABLE with their original expiry deadlines
    And the Telegram mock receives a reply-markup edit for message 702 with "Download audio" and "Download transcript"
    And the Telegram mock receives no sendAudio, sendDocument or sendMessage
