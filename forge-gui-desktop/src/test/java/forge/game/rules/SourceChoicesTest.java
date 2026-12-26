package forge.game.rules;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.collect.FCollectionView;

/** A source of damage may be any object that an object on the stack refers to, in whatever zone it is now (CR 609.7a). */
public class SourceChoicesTest extends AITest {
    private Game game;
    private Player you;
    private Player opponent;

    @BeforeMethod
    public void twoPlayers() {
        game = initAndCreateGame();
        opponent = game.getPlayers().get(0);
        you = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opponent);
    }

    /** What Haazda Shield Mate offers for "a source of your choice". */
    private void assertOffered(final List<Card> sources, final Card other) {
        final Card mate = addCard("Haazda Shield Mate", you);
        game.getAction().checkStateEffects(true);
        final List<GameEntity> offered = new ArrayList<>();
        you.dangerouslySetController(new PlayerControllerAi(game, you, you.getLobbyPlayer()) {
            @Override
            public <T extends GameEntity> T chooseSingleEntityForEffect(final FCollectionView<T> options, final DelayedReveal reveal, final SpellAbility sa,
                    final String title, final boolean optional, final Player player, final Map<String, Object> params) {
                options.forEach(offered::add);
                return options.get(1); // the first one is a heading
            }
        });
        final SpellAbility prevent = findSAWithPrefix(mate, "{W}");
        prevent.setActivatingPlayer(you);
        AbilityUtils.resolve(prevent);
        assertTrue(offered.containsAll(sources));
        assertFalse(offered.contains(other));
    }

    @Test
    public void eachTargetOfASpell() {
        final Card bear = addCardToZone("Runeclaw Bear", opponent, ZoneType.Graveyard);
        final Card giant = addCardToZone("Hill Giant", opponent, ZoneType.Graveyard);
        final Card other = addCardToZone("Serra Angel", opponent, ZoneType.Graveyard);
        final Card card = addCardToZone("Morbid Plunder", opponent, ZoneType.Hand);
        final SpellAbility plunder = card.getFirstSpellAbility();
        plunder.setActivatingPlayer(opponent);
        plunder.getTargets().add(bear);
        plunder.getTargets().add(giant);
        plunder.setHostCard(game.getAction().moveToStack(card, plunder));
        game.getStack().add(plunder);
        assertOffered(List.of(bear, giant), other);
    }

    /** Chivalric Alliance: "Whenever you attack with two or more creatures, draw a card." Both attackers die in response. */
    @Test
    public void eachAttacker() {
        addCard("Chivalric Alliance", opponent);
        final Card bear = addCard("Runeclaw Bear", opponent);
        final Card giant = addCard("Hill Giant", opponent);
        final Card other = addCardToZone("Serra Angel", opponent, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        final Combat combat = new Combat(opponent);
        combat.addAttacker(bear, you);
        combat.addAttacker(giant, you);
        game.getPhaseHandler().setCombat(combat);
        final Map<AbilityKey, Object> attack = AbilityKey.newMap();
        attack.put(AbilityKey.Attackers, new CardCollection(List.of(bear, giant)));
        attack.put(AbilityKey.AttackingPlayer, opponent);
        attack.put(AbilityKey.AttackedTarget, List.of(you));
        game.getTriggerHandler().runTrigger(TriggerType.AttackersDeclared, attack, false);
        game.getStack().addAllTriggeredAbilitiesToStack();
        game.getAction().moveToGraveyard(bear, null);
        game.getAction().moveToGraveyard(giant, null);
        assertOffered(List.of(bear, giant), other);
    }
}
