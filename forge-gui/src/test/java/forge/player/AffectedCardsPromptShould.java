package forge.player;

import forge.game.ability.AbilityFactory;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.player.Player;
import forge.game.player.PlayerController;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.AffectedCardsGrid;
import forge.gui.interfaces.IGuiGame;
import org.mockito.Mockito;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;

/**
 * Which prompt a confirmation really opens, and what that prompt is given, from the ability or effect down to
 * {@link IGuiGame}. This covers the blocking prompts of the mobile UI, which run on the calling thread. The desktop
 * prompt waits for the input queue and Swing, so it is not covered here.
 */
public class AffectedCardsPromptShould {

    /** One prompt as the UI got it. {@code affected} is null for the one-card prompt. */
    private record Prompt(CardView card, List<CardView> affected) {
    }

    private final List<Prompt> prompts = new ArrayList<>();
    private HumanControlledGame g;

    private void newGame(final boolean answer, final Runnable whileAsking) {
        prompts.clear();
        g = new HumanControlledGame();
        final IGuiGame gui = g.gui.asGui();
        Mockito.doReturn(true).when(gui).isLibgdxPort();
        Mockito.doAnswer(invocation -> {
            final List<CardView> affected = invocation.getArgument(1);
            prompts.add(new Prompt(invocation.getArgument(0), new ArrayList<>(affected)));
            whileAsking.run();
            return answer;
        }).when(gui).confirmWithCards(any(), any(), any(), anyBoolean(), any());
        Mockito.doAnswer(invocation -> {
            prompts.add(new Prompt(invocation.getArgument(0), null));
            whileAsking.run();
            return answer;
        }).when(gui).confirm(any(), any(), anyBoolean(), any());
    }

    private void newGame() {
        newGame(false, () -> { });
    }

    private Card permanent(final Player owner, final String name) {
        final Card card = g.card(owner, name, "Types:Creature Beast", "PT:2/2");
        owner.getZone(ZoneType.Battlefield).add(card);
        return card;
    }

    private SpellAbility ability(final String script, final Card host) {
        final SpellAbility sa = AbilityFactory.getAbility(script, host);
        sa.setActivatingPlayer(g.human);
        return sa;
    }

    private void confirm(final SpellAbility sa, final Card cardToShow, final List<?> affected) {
        g.controller.confirmAction(sa, null, "Do it?", new ArrayList<>(), cardToShow,
                PlayerController.affectedCardsParams(affected));
    }

    @Test
    public void showTheHostAndTheOneAffectedCard() {
        newGame();
        final Card host = permanent(g.human, "Host");
        final Card other = permanent(g.opponent, "Other");

        confirm(ability("DB$ Draw", host), null, List.of(other));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(other.getView())));
    }

    @Test
    public void preferTheAffectedCardsOverTheOneCardPreview() {
        newGame();
        final Card host = permanent(g.human, "Host");
        final Card other = permanent(g.opponent, "Other");

        confirm(ability("DB$ Draw", host), other, List.of(other));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(other.getView())));
    }

    @Test
    public void notShowTheHostTwice() {
        newGame();
        final Card host = permanent(g.human, "Paladin");
        final Card ally = permanent(g.human, "Ally");

        confirm(ability("DB$ Draw", host), null, List.of(host, ally));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(ally.getView())));
    }

    @Test
    public void listARepeatedCardOnceInItsFirstPosition() {
        newGame();
        final Card host = permanent(g.human, "Host");
        final Card first = permanent(g.human, "First");
        final Card second = permanent(g.human, "Second");

        confirm(ability("DB$ Draw", host), null, List.of(second, first, second, first));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(second.getView(), first.getView())));
    }

    @Test
    public void openNoGridWhenTheHostIsTheOnlyAffectedCard() {
        newGame();
        final Card host = permanent(g.human, "Host");

        confirm(ability("DB$ Draw", host), null, List.of(host, host));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void openNoGridWhenOnlyPlayersAreAffected() {
        newGame();
        final Card host = permanent(g.human, "Host");

        confirm(ability("DB$ Draw", host), null, List.of(g.human, g.opponent));

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void showEveryCardTargetOfOptionalDamageButNoPlayer() {
        newGame();
        final Card host = permanent(g.human, "Host");
        final Card first = permanent(g.opponent, "First");
        final Card second = permanent(g.opponent, "Second");
        final SpellAbility sa = ability(
                "DB$ DealDamage | ValidTgts$ Any | TargetMin$ 1 | TargetMax$ 3 | NumDmg$ 1 | OptionalDecider$ You", host);
        sa.getTargets().add(first);
        sa.getTargets().add(g.opponent);
        sa.getTargets().add(second);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(first.getView(), second.getView())));
    }

    @Test
    public void showTheHostWhenAskingToSacrificeIt() {
        newGame();
        final Card host = permanent(g.human, "Host");
        final SpellAbility sa = ability("DB$ Sacrifice | Optional$ True", host);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
        assertThat(host.isInPlay()).isTrue();
    }

    @Test
    public void notPresentSacrificeCandidatesAsAffected() {
        newGame();
        final Card host = permanent(g.human, "Host");
        permanent(g.human, "First Candidate");
        permanent(g.human, "Second Candidate");
        final SpellAbility sa = ability("DB$ Sacrifice | SacValid$ Creature | Defined$ You | Optional$ True", host);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void showTheHostWhenAskingToAbandonIt() {
        newGame();
        final Card host = permanent(g.human, "Scheme");
        final SpellAbility sa = ability("DB$ Abandon | Optional$ True", host);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void showOnlyTheHostBeforeTheCreatureToEncodeOntoIsChosen() {
        newGame();
        final Card host = permanent(g.human, "Cipher Card");
        permanent(g.human, "Candidate");
        final SpellAbility sa = ability("DB$ Encode", host);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void showAHiddenPreviewCardOnlyWhileAskingAndAfterADecline() {
        final Card[] hidden = new Card[1];
        final List<Boolean> visibleWhileAsking = new ArrayList<>();
        newGame(false, () -> visibleWhileAsking.add(hidden[0].getView().canBeShownTo(g.human.getView())));
        final Card host = permanent(g.human, "Host");
        hidden[0] = g.card(g.opponent, "Hidden", "Types:Creature Beast", "PT:1/1");
        g.opponent.getZone(ZoneType.Library).add(hidden[0]);

        confirm(ability("DB$ Draw", host), hidden[0], List.of(hidden[0]));

        assertThat(visibleWhileAsking).containsExactly(true);
        assertThat(prompts).containsExactly(new Prompt(host.getView(), List.of(hidden[0].getView())));
        assertThat(hidden[0].getView().canBeShownTo(g.human.getView())).isFalse();
    }

    @Test
    public void keepTheCardSecretWhenAskingToRevealItUnseen() {
        final Card[] top = new Card[1];
        final List<Boolean> visibleWhileAsking = new ArrayList<>();
        newGame(false, () -> visibleWhileAsking.add(top[0].getView().canBeShownTo(g.human.getView())));
        final Card host = permanent(g.human, "Host");
        top[0] = g.card(g.human, "Unseen", "Types:Creature Beast", "PT:1/1");
        g.human.getZone(ZoneType.Library).add(top[0]);
        final SpellAbility sa = ability("DB$ PeekAndReveal | NoPeek$ True | RevealOptional$ True", host);

        sa.getApi().getSpellEffect().resolve(sa);

        assertThat(visibleWhileAsking).containsExactly(false);
        assertThat(prompts).containsExactly(new Prompt(host.getView(), null));
    }

    @Test
    public void showTheTargetBesideTheHostWhenPayingACost() {
        newGame();
        final Card stripMine = permanent(g.human, "Mine");
        final Card land = permanent(g.opponent, "Target Land");
        final SpellAbility sa = ability("AB$ Destroy | Cost$ T | ValidTgts$ Permanent", stripMine);
        sa.getTargets().add(land);

        g.controller.confirmPayment(null, "Sacrifice Mine?", sa);

        assertThat(prompts).containsExactly(new Prompt(stripMine.getView(), List.of(land.getView())));
    }

    @Test
    public void tellIdenticalCardsApart() {
        newGame();
        final Card first = permanent(g.human, "Soldier");
        final Card second = permanent(g.human, "Soldier");

        assertThat(AffectedCardsGrid.idLabel(first.getView())).isEqualTo("ID " + first.getId());
        assertThat(AffectedCardsGrid.idLabel(second.getView())).isNotEqualTo(AffectedCardsGrid.idLabel(first.getView()));
    }
}
