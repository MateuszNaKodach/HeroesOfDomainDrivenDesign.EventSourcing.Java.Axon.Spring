package com.dddheroes.heroesofddd.creaturerecruitment.write;

import com.dddheroes.heroesofddd.TestcontainersConfiguration;
import com.dddheroes.heroesofddd.creaturerecruitment.write.changeavailablecreatures.IncreaseAvailableCreatures;
import com.dddheroes.heroesofddd.shared.domain.identifiers.CreatureId;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.Amount;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.ResourceType;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.Resources;
import io.axoniq.framework.messaging.transformation.snapshots.SnapshotTransformation;
import io.axoniq.framework.messaging.transformation.snapshots.SnapshotTransformerChain;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.VersionedType;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * PR 815 only: a {@link SnapshotTransformerChain} registered as a Spring bean lifts the old dwelling snapshot
 * ({@value #OLD_VERSION}, old JSON shape) into the current {@link Dwelling}. The mapper is switched per test.
 */
@Import({TestcontainersConfiguration.class, SnapshotTransformationE2ETest.ChainConfiguration.class})
@SpringBootTest
class SnapshotTransformationE2ETest extends SnapshotMigrationE2EBase {

    enum Mode {LIFT, DECLINE, THROW}

    static final AtomicReference<Mode> MODE = new AtomicReference<>(Mode.LIFT);
    static final AtomicInteger MAPPER_CALLS = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    static class ChainConfiguration {

        @Bean
        SnapshotTransformerChain snapshotTransformerChain() {
            return SnapshotTransformerChain.builder()
                    .register(SnapshotTransformation
                                      .from(VersionedType.of(DWELLING_NAME, OLD_VERSION))
                                      .to(MessageType.DEFAULT_VERSION)
                                      .transform(DwellingV0.class, SnapshotTransformationE2ETest::map)
                                      )
                    .build();
        }
    }

    static Dwelling map(DwellingV0 v0) {
        MAPPER_CALLS.incrementAndGet();
        return switch (MODE.get()) {
            case DECLINE -> null;
            case THROW -> throw new IllegalStateException("probe: mapper cannot handle this old snapshot");
            case LIFT -> {
                Dwelling dwelling = new Dwelling();
                dwelling.dwellingId = DwellingId.of(v0.id());
                dwelling.creatureId = CreatureId.of(v0.creature());
                dwelling.costPerTroop = Resources.from(ResourceType.GOLD, Amount.of(v0.goldPerTroop()));
                dwelling.availableCreatures = Amount.of(v0.available());
                yield dwelling;
            }
        };
    }

    SnapshotTransformationE2ETest(CommandGateway commandGateway, StateManager stateManager,
                                  UnitOfWorkFactory unitOfWorkFactory, SnapshotStore snapshotStore,
                                  MessageTypeResolver messageTypeResolver) {
        super(commandGateway, stateManager, unitOfWorkFactory, snapshotStore, messageTypeResolver);
    }

    @BeforeEach
    void reset() {
        MODE.set(Mode.LIFT);
        MAPPER_CALLS.set(0);
    }

    @Test
    void oldSnapshotIsLiftedIntoTheCurrentDwelling() {
        // given
        DwellingId dwellingId = dwellingWithAnOldSnapshot();

        // when
        int gold = goldPerTroopAfterLoading(dwellingId);

        // then
        System.out.println("PROBE e2e lift: goldPerTroop=" + gold + " mapperCalls=" + MAPPER_CALLS.get());
        assertThat(gold).isEqualTo(OLD_SNAPSHOT_GOLD);
    }

    @Test
    void oldSnapshotIsLiftedAgainOnEveryLoad() {
        // given
        DwellingId dwellingId = dwellingWithAnOldSnapshot();

        // when
        for (int i = 0; i < 3; i++) {
            goldPerTroopAfterLoading(dwellingId);
        }

        // then
        System.out.println("PROBE e2e lift x3: mapperCalls=" + MAPPER_CALLS.get()
                                   + " storedVersion=" + loadSnapshot(dwellingId).version());
        assertThat(MAPPER_CALLS).hasValue(3);
    }

    @Test
    void decliningMapperFallsBackToAFullReplay() {
        // given
        DwellingId dwellingId = dwellingWithAnOldSnapshot();
        MODE.set(Mode.DECLINE);

        // when
        int gold = goldPerTroopAfterLoading(dwellingId);

        // then
        System.out.println("PROBE e2e decline: goldPerTroop=" + gold);
        assertThat(gold).isEqualTo(REAL_GOLD);
    }

    @Test
    void throwingMapperFallsBackToAFullReplay() {
        // given
        DwellingId dwellingId = dwellingWithAnOldSnapshot();
        MODE.set(Mode.THROW);

        // when
        Throwable loadFailure = catchThrowable(() -> goldPerTroopAfterLoading(dwellingId));
        Throwable commandFailure = catchThrowable(() -> commandGateway.sendAndWait(
                IncreaseAvailableCreatures.command(dwellingId.raw(), "angel", 1)));

        // then
        System.out.println("PROBE e2e throw: load=" + loadFailure);
        System.out.println("PROBE e2e throw: command=" + commandFailure);
        System.out.println("PROBE e2e throw: goldPerTroop=" + goldPerTroopAfterLoading(dwellingId));
        assertThat(loadFailure).as("load").isNull();
        assertThat(commandFailure).as("command").isNull();
    }
}
