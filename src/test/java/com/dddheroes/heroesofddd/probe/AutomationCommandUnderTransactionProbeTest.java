package com.dddheroes.heroesofddd.probe;

import com.dddheroes.heroesofddd.TestcontainersConfiguration;
import com.dddheroes.heroesofddd.armies.events.CreatureAddedToArmy;
import com.dddheroes.heroesofddd.astrologers.events.WeekSymbolProclaimed;
import com.dddheroes.heroesofddd.astrologers.write.AstrologersId;
import com.dddheroes.heroesofddd.creaturerecruitment.events.AvailableCreaturesChanged;
import com.dddheroes.heroesofddd.creaturerecruitment.events.CreatureRecruited;
import com.dddheroes.heroesofddd.creaturerecruitment.events.DwellingBuilt;
import com.dddheroes.heroesofddd.creaturerecruitment.write.DwellingId;
import com.dddheroes.heroesofddd.shared.CreatureIds;
import com.dddheroes.heroesofddd.shared.application.GameMetaData;
import com.dddheroes.heroesofddd.shared.domain.identifiers.ArmyId;
import com.dddheroes.heroesofddd.shared.domain.identifiers.GameId;
import com.dddheroes.heroesofddd.shared.domain.identifiers.PlayerId;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.ResourceType;
import com.dddheroes.heroesofddd.utils.AggregateEventPublisher;
import com.dddheroes.heroesofddd.utils.EventStoreAssertions;
import org.axonframework.messaging.core.Metadata;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;

import java.time.Duration;
import java.util.Map;

import static com.dddheroes.heroesofddd.utils.AwaitilityUtils.awaitUntilAsserted;

/**
 * Probe (not for commit): an automation on a pooled processor (JPA token store, Spring transaction) sends a command
 * to the local command bus, and the test asserts the command was HANDLED (its event is in the event store), not only
 * dispatched as the existing spy-based automation tests do.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AutomationCommandUnderTransactionProbeTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final Map<String, Integer> PHOENIX_COST = Map.of(
            ResourceType.GOLD.name(), 2000,
            ResourceType.MERCURY.name(), 1
    );

    private final String gameId = GameId.random().raw();
    private final String playerId = PlayerId.random().raw();

    @Autowired
    private AggregateEventPublisher aggregateEventPublisher;

    @Autowired
    private EventStoreAssertions eventStoreAssertions;

    @Test
    void weekSymbolProclaimed_automationCommandIsHandled() {
        // given
        var dwellingId = DwellingId.random().raw();
        aggregateEventPublisher.publish("Dwelling", dwellingId, metadata(),
                new DwellingBuilt(dwellingId, "angel", PHOENIX_COST));

        // when
        var astrologersId = AstrologersId.random().raw();
        aggregateEventPublisher.publish("Astrologers", astrologersId, metadata(),
                new WeekSymbolProclaimed(astrologersId, 1, 1, "angel", 3));

        // then
        awaitUntilAsserted(TIMEOUT, () -> eventStoreAssertions.assertEventStored(
                "Dwelling", dwellingId, new AvailableCreaturesChanged(dwellingId, "angel", 3)));
        System.out.println("PROBE weekSymbolProclaimed: IncreaseAvailableCreatures handled, event stored");
    }

    @Test
    void creatureRecruited_automationCommandIsHandled() {
        // given
        var dwellingId = DwellingId.random().raw();
        var armyId = ArmyId.random().raw();
        var creatureId = CreatureIds.phoenix().raw();

        // when
        aggregateEventPublisher.publish("Dwelling", dwellingId, metadata(),
                new DwellingBuilt(dwellingId, creatureId, PHOENIX_COST),
                new AvailableCreaturesChanged(dwellingId, creatureId, 3),
                new CreatureRecruited(dwellingId, creatureId, armyId, 1, PHOENIX_COST));

        // then
        awaitUntilAsserted(TIMEOUT, () -> eventStoreAssertions.assertEventStored(
                "Army", armyId, CreatureAddedToArmy.class));
        System.out.println("PROBE creatureRecruited: AddCreatureToArmy handled, event stored");
    }

    private Metadata metadata() {
        return GameMetaData.with(gameId, playerId);
    }
}
