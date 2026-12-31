package forge.game.combat;

import com.google.common.collect.Table;
import forge.card.ColorSet;
import forge.card.GamePieceType;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameEntityCounterTable;
import forge.game.IEntityMap;
import forge.game.card.Card;
import forge.game.card.CardCopyService;
import forge.game.card.CardDamageTable;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.Ability;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Combat damage on the stack, as before Magic 2010. Rule numbers are from the Comprehensive Rules of May 2009.
 * It isn't a spell or ability, so it can't be targeted or countered (310.3).
 */
public class CombatDamageAbility extends Ability implements Cloneable {
    private final CardDamageTable assigned;
    private final Map<Card, Card> sourceLKI = new HashMap<>();
    private final List<Runnable> afterDealt = new ArrayList<>();

    public CombatDamageAbility(final Game game, final Player attacker, final CardDamageTable assigned) {
        super(host(game, attacker), new Cost(ManaCost.ZERO, true));
        this.assigned = assigned;
        for (Card source : assigned.rowKeySet()) {
            sourceLKI.put(source, CardCopyService.getLKICopy(source));
        }
        setActivatingPlayer(attacker);
        setStackDescription(describe());
    }

    // the object on the stack is no card: it is shown as an effect, as Forge shows other objects the rules make
    private static Card host(final Game game, final Player attacker) {
        final Card c = new Card(game.nextCardId(), game);
        c.setName("Combat Damage");
        c.setGamePieceType(GamePieceType.EFFECT);
        c.setColor(ColorSet.C);
        c.setOwner(attacker);
        c.setGameTimestamp(game.getNextTimestamp());
        return c;
    }

    private String describe() {
        final StringBuilder sb = new StringBuilder("Combat damage: ");
        boolean first = true;
        for (Table.Cell<Card, GameEntity, Integer> cell : assigned.cellSet()) {
            if (!first) {
                sb.append("; ");
            }
            first = false;
            sb.append(cell.getRowKey()).append(" assigns ").append(cell.getValue()).append(" to ").append(cell.getColumnKey());
        }
        return sb.append(".").toString();
    }

    public CardDamageTable getAssigned() {
        return assigned;
    }

    @Override
    public boolean isCombatDamage() {
        return true;
    }

    @Override
    public String yieldKey() {
        return getHostCard().getName();
    }

    @Override
    public boolean canPlay() {
        return false;
    }

    @Override
    public boolean canBeTargetedBy(final SpellAbility sa) {
        return false;
    }

    @Override
    public boolean isCounterableBy(final SpellAbility sa) {
        return false;
    }

    @Override
    public void resolve() {
        final Game game = getHostCard().getGame();
        final CardDamageTable dealt = new CardDamageTable();
        for (Table.Cell<Card, GameEntity, Integer> cell : assigned.cellSet()) {
            final GameEntity recipient = recipient(game, cell.getColumnKey());
            if (recipient != null) {
                dealt.put(source(game, cell.getRowKey()), recipient, cell.getValue());
            }
        }
        game.copyLastState();
        game.getAction().dealDamage(true, dealt, new CardDamageTable(), new GameEntityCounterTable(), null);
        // copy last state again for dying replacement effects
        game.copyLastState();
        afterDealt.forEach(Runnable::run);
    }

    /** An effect on the damage of a creature that assigned some lasts until it's dealt, even if the creature leaves first. */
    public boolean delays(final Trigger ending, final Object moved, final Runnable run) {
        final Card effect = ending.getHostCard();
        return assigned.containsRow(moved) && effect.isImmutable() && effect.getGame().getStack().getResolvingAbility() != this
                && effect.getReplacementEffects().anyMatch(re -> re.getMode() == ReplacementType.DamageDone
                        && re.getParamOrDefault("ValidSource", "").matches(".*Is(Remembered|Imprinted).*"))
                && afterDealt.add(run);
    }

    // 310.4c: a creature (or planeswalker or battle) that has left play, or isn't one any more, is dealt none
    private static GameEntity recipient(final Game game, final GameEntity assignedTo) {
        if (assignedTo instanceof Player p) {
            return p.isInGame() ? p : null;
        }
        final Card c = (Card) assignedTo;
        final Card now = game.getCardState(c, null);
        if (now == null || !now.isInZone(ZoneType.Battlefield) || now.isPhasedOut() || !now.equalsWithGameTimestamp(c)) {
            return null;
        }
        return now.isCreature() || now.isPlaneswalker() || now.isBattle() ? now : null;
    }

    public void updateLKI(final Card source) {
        sourceLKI.computeIfPresent(source, (k, lki) -> lki.equalsWithGameTimestamp(source) ? CardCopyService.getLKICopy(source) : lki);
    }

    // 310.4b: the source is the creature as it currently exists, or as it most recently existed if it left play
    public Card source(final Game game, final Card source) {
        final Card now = game.getCardState(source, null);
        if (now != null && now.isInZone(ZoneType.Battlefield) && !now.isPhasedOut() && now.equalsWithGameTimestamp(source)) {
            return now;
        }
        final Card lki = game.getChangeZoneLKIInfo(source);
        return lki != source ? lki : sourceLKI.get(source);
    }

    /** This combat damage in a copy of the game; what the copy doesn't have is left out. */
    public CombatDamageAbility copyTo(final IEntityMap map) {
        final CardDamageTable copied = new CardDamageTable();
        for (Table.Cell<Card, GameEntity, Integer> cell : assigned.cellSet()) {
            final Card source = map.map(cell.getRowKey());
            final GameEntity recipient = map.map(cell.getColumnKey());
            if (source != null && recipient != null
                    && (!(recipient instanceof Card c) || c.equalsWithGameTimestamp((Card) cell.getColumnKey()))) {
                copied.put(source, recipient, cell.getValue());
            }
        }
        return new CombatDamageAbility(map.getGame(), map.map(getActivatingPlayer()), copied);
    }
}
