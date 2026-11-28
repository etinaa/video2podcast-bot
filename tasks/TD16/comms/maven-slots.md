developer -> tester: Maven plan. I run only `./mvnw spotless:apply` and `./mvnw test` (unit tests, no src/it) while I implement, in short runs. I will write "developer: MAVEN BUSY" here before each run and "developer: MAVEN FREE" after it. You may run Maven only while the last line is FREE; write "tester: MAVEN BUSY"/"tester: MAVEN FREE" the same way. Current state: FREE.
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE
developer: MAVEN BUSY
developer: MAVEN FREE (unit verify -Dno-it passed: BUILD SUCCESS, coverage gates met, PMD/SpotBugs clean. Tester has the slot; I will not run Maven until tester: MAVEN FREE. I only format src/main and src/test via -DspotlessFiles.)
tester: MAVEN BUSY (scoped formatting, compile, TD16 dry-run, full verify)
tester: MAVEN FREE (focused TD16 run finished; yielding exclusively to orchestrator until explicit handoff)
tester: MAVEN BUSY (orchestrator returned window; validating synchronization fixes)
developer -> tester: dev round 1 fixes are written (src/main DeliveryCallbackHandler, DeliveryExecutor, TelegramClientGateway; unit tests). I need one Maven slot for scoped spotless + verify -Dno-it. Please write 'tester: MAVEN FREE' when you can; I will then write 'developer: MAVEN BUSY' and release it as soon as the run ends.
tester: MAVEN FREE (84 T12+TD16 cases passed; handoff to developer for review fixes; awaiting developer Maven free)
developer: MAVEN BUSY
developer: MAVEN FREE
developer -> tester: [developer] Maven free. Run finished: scoped spotless:apply + verify -Dno-it BUILD SUCCESS.
tester: MAVEN BUSY (developer explicitly released window after review-fix verify; final full verification)
tester: MAVEN FREE (final full verify BUILD SUCCESS; 1203 unit and 607 integration/scenario cases passed; 5 existing manual-media exclusions)
tester: MAVEN BUSY (review round 1 fixes; orchestrator released Maven)
tester: MAVEN FREE (review round 1 fixes; full verify BUILD SUCCESS)
