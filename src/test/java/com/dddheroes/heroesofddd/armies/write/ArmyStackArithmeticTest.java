package com.dddheroes.heroesofddd.armies.write;

import com.dddheroes.heroesofddd.armies.write.removecreature.RemoveCreatureFromArmy;
import com.dddheroes.heroesofddd.shared.CreatureIds;
import com.dddheroes.heroesofddd.shared.domain.DomainRule;
import com.dddheroes.heroesofddd.shared.domain.identifiers.CreatureId;
import com.dddheroes.heroesofddd.shared.domain.valueobjects.Amount;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Adding and removing creatures of a kind the army already has. The slice tests never reach these branches of the
 * event sourcing handlers: a removal that added creatures instead would leave them all green.
 */
class ArmyStackArithmeticTest extends ArmyTest {

    @Test
    void givenStackPartiallyRemoved_WhenRemoveTheRest_ThenSuccess() {
        fixture.given()
               .events(List.of(
                       creatureAddedToArmy(CreatureIds.centaur(), 5),
                       creatureRemovedFromArmy(CreatureIds.centaur(), 2)
               ))
               .when()
               .command(removeCreatureFromArmy(CreatureIds.centaur(), 3))
               .then()
               .events(creatureRemovedFromArmy(CreatureIds.centaur(), 3));
    }

    @Test
    void givenStackPartiallyRemoved_WhenRemoveMoreThanLeft_ThenException() {
        fixture.given()
               .events(List.of(
                       creatureAddedToArmy(CreatureIds.centaur(), 5),
                       creatureRemovedFromArmy(CreatureIds.centaur(), 2)
               ))
               .when()
               .command(removeCreatureFromArmy(CreatureIds.centaur(), 4))
               .then()
               .exception(DomainRule.ViolatedException.class, "Can remove only present creatures");
    }

    @Test
    void givenSameCreatureAddedTwice_WhenRemoveTheSum_ThenSuccess() {
        fixture.given()
               .events(List.of(
                       creatureAddedToArmy(CreatureIds.angel(), 1),
                       creatureAddedToArmy(CreatureIds.angel(), 2)
               ))
               .when()
               .command(removeCreatureFromArmy(CreatureIds.angel(), 3))
               .then()
               .events(creatureRemovedFromArmy(CreatureIds.angel(), 3));
    }

    private RemoveCreatureFromArmy removeCreatureFromArmy(CreatureId creatureId, int quantity) {
        return new RemoveCreatureFromArmy(armyId, creatureId, Amount.of(quantity));
    }
}
