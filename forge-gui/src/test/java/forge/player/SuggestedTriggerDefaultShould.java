package forge.player;

import forge.game.card.Card;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.WrappedAbility;
import forge.player.AutoYieldStore.TriggerDecision;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The "AI Picks Default" trigger decision ({@link TriggerDecision#SUGGEST}): the player is still asked, but the
 * focused button follows what the AI would do in their place. For an optional trigger with a cost the question is
 * the payment prompt itself, so the suggestion is handed on to it (Card-Forge/forge#8516, Mana Vault).
 */
public class SuggestedTriggerDefaultShould {

    private static final String[] MANA_VAULT = {
            "Types:Artifact",
            "T:Mode$ Phase | Phase$ Upkeep | ValidPlayer$ You | TriggerZones$ Battlefield | OptionalDecider$ You"
                    + " | Execute$ TrigUntap | TriggerDescription$ At the beginning of your upkeep, you may pay {4}."
                    + " If you do, untap this artifact.",
            "SVar:TrigUntap:AB$ Untap | Cost$ 4 | Defined$ Self",
            "A:AB$ Mana | Cost$ T | Produced$ C | Amount$ 3 | SpellDescription$ Add {C}{C}{C}."
    };

    @Test
    public void suggestNotPayingToUntapAManaVaultThatIsAlreadyUntapped() {
        HumanControlledGame g = new HumanControlledGame();
        Card vault = manaVaultWithFourLands(g);
        PlayerControllerHuman controller = suggestingController(g);
        WrappedAbility trigger = upkeepTrigger(g, vault);

        assertThat(controller.confirmTrigger(trigger)).as("a cost trigger is declined by not paying").isTrue();
        assertThat(controller.isPaymentDeclineSuggested(trigger.getWrappedAbility())).isTrue();
    }

    @Test
    public void suggestPayingToUntapATappedManaVault() {
        HumanControlledGame g = new HumanControlledGame();
        Card vault = manaVaultWithFourLands(g);
        vault.setTapped(true);
        PlayerControllerHuman controller = suggestingController(g);
        WrappedAbility trigger = upkeepTrigger(g, vault);

        assertThat(controller.confirmTrigger(trigger)).isTrue();
        assertThat(controller.isPaymentDeclineSuggested(trigger.getWrappedAbility())).isFalse();
    }

    @Test
    public void forgetTheSuggestionOnceTheTriggerHasResolved() {
        HumanControlledGame g = new HumanControlledGame();
        Card vault = manaVaultWithFourLands(g);
        PlayerControllerHuman controller = suggestingController(g);
        WrappedAbility trigger = upkeepTrigger(g, vault);
        controller.confirmTrigger(trigger);

        // a fresh question with the decision back at Ask must not inherit the earlier suggestion
        PlayerControllerHuman asking = new PlayerControllerHuman(g.game, g.human, HumanControlledGame.lobbyPlayer("Human")) {
            @Override
            public TriggerDecision getTriggerDecision(final String key) {
                return TriggerDecision.ASK;
            }
        };
        asking.confirmTrigger(trigger);
        assertThat(asking.isPaymentDeclineSuggested(trigger.getWrappedAbility())).isFalse();
    }

    @Test
    public void keepTheInstallWideSuggestSettingAcrossRestarts() throws IOException {
        Path file = Files.createTempDirectory("forge-auto-yields").resolve("auto-yields.dat");
        new PersistentAutoDecisionStore(file).setTriggerDecision("Mana Vault upkeep", TriggerDecision.SUGGEST);

        assertThat(new PersistentAutoDecisionStore(file).getTriggerDecision("Mana Vault upkeep"))
                .isEqualTo(TriggerDecision.SUGGEST);
    }

    private static Card manaVaultWithFourLands(final HumanControlledGame g) {
        Card vault = g.card(g.human, "Mana Vault", MANA_VAULT);
        g.game.getAction().moveToPlay(vault, null, null);
        for (int i = 0; i < 4; i++) {
            Card land = g.card(g.human, "Wastes " + i, "Types:Basic Land", "A:AB$ Mana | Cost$ T | Produced$ C");
            g.game.getAction().moveToPlay(land, null, null);
        }
        return vault;
    }

    /** A controller for the human whose decision for every trigger is "AI Picks Default". */
    private static PlayerControllerHuman suggestingController(final HumanControlledGame g) {
        PlayerControllerHuman controller = new PlayerControllerHuman(g.game, g.human, HumanControlledGame.lobbyPlayer("Human")) {
            @Override
            public TriggerDecision getTriggerDecision(final String key) {
                return TriggerDecision.SUGGEST;
            }
        };
        controller.setGui(g.gui.asGui());
        return controller;
    }

    private static WrappedAbility upkeepTrigger(final HumanControlledGame g, final Card vault) {
        Trigger trigger = vault.getTriggers().iterator().next();
        SpellAbility untap = trigger.ensureAbility().copy(vault, g.human, false);
        untap.setActivatingPlayer(g.human);
        untap.setOptionalTrigger(true); // as TriggerHandler marks an OptionalDecider trigger
        WrappedAbility wrapper = new WrappedAbility(trigger, untap, g.human);
        wrapper.setActivatingPlayer(g.human);
        return wrapper;
    }
}
