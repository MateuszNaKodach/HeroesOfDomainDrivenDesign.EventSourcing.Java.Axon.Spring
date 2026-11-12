# Probe: does AF5 commit 2422e66523 break Heroes.Axon4to5.DCB?

Short answer: yes. With the default setup (JPA event store on PostgreSQL, local command bus, Spring transactions), every
automation that sends a command from an event handler fails after the commit. The commands are never handled. The
processors that host those automations abort their work package and retry the same events in a loop. One of them
(`ReadModel_Dwelling`) also hosts the dwelling read-model projector, so that read model stops being updated too.
The existing spy-based automation tests stay green and hide this.

## 1. Wiring (default profile, which is also the test profile)

| Part | What is used | Where |
|---|---|---|
| Command bus | Local `SimpleCommandBus` (Axon Server disabled) | `src/main/resources/application.yaml` `axon.axonserver.enabled: false` |
| Event store | `AggregateBasedJpaEventStorageEngine` wrapped in `SnapshotCapableEventStorageEngine`, PostgreSQL | `src/main/java/com/dddheroes/heroesofddd/shared/infrastructure/JpaEventStoreConfiguration.java:44` |
| Token store | Spring Boot default JPA token store (the app defines no `TokenStore` bean) | autoconfig |
| Database | PostgreSQL (Testcontainers `postgres:latest` in tests, Flyway + `ddl-auto: update`) | `src/test/java/com/dddheroes/heroesofddd/TestcontainersConfiguration.java:16` |
| Transaction manager | Spring `JpaTransactionManager` wrapped by Axon `SpringTransactionManager` (seen in every failing stack: `SpringTransactionManager.beginTransactionOfUnitOfWork(SpringTransactionManager.java:210)`) | `JpaTransactionAutoConfiguration` |
| Processors | All automations and `ReadModel_Dwelling` are pooled streaming processors; DLQ configured for the three `Automation_*` processors | `application.yaml` `axon.eventhandling.processors` |
| Axon Server profiles | `axonserver-aggregate`, `axonserver-dcb` switch to Axon Server; not run here | `application-axonserver-*.yaml` |

Every place where a handler or interceptor sends a command:

| Sender | Runs in | Sends | File:line |
|---|---|---|---|
| `WhenCreatureRecruitedThenAddToArmyProcessor.react` | `Automation_WhenCreatureRecruitedThenAddToArmy_Processor` (pooled, DLQ) | `AddCreatureToArmy`, on failure compensating `IncreaseAvailableCreatures` | `src/main/java/com/dddheroes/heroesofddd/creaturerecruitment/automation/WhenCreatureRecruitedThenAddToArmyProcessor.java:36`, `:44` |
| `WhenWeekStartedThenProclaimWeekSymbolProcessor.react` | `Automation_WhenWeekStartedThenProclaimWeekSymbol_Processor` (pooled, DLQ) | `ProclaimWeekSymbol` | `src/main/java/com/dddheroes/heroesofddd/astrologers/automation/whenweekstartedthenproclaimweeksymbol/WhenWeekStartedThenProclaimWeekSymbolProcessor.java:53` |
| `WhenWeekSymbolProclaimedThenIncreaseDwellingAvailableCreaturesProcessor.react` | `ReadModel_Dwelling` (pooled, 1 segment, no DLQ, shared with `DwellingReadModelProjector`) | `IncreaseAvailableCreatures` per dwelling | `src/main/java/com/dddheroes/heroesofddd/astrologers/automation/whenweeksymbolproclaimedthenincreasedwellingavailablecreatures/WhenWeekSymbolProclaimedThenIncreaseDwellingAvailableCreaturesProcessor.java:61` (namespace at `:19`) |
| `PaidCommandInterceptor.interceptOnHandle` | inside the handling unit of work of another command (opt-in, `application.interceptors.paid-commands.enabled=true`, off by default) | `WithdrawResources` | `src/main/java/com/dddheroes/heroesofddd/resourcespool/write/withdraw/PaidCommandInterceptor.java:48` |

REST and MCP controllers send commands from request threads with no transaction open; those paths are unaffected
(all write-slice and REST tests pass on both sides).

## 2. Full suite, BEFORE vs AFTER

Both sides: this commit (`e99267c`) with `-Daxon.version=5.5.0-SNAPSHOT`, each with its own copy of the shared Maven
repo, plus Axoniq Framework `origin/main` (`fdf731dbaf`) built and installed into that copy. Side check with `javap`:
`setAllowJoiningActiveTransaction` is present in `axon-messaging` and `axon-spring` only on AFTER.

| Side | Tests run | Failures | Errors |
|---|---|---|---|
| BEFORE (AF5 at 2422e66523^) | 119 | 1 | 0 |
| AFTER (AF5 20261112.131938-43, contains 2422e66523) | 119 | 5 | 3 |

Work package aborts in the suite log (`Error while processing batch ... Aborting Work Package`): BEFORE 0, AFTER 20
(14 `Automation_WhenCreatureRecruitedThenAddToArmy_Processor`, 4 `ReadModel_Dwelling`, 2
`Automation_WhenWeekStartedThenProclaimWeekSymbol_Processor`).

The one failure on both sides is `AxonServerVoidCommandResultCanaryTest$WithWorkaroundDisabled` (a canary that says an
upstream Axon Server connector regression is fixed); it is not related to this commit.

Newly failing on AFTER (7 tests):

| Test | Cause | Real output |
|---|---|---|
| `WhenWeekSymbolProclaimedThenIncreaseDwellingAvailableCreaturesTest.whenWeekSymbolProclaimed_thenIncreaseAllDwellingsBuiltBeforeTheProclamation` | the automation on `ReadModel_Dwelling` fails, the work package aborts, so the next `DwellingBuilt` is never projected | `ConditionTimeoutException ... Expecting Optional to contain a value but it was empty within 5 seconds.` |
| `JpaEventStoreDataFromAxon530CompatibilityTest$WhenContinuingTheGameOnTheNewVersion.recruitingFromAnExistingDwellingAddsCreaturesToTheExistingArmy` | `AddCreatureToArmy` from the automation is never handled | `[the automation appends to the army stream written by 5.3] Expected size: 3 but was: 2` |
| `PaidCommandInterceptorTest.givenSufficientResources_whenExecutingPaidCommand_thenResourcesWithdrawn` | command sent from inside another command's unit of work | `CompletionException: org.springframework.transaction.IllegalTransactionStateException: A unit of work cannot take part in a transaction that was already active, as its commit would not commit anything. Start it outside of that transaction, or use a transaction definition that starts a new transaction, such as PROPAGATION_REQUIRES_NEW.` |
| `PaidCommandInterceptorTest.givenSufficientResources_whenPaidCommandFailed_thenResourcesNotWithdrawn` | same | `Expecting throwable message: "...IllegalTransactionStateException: A unit of work cannot take part in a transaction that was already active..." to contain: "TestPaidCommand failed! Resources withdrawal should be rolled back"` |
| `PaidCommandInterceptorTest.givenInsufficientResources_whenExecutingPaidCommand_thenResourcesNotWithdrewAndCommandNotExecuted` | same | `... to contain: "Cannot withdraw more than deposited resources" but did not.` |
| `PaidCommandInterceptorTest.givenMissingResource_whenExecutingPaidCommand_thenCommandFails` | same | same exception instead of the domain error |
| `PaidCommandInterceptorTest.givenNoResources_whenExecutingPaidCommand_thenResourcesNotWithdrewAndCommandNotExecuted` | same | same exception instead of the domain error |

Stack of an automation failure (AFTER, trimmed):

```
WARN [my_Processor]-1] o.a.m.e.p.streaming.pooled.WorkPackage : Error while processing batch in Work Package [13]-[Automation_WhenCreatureRecruitedThenAddToArmy_Processor]. Aborting Work Package...
org.springframework.transaction.IllegalTransactionStateException: A unit of work cannot take part in a transaction that was already active, ...
    at org.axonframework.extension.spring.messaging.unitofwork.SpringTransactionManager.beginTransactionOfUnitOfWork(SpringTransactionManager.java:210)
    at org.axonframework.messaging.core.unitofwork.UnitOfWork.executeWithResult(UnitOfWork.java:168)
    at org.axonframework.messaging.commandhandling.SimpleCommandBus.handle(SimpleCommandBus.java:111)
    at org.axonframework.messaging.commandhandling.SimpleCommandBus.dispatch(SimpleCommandBus.java:87)
```

False greens: `WhenCreatureRecruitedThenAddToArmyTest` (3 tests) and `WhenWeekStartedThenProclaimWeekSymbolTest` (2)
pass on AFTER, because they only `verify(commandGateway).send(...)` on a Mockito spy. The command is dispatched, then
fails inside `SimpleCommandBus.handle`. The "compensate" test even passes for the wrong reason: the compensation is
triggered by the transaction error, not by a full army, and the compensating command fails the same way.

## 3. Automation probe (uncommitted)

`src/test/java/com/dddheroes/heroesofddd/probe/AutomationCommandUnderTransactionProbeTest.java` publishes events and
asserts that the automation's command was handled, by reading the resulting event from the JPA event store
(Testcontainers PostgreSQL, full Spring Boot context).

| Run | `weekSymbolProclaimed_automationCommandIsHandled` | `creatureRecruited_automationCommandIsHandled` |
|---|---|---|
| BEFORE | pass (`PROBE weekSymbolProclaimed: IncreaseAvailableCreatures handled, event stored`) | pass (`PROBE creatureRecruited: AddCreatureToArmy handled, event stored`) |
| AFTER | error: `ConditionTimeout ... expected: <true> but was: <false> within 15 seconds.` | error: `Expected event of type ...CreatureAddedToArmy for Army Army:45a4... but found: []` |
| AFTER with `-Daxon.transaction.allow-joining-active-transaction=true` | pass | pass, with WARN `A unit of work takes part in a transaction that was already active, as that was allowed. This is not a supported configuration...` |

AFTER probe log: 7 `IllegalTransactionStateException` lines, aborts on `ReadModel_Dwelling` (4) and
`Automation_WhenCreatureRecruitedThenAddToArmy_Processor` (3). BEFORE probe log: 0.

## 4. Would a customer running this in production lose commands or see failures?

Yes, both, on the default JPA/PostgreSQL + local command bus setup:

- Every automation command (`AddCreatureToArmy`, `ProclaimWeekSymbol`, `IncreaseAvailableCreatures`, the
  compensating `IncreaseAvailableCreatures`) fails before its handler runs. No event is appended: recruited creatures
  never reach the army, week symbols are never proclaimed, dwellings never grow.
- The failure is not silent in the log (WARN with stack per retry), but it is not isolated: the work package aborts and
  the pooled processor retries the same batch. On `ReadModel_Dwelling` (1 segment, no DLQ) this blocks the dwelling
  read model for every game, so queries and the REST read side go stale. Retrying does not help; the error is
  deterministic.
- With the opt-in `PaidCommandInterceptor` enabled, every paid command fails synchronously at the caller with
  `IllegalTransactionStateException` instead of running (here the caller sees the error; nothing is lost silently).
- The opt-out `axon.transaction.allow-joining-active-transaction=true` restores the old behaviour (proven by the
  probe), but the commit documents it as unsupported.

## Not checked

- Axon Server profiles (`axonserver-aggregate`, `axonserver-dcb`): commands then travel over Axon Server and are
  handled on another thread, so they may not hit the check; not run.
- Why the `Automation_*` processors abort the work package instead of dead-lettering the event although DLQ is
  configured; observed, not investigated.
- The `WhenWeekStartedThenProclaimWeekSymbol` automation was not probed directly; its 2 aborts in the suite log show
  the same exception.

## Reproduce

Needs Docker (Testcontainers PostgreSQL). AFTER uses the Axon Framework 5.5.0-SNAPSHOT that contains 2422e66523 and
Axoniq Framework `main` installed locally as 5.5.0-SNAPSHOT; BEFORE uses Axon Framework built from 2422e66523^.

```
# fails on AFTER, passes on BEFORE
./mvnw -B test -Dtest=AutomationCommandUnderTransactionProbeTest -Daxon.version=5.5.0-SNAPSHOT

# passes on AFTER too, by opting back in to joining (documented as unsupported)
./mvnw -B test -Dtest=AutomationCommandUnderTransactionProbeTest -Daxon.version=5.5.0-SNAPSHOT \
  -Daxon.transaction.allow-joining-active-transaction=true

# full suite: 119 run, 1 failure BEFORE (unrelated canary); 5 failures and 3 errors AFTER
./mvnw -B test -Daxon.version=5.5.0-SNAPSHOT
```

Keep a separate local Maven repository per side (`-Dmaven.repo.local=...`): a locally installed 5.5.0-SNAPSHOT that is
newer than the remote one wins resolution and can hide the change.
