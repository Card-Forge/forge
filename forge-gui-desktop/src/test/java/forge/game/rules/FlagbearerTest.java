package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbilityMustTarget;
import forge.game.zone.ZoneType;

/** Coalition Honor Guard: the spell as a whole must choose at least one Flagbearer if able (CR 601.2c). */
public class FlagbearerTest extends AITest {
    private Game game;
    private Player opponent;
    private Player caster;
    private Card guard;
    private Card bear;
    private Card ring;

    @BeforeMethod
    public void board() {
        game = initAndCreateGame();
        opponent = game.getPlayers().get(0);
        caster = game.getPlayers().get(1);
        for (final String land : List.of("Plains", "Swamp", "Mountain", "Mountain", "Forest", "Mountain", "Swamp")) {
            addCard(land, caster);
        }
        ring = addCard("Sol Ring", opponent);
        bear = addCard("Runeclaw Bear", opponent);
        guard = addCard("Coalition Honor Guard", opponent);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, caster);
        game.getAction().checkStateEffects(true);
    }

    /** Casts the spell, kicked if it can be, with one target (or none: null) for each of its parts. */
    private boolean cast(final String spell, final GameEntity... targets) {
        final Iterator<GameEntity> next = Arrays.asList(targets).iterator();
        final PlayerControllerAi chooser = new PlayerControllerAi(game, caster, caster.getLobbyPlayer()) {
            @Override
            public List<OptionalCostValue> chooseOptionalCosts(final SpellAbility chosen, final List<OptionalCostValue> values) {
                return values;
            }

            @Override
            public boolean chooseTargetsFor(final SpellAbility sa) {
                final GameEntity target = next.next();
                return target == null || sa.getTargets().add(target);
            }
        };
        caster.dangerouslySetController(chooser);
        final Card card = addCardToZone(spell, caster, ZoneType.Hand);
        return PlaySpellAbility.playSpellAbility(chooser, caster, card.getFirstSpellAbility());
    }

    @Test
    public void anotherCreatureThanTheFlagbearerIsAnIllegalChoice() {
        final Card fervor = addCard("Fervor", opponent);
        final Card plains = addCard("Plains", opponent);
        assertFalse(cast("Decimate", ring, bear, fervor, plains));
        assertTrue(cast("Decimate", ring, guard, fervor, plains));
    }

    @Test
    public void kickedItHasOne() {
        assertFalse(cast("Orim's Thunder", ring, bear));
        assertTrue(cast("Orim's Thunder", ring, guard));
    }

    @Test
    public void upToOneTargetHasToBeTheFlagbearer() {
        assertFalse(cast("Dissection Practice", opponent, null, bear));
        assertTrue(cast("Dissection Practice", opponent, bear, guard));
    }

    @Test
    public void afterOneFlagbearerTheOtherTargetIsFree() {
        final Card secondGuard = addCard("Standard Bearer", opponent);
        final SpellAbility trail = addCardToZone("Arc Trail", caster, ZoneType.Hand).getFirstSpellAbility();
        trail.setActivatingPlayer(caster);
        trail.getTargets().add(guard);
        final List<Card> choices = new ArrayList<>(List.of(bear, secondGuard));
        StaticAbilityMustTarget.filterMustTargetCards(caster, choices, trail.getSubAbility());
        assertEquals(choices, List.of(bear, secondGuard));
    }
}
