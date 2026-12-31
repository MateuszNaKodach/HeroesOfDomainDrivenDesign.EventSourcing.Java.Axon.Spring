package com.dddheroes.heroesofddd.shared.infrastructure;

import com.dddheroes.heroesofddd.TestcontainersConfiguration;
import com.dddheroes.heroesofddd.creaturerecruitment.events.DwellingBuilt;
import com.dddheroes.heroesofddd.creaturerecruitment.write.DwellingId;
import com.dddheroes.heroesofddd.creaturerecruitment.write.builddwelling.BuildDwelling;
import com.dddheroes.heroesofddd.shared.CreatureIds;
import com.dddheroes.heroesofddd.utils.EventStoreAssertions;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static com.dddheroes.heroesofddd.utils.AxonUtils.aGameMetaData;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * A void command sent over the Axon Server command bus completes with {@code null}. Framework versions 5.3.2 to 5.4.0
 * failed here, see regression 1 in docs/UPGRADE-AXON-5.4.0.md.
 */
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("axonserver-aggregate")
@SpringBootTest
class AxonServerVoidCommandResultTest {

    private final CommandGateway commandGateway;
    private final EventStoreAssertions eventStoreAssertions;

    AxonServerVoidCommandResultTest(CommandGateway commandGateway, EventStoreAssertions eventStoreAssertions) {
        this.commandGateway = commandGateway;
        this.eventStoreAssertions = eventStoreAssertions;
    }

    @Test
    void voidCommandResultCompletesWithNullAndEventIsStored() {
        // given
        var dwellingId = DwellingId.random().raw();
        var command = BuildDwelling.command(dwellingId, CreatureIds.angel().raw(), Map.of("GOLD", 3000));

        // when
        var result = commandGateway.send(command, aGameMetaData()).resultAs(Void.class).join();

        // then
        assertThat(result).isNull();
        eventStoreAssertions.assertEventStored("Dwelling", dwellingId, DwellingBuilt.class);
    }
}
