package forge.game.ability.effects;

import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;

import com.google.common.collect.Lists;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.ITriggerEvent;
import forge.util.collect.FCollectionView;

import static org.testng.Assert.assertTrue;

public class PlayEffectCopyCardTest extends AITest {

    /** Q, Stacking the Deck: the copy is created in exile, so Dragon's Smile's {0} cost applies to it. */
    @Test
    public void copyCreatedInExileGetsMayPlayAltCost() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);

        addCard("Dragon's Smile", p);
        Card bears = addCardToZone("Grizzly Bears", p, ZoneType.Exile);
        Card q = createCard("Q, Stacking the Deck", p);
        game.getAction().checkStateEffects(true);
        assertTrue(!bears.mayPlay(p).isEmpty(), "Dragon's Smile applies to the exiled original");

        List<SpellAbility> offered = Lists.newArrayList();
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message,
                    List<String> options, Card cardToShow, Map<String, Object> params) {
                return true;
            }
            @Override
            public <T extends GameEntity> T chooseSingleEntityForEffect(FCollectionView<T> optionList, DelayedReveal delayedReveal,
                    SpellAbility sa, String title, boolean isOptional, Player relatedPlayer, Map<String, Object> params) {
                return optionList.getFirst();
            }
            @Override
            public SpellAbility getAbilityToPlay(Card hostCard, List<SpellAbility> abilities, ITriggerEvent triggerEvent) {
                offered.addAll(abilities);
                return null;
            }
        });

        SpellAbility copyAb = AbilityFactory.getAbility(q.getSVar("ABPlay"), bears);
        copyAb.setActivatingPlayer(p);
        AbilityUtils.resolve(copyAb);

        assertTrue(offered.stream().anyMatch(sa -> sa.getPayCosts().getTotalMana().isZero()),
                "the copy may be cast for {0}: " + offered);
    }
}
