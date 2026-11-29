@TD19
Feature: Bound pending access requests without blocking the existing access flow
  New private access requests consume a place only while fewer than MAX_PENDING_REQUESTS are pending.
  Observe Telegram HTTP requests, the access file, startup outcome and audit output.
  Unless a scenario says otherwise, the Telegram mock accepts all calls and users have no recent limited reply.
  Owner id is 101; test time is 2026-11-29T10:00:00Z and advances only as specified.

  @R1 @R2 @R3
  Scenario: The default capacity refuses the twenty-first pending user
    Given MAX_PENDING_REQUESTS is not overridden
    And the access file contains 20 pending requests with successful owner notification ids
    When a fresh bot application starts with that access file
    And user 303 sends "/start" in a private chat
    Then user 303 receives "Too many access requests right now, please try again later."
    And that reply has no inline buttons
    And the access file is unchanged by user 303's submission
    And no new access request notification is sent to the owner for user 303

  @R1 @R2
  Scenario Outline: An eligible user fills the last configured place
    Given MAX_PENDING_REQUESTS is "<limit>"
    And the access file contains <pending> pending requests with successful owner notification ids
    And the access file allows user 202 and records user 404 as denied one hour ago
    When a fresh bot application starts with that access file
    And user 303 sends "/start" in a private chat
    Then user 303 receives "Access requested. The owner will review it."
    And the Telegram mock receives one owner notification for user 303 with Approve and Deny buttons
    And the access file contains exactly <limit> pending requests including user 303 once
    And the access file preserves user 202's allowed membership and user 404's denial
    Examples:
      | limit | pending |
      | 1     | 0       |
      | 2     | 1       |

  @R1
  Scenario Outline: Invalid capacity prevents startup
    Given MAX_PENDING_REQUESTS is explicitly set to "<value>"
    When a fresh bot application is started against the local HTTP mocks
    Then application startup fails because the pending-request capacity is invalid
    And the Telegram mock receives no getUpdates request
    Examples:
      | value |
      | 0     |
      | -1    |
      | 1.5   |
      | abc   |
      |       |

  @R1
  Scenario: A whitespace-only capacity prevents startup
    Given MAX_PENDING_REQUESTS is explicitly set to three space characters
    When a fresh bot application is started against the local HTTP mocks
    Then application startup fails because the pending-request capacity is invalid
    And the Telegram mock receives no getUpdates request

  @R2 @R3
  Scenario: Concurrent new users compete for one remaining place
    Given a running bot with MAX_PENDING_REQUESTS "2"
    And the access file contains 1 pending request with a successful owner notification id
    When users 303 and 304 concurrently send "/start" in private chats
    Then the access file contains exactly 2 pending requests
    And exactly one of users 303 and 304 has a persisted pending request and receives "Access requested. The owner will review it."
    And the other user receives "Too many access requests right now, please try again later." without a persisted request
    And the Telegram mock receives exactly one new owner notification for the admitted user

  @R2 @R5
  Scenario: Repeated submissions from one user occupy only one place
    Given a running bot with MAX_PENDING_REQUESTS "1" and no pending requests
    When user 303 sends "/start" in a private chat twice
    Then the access file contains exactly 1 pending request for user 303
    And user 303 receives in order "Access requested. The owner will review it." and "Your request is already waiting for the owner."
    And the Telegram mock receives exactly one owner notification for user 303

  @R3 @R7
  Scenario: A rejected request is audited without names
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    And user 303 has display name "Capacity Test Name" and username "capacity_test_username"
    When user 303 sends "/start" in a private chat
    Then the captured audit output contains a capacity-rejection entry identifying user 303
    And that entry contains neither "Capacity Test Name" nor "capacity_test_username"
    And the access file is unchanged by user 303's submission
    And no new access request notification is sent to the owner for user 303

  @R3
  Scenario: A failed capacity reply does not create a request
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    And the Telegram mock rejects the next sendMessage to user 303 with HTTP 500
    When user 303 sends "/start" in a private chat
    Then the Telegram mock receives a sendMessage attempt to user 303 with "Too many access requests right now, please try again later."
    And the access file is unchanged by user 303's submission
    And no new access request notification is sent to the owner for user 303

  @R4
  Scenario: Capacity replies resume at exactly one minute without extending the window
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    When user 303 sends "/start" in a private chat at test time
    And user 303 sends "/start" in a private chat 59 seconds after test time
    Then the Telegram mock has received exactly one capacity reply to user 303
    When user 303 sends "/start" in a private chat 60 seconds after test time
    Then the Telegram mock has received exactly two capacity replies to user 303
    And the access file has no pending request for user 303
    And no new access request notification is sent to the owner for user 303

  @R4
  Scenario: Different users have independent reply intervals
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    When user 303 sends "/start" in a private chat twice
    And user 304 sends "/start" in a private chat
    Then the Telegram mock has received exactly one capacity reply to user 303
    And the Telegram mock has received exactly one capacity reply to user 304

  @R4
  Scenario Outline: Ordinary refusal and capacity reply share one per-user interval
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    When user 303 sends "<first>" in a private chat at test time
    And user 303 sends "<second>" in a private chat 30 seconds after test time
    Then the Telegram mock has received exactly one reply to user 303 since test time
    And that reply's text is "<reply>"
    Examples:
      | first  | second | reply                                                            |
      | hello  | /start | No access. Send /start to request it. Your id: <code>303</code>     |
      | /start | hello  | Too many access requests right now, please try again later.       |

  @R5
  Scenario: An existing notified request remains pending at full capacity
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And user 303 has a pending access request with owner notification message 701
    When user 303 sends "/start" in a private chat twice
    Then user 303 receives "Your request is already waiting for the owner."
    And the Telegram mock has received exactly one reply to user 303 for these submissions
    And no new access request notification is sent to the owner for user 303
    And the access file still records user 303's pending request with message id 701

  @R2 @R5
  Scenario: A failed owner notification consumes a place and can be retried silently
    Given a running bot with MAX_PENDING_REQUESTS "1" and no pending requests
    And the Telegram mock rejects the next owner notification with HTTP 500
    When user 303 sends "/start" in a private chat
    Then user 303 receives "Access requested. The owner will review it."
    And the access file still records user 303's pending request without a notification message id
    When user 304 sends "/start" in a private chat
    Then user 304 receives "Too many access requests right now, please try again later."
    And the access file has no pending request for user 304
    Given the Telegram mock rejects the next owner notification with HTTP 500
    When user 303 sends "/start" in a private chat
    Then user 303 receives "Your request is already waiting for the owner."
    When the Telegram mock begins accepting owner notifications
    And user 303 sends "/start" in a private chat again without advancing time
    Then that last submission sends no reply to user 303
    And the Telegram mock receives a successful owner notification for user 303 with Approve and Deny buttons
    And its successful message id is persisted in the access file

  @R5
  Scenario Outline: Full capacity does not limit authorized users' help
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    And the access file allows user 202
    When user <user> sends "/start" in a private chat twice
    Then the Telegram mock receives two help replies to user <user> containing "Send me a video link"
    And these submissions do not change the access file or send a capacity reply
    Examples:
      | user |
      | 101  |
      | 202  |

  @R5
  Scenario: Deny cooldown takes precedence until its exact deadline
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    And the access file records user 303 as denied at "2026-11-28T10:01:00Z" with ACCESS_REQUEST_COOLDOWN "PT24H"
    When user 303 sends "/start" in a private chat at test time
    Then user 303 receives "Your request was declined. You can ask again after 2026-11-29 10:01 UTC."
    When user 303 sends "/start" in a private chat 60 seconds after test time
    Then user 303 receives "Too many access requests right now, please try again later."
    And the access file has no pending request for user 303
    And no new access request notification is sent to the owner for user 303

  @R5
  Scenario: An unknown user can still look up their id at full capacity
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    When user 303 sends "/whoami" in a private chat
    Then user 303 receives "Your Telegram id: <code>303</code>"
    And the access file is unchanged by user 303's submission

  @R5
  Scenario: A group start remains silent at full capacity
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And the access file contains 1 pending request with a successful owner notification id
    When user 303 sends "/start" in group chat -500
    Then that submission produces no Telegram reply or owner notification
    And the access file is unchanged by user 303's submission

  @R4 @R6
  Scenario Outline: An owner command frees a place for a recently refused user
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And user 303 has a pending access request with owner notification message 701
    When user 304 sends "/start" in a private chat at test time
    Then user 304 receives "Too many access requests right now, please try again later."
    When user 101 sends "<command>" in a private chat
    And user 304 sends "/start" in a private chat 1 second after test time
    Then user 303 receives "<notification>"
    And user 304 receives "Access requested. The owner will review it."
    And the access file contains exactly 1 pending request for user 304
    And the Telegram mock receives one owner notification for user 304 with Approve and Deny buttons
    Examples:
      | command    | notification                                         |
      | /allow 303 | Access granted. Send me a video link to get started. |
      | /deny 303  | Your access request was declined.                    |

  @R6
  Scenario Outline: A valid owner callback frees a place
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And user 303 has a pending access request with owner notification message 701
    When the owner taps "access:<action>:303" on private message 701
    And user 304 sends "/start" in a private chat
    Then user 303 receives "<notification>"
    And user 304 receives "Access requested. The owner will review it."
    And the access file contains exactly 1 pending request for user 304
    Examples:
      | action  | notification                                         |
      | approve | Access granted. Send me a video link to get started. |
      | deny    | Your access request was declined.                    |

  @R6
  Scenario: A stale owner callback does not free a place
    Given a running bot with MAX_PENDING_REQUESTS "1"
    And user 303 has a pending access request with owner notification message 701
    When the owner taps "access:approve:303" on private message 702
    Then that callback produces only answerCallbackQuery with "This request is no longer active."
    When user 304 sends "/start" in a private chat
    Then user 304 receives "Too many access requests right now, please try again later."
    And the access file still records user 303's pending request with message id 701
    And the access file has no pending request for user 304

  @R8
  Scenario Outline: Restart preserves pending requests at or above the configured cap
    Given MAX_PENDING_REQUESTS is "1"
    And the access file contains <pending> pending requests with successful owner notification ids
    When a fresh bot application starts with that access file
    And user 303 sends "/start" in a private chat
    Then user 303 receives "Too many access requests right now, please try again later."
    And the access file still contains all <pending> original pending requests and their notification ids
    And the access file has no pending request for user 303
    And no new access request notification is sent to the owner for user 303
    Examples:
      | pending |
      | 1       |
      | 2       |

  @R5 @R8
  Scenario: Startup retries a missing notification at full capacity
    Given MAX_PENDING_REQUESTS is "1"
    And the access file contains only user 303's pending request without a notification message id
    When a fresh bot application starts with that access file
    Then the Telegram mock receives one retried owner notification for user 303 with Approve and Deny buttons
    And its successful message id is persisted in the access file
    When user 304 sends "/start" in a private chat
    Then user 304 receives "Too many access requests right now, please try again later."
    And the access file contains exactly 1 pending request for user 303
