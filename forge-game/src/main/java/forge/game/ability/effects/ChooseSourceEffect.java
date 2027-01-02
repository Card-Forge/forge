package forge.game.ability.effects;

import java.util.List;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.combat.CombatDamageAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetChoices;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.Localizer;

public class ChooseSourceEffect extends SpellAbilityEffect {
    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();

        sb.append(Lang.joinHomogenous(getTargetPlayers(sa)));

        sb.append(" chooses a source.");

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();
        final Game game = sa.getActivatingPlayer().getGame();

        final List<Player> tgtPlayers = getTargetPlayers(sa);

        CardCollection stackSources = new CardCollection();
        CardCollection referencedSources = new CardCollection();
        CardCollection commandZoneSources = new CardCollection();
        CardCollection sourcesToChooseFrom = new CardCollection();

        // Get the list of permanent cards
        CardCollectionView permanentSources = game.getCardsIn(ZoneType.Battlefield);

        // A source can be a face-up card in the command zone
        for (Card c : game.getCardsIn(ZoneType.Command)) {
            if (!c.isFaceDown()) {
                commandZoneSources.add(c);
            }
        }

        // Get the list of cards that produce effects on the stack
        for (SpellAbilityStackInstance stackinst : game.getStack()) {
            if (stackinst.getSpellAbility() instanceof CombatDamageAbility damage) {
                // 419.8a (May 2009): a creature that assigned combat damage, even if it has left
                for (Card c : damage.getAssigned().rowKeySet()) {
                    final Card source = damage.source(game, c);
                    referencedSources.add(source);
                    // the list holds one card per id, so it replaces the creature it came back as
                    permanentSources = CardLists.filter(permanentSources, p -> p == source || !p.equals(source));
                }
                continue;
            }
            stackSources.add(stackinst.getSourceCard());

            // Get the list of cards that are referenced by effects on the stack
            SpellAbility siSpellAbility = stackinst.getSpellAbility();
            for (Object c : siSpellAbility.getTriggeringObjects().values()) {
                if (c instanceof Card) {
                    if (!stackSources.contains(c)) {
                        referencedSources.add((Card) c);
                    }
                } else if (c instanceof CardCollectionView group) { // e.g. all attackers
                    referencedSources.addAll(group);
                }
            }
            for (TargetChoices targets : siSpellAbility.getAllTargetChoices()) {
                referencedSources.addAll(targets.getTargetCards());
            }
            for (Object c : siSpellAbility.getReplacingObjects().values()) {
                if (c instanceof Card) {
                    if (!stackSources.contains(c)) {
                        referencedSources.add((Card) c);
                    }
                }
            }
        }

        if (sa.hasParam("Choices")) {
            permanentSources = CardLists.getValidCards(permanentSources, sa.getParam("Choices"), host.getController(), host, sa);
            stackSources = CardLists.getValidCards(stackSources, sa.getParam("Choices"), host.getController(), host, sa);
            referencedSources = CardLists.getValidCards(referencedSources, sa.getParam("Choices"), host.getController(), host, sa);
            commandZoneSources = CardLists.getValidCards(commandZoneSources, sa.getParam("Choices"), host.getController(), host, sa);
        }

        Card divPermanentSources = new Card(-1, game);
        divPermanentSources.setName("--PERMANENTS:--");
        Card divStackSources = new Card(-2, game);
        divStackSources.setName("--SPELLS ON THE STACK:--");
        Card divReferencedSources = new Card(-3, game);
        divReferencedSources.setName("--OBJECTS REFERRED TO ON THE STACK:--");
        Card divCommandZoneSources = new Card(-4, game);
        divCommandZoneSources.setName("--CARDS IN THE COMMAND ZONE:--");

        if (!permanentSources.isEmpty()) {
            sourcesToChooseFrom.add(divPermanentSources);
            sourcesToChooseFrom.addAll(permanentSources);
        }
        if (!stackSources.isEmpty()) {
            sourcesToChooseFrom.add(divStackSources);
            sourcesToChooseFrom.addAll(stackSources);
        }
        if (!referencedSources.isEmpty()) {
            sourcesToChooseFrom.add(divReferencedSources);
            sourcesToChooseFrom.addAll(referencedSources);
        }
        if (!commandZoneSources.isEmpty()) {
            sourcesToChooseFrom.add(divCommandZoneSources);
            sourcesToChooseFrom.addAll(commandZoneSources);
        }

        if (sourcesToChooseFrom.isEmpty()) {
            return;
        }

        final int validAmount = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);

        for (final Player p : tgtPlayers) {
            if (!p.isInGame()) {
                continue;
            }
            final CardCollection chosen = new CardCollection();
            for (int i = 0; i < validAmount; i++) {
                if (!hasSourceLeft(sourcesToChooseFrom)) {
                    break;
                }
                final String choiceTitle = sa.hasParam("ChoiceTitle") ? sa.getParam("ChoiceTitle") : Localizer.getInstance().getMessage("lblChooseSource") + " ";
                Card o = null;
                do {
                    o = p.getController().chooseSingleEntityForEffect(sourcesToChooseFrom, sa, choiceTitle, null);
                } while (o == null || o.getName().startsWith("--"));
                chosen.add(o);
                sourcesToChooseFrom.remove(o);
            }
            host.setChosenCards(chosen);
            if (sa.hasParam("RememberChosen")) {
                host.addRemembered(chosen);
            }
        }
    }

    /**
     * The pool also holds the "--PERMANENTS:--" style section headers, which cannot be picked and are never
     * removed, so an empty pool is not the same as one with nothing left to choose.
     */
    private static boolean hasSourceLeft(final CardCollectionView pool) {
        for (final Card c : pool) {
            if (!c.getName().startsWith("--")) {
                return true;
            }
        }
        return false;
    }
}
