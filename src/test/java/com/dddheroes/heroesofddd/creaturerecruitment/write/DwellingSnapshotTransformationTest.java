package com.dddheroes.heroesofddd.creaturerecruitment.write;

import com.dddheroes.heroesofddd.TestcontainersConfiguration;
import com.dddheroes.heroesofddd.creaturerecruitment.write.builddwelling.BuildDwelling;
import com.dddheroes.heroesofddd.creaturerecruitment.write.changeavailablecreatures.IncreaseAvailableCreatures;
import com.dddheroes.heroesofddd.shared.domain.identifiers.CreatureId;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.Amount;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.ResourceType;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.Resources;
import io.axoniq.framework.messaging.transformation.snapshots.SnapshotTransformation;
import io.axoniq.framework.messaging.transformation.snapshots.SnapshotTransformerChain;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.eventsourcing.snapshot.api.SnapshotQuery;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.VersionedType;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static com.dddheroes.heroesofddd.utils.AxonUtils.aGameMetaData;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens to stored snapshots when the {@link Dwelling} class changes its shape.
 * <p>
 * The app never had an older dwelling, so {@link DwellingV0} is made up. Each test replaces the snapshot the framework
 * took with one in that old shape. The old snapshot says a troop costs 1 gold, the events say 3000, so the loaded cost
 * tells whether the snapshot was used (1) or the dwelling was rebuilt from all its events (3000).
 */
class DwellingSnapshotTransformationTest {

    private static final int GOLD_IN_EVENTS = 3000;
    private static final int GOLD_IN_OLD_SNAPSHOT = 1;
    private static final String OLD_VERSION = "0.0.0";
    private static final QualifiedName DWELLING = new QualifiedName(Dwelling.class);

    record DwellingV0(String id, String creature, int goldPerTroop, int available) {

        Dwelling toCurrent() {
            var dwelling = new Dwelling();
            dwelling.dwellingId = DwellingId.of(id);
            dwelling.creatureId = CreatureId.of(creature);
            dwelling.costPerTroop = Resources.from(ResourceType.GOLD, Amount.of(goldPerTroop));
            dwelling.availableCreatures = Amount.of(available);
            return dwelling;
        }
    }

    @Nested
    @Import(TestcontainersConfiguration.class)
    @SpringBootTest
    class WithoutTransformation extends Steps {

        @Test
        void oldSnapshotIsIgnoredAndTheDwellingIsRebuiltFromEvents() {
            var dwellingId = dwellingWithOldSnapshot();

            assertThat(loadedGoldPerTroop(dwellingId)).isEqualTo(GOLD_IN_EVENTS);
        }
    }

    @Nested
    @Import({TestcontainersConfiguration.class, TransformationConfiguration.class})
    @SpringBootTest
    class WithTransformation extends Steps {

        @Test
        void oldSnapshotIsConvertedOnLoadAndStaysAsStored() {
            TransformationConfiguration.mapper = DwellingV0::toCurrent;
            var dwellingId = dwellingWithOldSnapshot();

            assertThat(loadedGoldPerTroop(dwellingId)).isEqualTo(GOLD_IN_OLD_SNAPSHOT);
            assertThat(storedSnapshot(dwellingId).version()).isEqualTo(OLD_VERSION);
        }

        @Test
        void mapperReturningNullDropsTheSnapshotAndTheDwellingIsRebuiltFromEvents() {
            TransformationConfiguration.mapper = old -> null;
            var dwellingId = dwellingWithOldSnapshot();

            assertThat(loadedGoldPerTroop(dwellingId)).isEqualTo(GOLD_IN_EVENTS);
        }

        @Test
        void failingMapperDoesNotBlockTheDwelling() {
            TransformationConfiguration.mapper = old -> {
                throw new IllegalStateException("cannot convert " + old);
            };
            var dwellingId = dwellingWithOldSnapshot();

            assertThat(loadedGoldPerTroop(dwellingId)).isEqualTo(GOLD_IN_EVENTS);
            increaseAvailableCreatures(dwellingId);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TransformationConfiguration {

        static volatile Function<DwellingV0, Dwelling> mapper;

        @Bean
        SnapshotTransformerChain snapshotTransformerChain() {
            return SnapshotTransformerChain.builder()
                                           .register(SnapshotTransformation
                                                             .from(VersionedType.of(DWELLING, OLD_VERSION))
                                                             .to(MessageType.DEFAULT_VERSION)
                                                             .transform(DwellingV0.class, old -> mapper.apply(old)))
                                           .build();
        }
    }

    abstract static class Steps {

        @Autowired
        private CommandGateway commandGateway;
        @Autowired
        private StateManager stateManager;
        @Autowired
        private UnitOfWorkFactory unitOfWorkFactory;
        @Autowired
        private SnapshotStore snapshotStore;

        DwellingId dwellingWithOldSnapshot() {
            var dwellingId = DwellingId.random();
            commandGateway.send(BuildDwelling.command(dwellingId.raw(), "angel", Map.of("GOLD", GOLD_IN_EVENTS)),
                                aGameMetaData()).getResultMessage().join();
            Snapshot current = null;
            for (int i = 0; i < 6 && current == null; i++) { // Dwelling is @Snapshotting(afterEvents = 3)
                increaseAvailableCreatures(dwellingId);
                current = storedSnapshot(dwellingId);
            }
            assertThat(current).as("snapshot taken by the framework").isNotNull();

            var oldShape = """
                    {"id":"%s","creature":"angel","goldPerTroop":%d,"available":10}
                    """.formatted(dwellingId.raw(), GOLD_IN_OLD_SNAPSHOT).getBytes(StandardCharsets.UTF_8);
            snapshotStore.store(DWELLING, dwellingId,
                                new Snapshot(current.position(), OLD_VERSION, oldShape, Instant.now(), Map.of()),
                                null).join();
            return dwellingId;
        }

        void increaseAvailableCreatures(DwellingId dwellingId) {
            commandGateway.send(IncreaseAvailableCreatures.command(dwellingId.raw(), "angel", 1), aGameMetaData())
                          .getResultMessage().join();
        }

        int loadedGoldPerTroop(DwellingId dwellingId) {
            return unitOfWorkFactory.create()
                                    .executeWithResult(context -> stateManager.loadEntity(Dwelling.class, dwellingId,
                                                                                          context))
                                    .join()
                                    .costPerTroop.raw().get("GOLD");
        }

        Snapshot storedSnapshot(DwellingId dwellingId) {
            var anyVersion = new SnapshotQuery(DWELLING, Set.of());
            var match = snapshotStore.load(List.of(anyVersion), dwellingId, null).join();
            return match == null ? null : match.snapshot();
        }
    }
}
