package com.dddheroes.heroesofddd.creaturerecruitment.write;

import com.dddheroes.heroesofddd.TestcontainersConfiguration;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs on both sides (Axoniq Framework main and PR 815): no {@code SnapshotTransformerChain} is registered, so the old
 * snapshot is rejected and the dwelling is replayed from its events.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SnapshotMigrationNoChainE2ETest extends SnapshotMigrationE2EBase {

    SnapshotMigrationNoChainE2ETest(CommandGateway commandGateway, StateManager stateManager,
                                    UnitOfWorkFactory unitOfWorkFactory, SnapshotStore snapshotStore,
                                    MessageTypeResolver messageTypeResolver) {
        super(commandGateway, stateManager, unitOfWorkFactory, snapshotStore, messageTypeResolver);
    }

    @Test
    void oldSnapshotWithoutAChainIsReplacedByAFullReplay() {
        // given
        DwellingId dwellingId = dwellingWithAnOldSnapshot();

        // when
        int gold = goldPerTroopAfterLoading(dwellingId);

        // then
        System.out.println("PROBE e2e no-chain: goldPerTroop=" + gold);
        assertThat(gold).isEqualTo(REAL_GOLD);
    }
}
