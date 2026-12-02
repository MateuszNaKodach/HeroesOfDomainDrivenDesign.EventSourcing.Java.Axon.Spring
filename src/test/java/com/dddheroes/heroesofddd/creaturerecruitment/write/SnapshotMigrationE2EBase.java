package com.dddheroes.heroesofddd.creaturerecruitment.write;

import com.dddheroes.heroesofddd.creaturerecruitment.write.builddwelling.BuildDwelling;
import com.dddheroes.heroesofddd.creaturerecruitment.write.changeavailablecreatures.IncreaseAvailableCreatures;
import org.axonframework.eventsourcing.snapshot.api.Snapshot;
import org.axonframework.eventsourcing.snapshot.api.SnapshotMatch;
import org.axonframework.eventsourcing.snapshot.api.SnapshotQuery;
import org.axonframework.eventsourcing.snapshot.store.SnapshotStore;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.MessageTypeResolver;
import org.axonframework.messaging.core.QualifiedName;
import org.axonframework.messaging.core.unitofwork.UnitOfWorkFactory;
import org.axonframework.modelling.StateManager;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Shared steps of the PR 815 end-to-end probe: a real Heroes {@link Dwelling} (JPA event store on PostgreSQL,
 * {@code @Snapshotting(afterEvents = 3)}) whose own snapshot is replaced by a snapshot of an older version
 * ({@value #OLD_VERSION}) with an older JSON shape. The old snapshot says a troop costs {@value #OLD_SNAPSHOT_GOLD}
 * gold, the events say 3000: a used snapshot shows the first, a full replay the second.
 */
abstract class SnapshotMigrationE2EBase {

    static final String OLD_VERSION = "0.0.0";
    static final int REAL_GOLD = 3000;
    static final int OLD_SNAPSHOT_GOLD = 1;
    static final QualifiedName DWELLING_NAME = new QualifiedName(Dwelling.class);

    /**
     * The shape the dwelling snapshot had at version {@value #OLD_VERSION}.
     */
    record DwellingV0(String id, String creature, int goldPerTroop, int available) {}

    final CommandGateway commandGateway;
    final StateManager stateManager;
    final UnitOfWorkFactory unitOfWorkFactory;
    final SnapshotStore snapshotStore;
    final MessageTypeResolver messageTypeResolver;

    SnapshotMigrationE2EBase(CommandGateway commandGateway, StateManager stateManager,
                             UnitOfWorkFactory unitOfWorkFactory, SnapshotStore snapshotStore,
                             MessageTypeResolver messageTypeResolver) {
        this.commandGateway = commandGateway;
        this.stateManager = stateManager;
        this.unitOfWorkFactory = unitOfWorkFactory;
        this.snapshotStore = snapshotStore;
        this.messageTypeResolver = messageTypeResolver;
    }

    /**
     * Builds a dwelling, raises its creatures until the entity has taken its own snapshot, then replaces that
     * snapshot with one of {@value #OLD_VERSION} at the same position.
     */
    DwellingId dwellingWithAnOldSnapshot() {
        MessageType resolved = messageTypeResolver.resolveOrThrow(Dwelling.class);
        System.out.println("PROBE e2e: dwelling snapshot type=" + resolved.qualifiedName() + "#" + resolved.version());
        assertThat(resolved.qualifiedName()).isEqualTo(DWELLING_NAME);

        DwellingId dwellingId = DwellingId.random();
        commandGateway.sendAndWait(BuildDwelling.command(dwellingId.raw(), "angel", Map.of("GOLD", REAL_GOLD)));
        Snapshot own = null;
        for (int i = 0; i < 6 && own == null; i++) {
            commandGateway.sendAndWait(IncreaseAvailableCreatures.command(dwellingId.raw(), "angel", 1));
            own = loadSnapshot(dwellingId);
        }
        assertThat(own).as("the entity took its own snapshot").isNotNull();
        System.out.println("PROBE e2e: own snapshot version=" + own.version() + " position=" + own.position());

        byte[] oldShape = ("{\"id\":\"" + dwellingId.raw() + "\",\"creature\":\"angel\",\"goldPerTroop\":"
                + OLD_SNAPSHOT_GOLD + ",\"available\":10}").getBytes(StandardCharsets.UTF_8);
        snapshotStore.store(DWELLING_NAME, dwellingId,
                            new Snapshot(own.position(), OLD_VERSION, oldShape, Instant.now(), Map.of()), null)
                     .orTimeout(5, TimeUnit.SECONDS).join();
        assertThat(loadSnapshot(dwellingId).version()).isEqualTo(OLD_VERSION);
        return dwellingId;
    }

    int goldPerTroopAfterLoading(DwellingId dwellingId) {
        Dwelling dwelling = unitOfWorkFactory.create()
                                             .executeWithResult(ctx -> stateManager.loadEntity(Dwelling.class,
                                                                                               dwellingId, ctx))
                                             .orTimeout(10, TimeUnit.SECONDS)
                                             .join();
        return dwelling.costPerTroop.raw().get("GOLD");
    }

    Snapshot loadSnapshot(DwellingId dwellingId) {
        SnapshotMatch match = snapshotStore.load(List.of(new SnapshotQuery(DWELLING_NAME, Set.of())), dwellingId,
                                                 null)
                                           .orTimeout(5, TimeUnit.SECONDS).join();
        return match == null ? null : match.snapshot();
    }
}
