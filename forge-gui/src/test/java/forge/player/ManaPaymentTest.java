package forge.player;

import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityView;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.InputPayMana;
import org.testng.annotations.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

public class ManaPaymentTest {
    @Test
    public void desktopClickCanFloatManaThatDoesNotPayTheCurrentCost() throws Exception {
        final HumanControlledGame g = new HumanControlledGame();
        doReturn(false).when(g.gui.asGui()).isLibgdxPort();
        doAnswer(invocation -> invocation.<List<SpellAbilityView>>getArgument(1).get(0))
                .when(g.gui.asGui()).getAbilityToPlay(any(), any(), any());
        final Card forest = g.card(g.human, "Mana source", "Types:Land",
                "A:AB$ Mana | Cost$ T | Produced$ G");
        g.human.getZone(ZoneType.Battlefield).add(forest);

        final SpellAbility spell = new SpellAbility.EmptySa(ApiType.Draw,
                g.card(g.human, "Blue spell", "Types:Instant"), g.human);
        final ManaCostBeingPaid blueCost = new ManaCostBeingPaid(new ManaCost("U"));
        final InputPayMana input = new InputPayMana(g.controller, spell, g.human, false) {
            {
                manaCost = blueCost;
            }

            @Override
            protected void done() {
            }

            @Override
            protected String getMessage() {
                return "";
            }

            @Override
            public void showMessage() {
            }
        };

        CompletableFuture.runAsync(() -> input.selectCard(forest, null, null), g.game.getAction()::invoke)
                .get(5, TimeUnit.SECONDS);

        assertThat(forest.isTapped()).isTrue();
        assertThat(g.human.getManaPool().getAmountOfColor(MagicColor.GREEN)).isEqualTo(1);
        assertThat(blueCost.isPaid()).isFalse();
    }
}
