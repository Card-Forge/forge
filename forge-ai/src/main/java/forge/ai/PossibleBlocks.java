package forge.ai;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.google.common.collect.Sets;

import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.staticability.StaticAbilityBlockRestrict;
import forge.game.staticability.StaticAbilityMustBlock;

/**
 * Finds the blocks a defending team may declare against a whole attack, by trying every assignment of its creatures:
 * the block has to obey all restrictions (CR 509.1b) and, among those that do, meet as many requirements as any of
 * them (CR 509.1c). Needed where there are requirements to weigh, or one block depends on another.
 */
final class PossibleBlocks {
    private static final int MAX_ASSIGNMENTS = 5000;

    private final Combat combat;
    private final Card attacker;
    private final Player defendingPlayer;
    private final List<Card> blockers = new ArrayList<>();
    /** For each of {@link #blockers}, the sets of attackers it can block at once, including none. */
    private final List<List<Set<Card>>> choices = new ArrayList<>();
    private final int maxTeamBlockers;
    private final Set<Set<Card>> found = new LinkedHashSet<>();
    private int mostRequirements = -1;
    private int assignmentsTried;
    private boolean tooManyAssignments;

    private PossibleBlocks(final Combat combat, final Card attacker, final Player defendingPlayer) {
        this.combat = combat;
        this.attacker = attacker;
        this.defendingPlayer = defendingPlayer;
        this.maxTeamBlockers = StaticAbilityBlockRestrict.blockRestrictNum(defendingPlayer);
    }

    /** Whether any attacker or defender has a rule that makes some blocks legal only along with others, or not at all. */
    static boolean isNeeded(final Combat combat, final Player defendingPlayer) {
        for (final Card a : combat.getAttackers()) {
            if (a.hasStartOfKeyword("All creatures able to block CARDNAME do so.")
                    || a.hasStartOfKeyword("CARDNAME must be blocked")
                    || a.hasStartOfKeyword("MustBeBlockedBy")) {
                return true;
            }
        }
        for (final Player p : defendingPlayer.getSharedTeam()) {
            for (final Card c : p.getCreaturesInPlay()) {
                if (!c.getMustBlockCards().isEmpty() || StaticAbilityMustBlock.blocksEachCombatIfAble(c)
                        || c.hasKeyword("CARDNAME can't attack or block alone.")
                        || c.hasKeyword("CARDNAME can't block alone.")
                        || c.hasKeyword("CARDNAME can't block unless at least two other creatures block.")
                        || c.hasKeyword("CARDNAME can't block unless a creature with greater power also blocks.")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Every group of creatures that blocks {@code attacker} in some legal block, or null if there are too many
     * assignments to try.
     *
     * @param combat a hypothetical combat holding the whole attack and no blockers; it is left that way
     */
    static Set<Set<Card>> against(final Card attacker, final Combat combat, final Player defendingPlayer) {
        final PossibleBlocks search = new PossibleBlocks(combat, attacker, defendingPlayer);
        for (final Player p : defendingPlayer.getSharedTeam()) {
            for (final Card blocker : p.getCreaturesInPlay()) {
                final Set<Card> able = new LinkedHashSet<>();
                for (final Card a : combat.getAttackers()) {
                    if (combat.getDefendingPlayerRelatedTo(a).sharesTeamWith(p) && CombatUtil.canBlock(a, blocker)) {
                        able.add(a);
                    }
                }
                if (able.isEmpty()) {
                    continue;
                }
                final int most = blocker.canBlockAny() ? able.size() : 1 + blocker.canBlockAdditional();
                if (most > 1 && able.size() > 10) {
                    return null;
                }
                final List<Set<Card>> options = new ArrayList<>();
                options.add(Set.of());
                for (int size = 1; size <= Math.min(most, able.size()); size++) {
                    options.addAll(Sets.combinations(able, size));
                }
                search.blockers.add(blocker);
                search.choices.add(options);
            }
        }
        search.assign(0, 0);
        return search.tooManyAssignments ? null : search.found;
    }

    private void assign(final int index, final int assignedBlockers) {
        if (tooManyAssignments) {
            return;
        }
        if (index == blockers.size()) {
            if (++assignmentsTried > MAX_ASSIGNMENTS) {
                tooManyAssignments = true;
                return;
            }
            consider();
            return;
        }
        final Card blocker = blockers.get(index);
        for (final Set<Card> blocked : choices.get(index)) {
            // A blocker assigned to multiple attackers is still only one creature in the defending team's block.
            // Prune branches that would exceed the team-wide limit before exploring their remaining assignments.
            if (!blocked.isEmpty() && assignedBlockers >= maxTeamBlockers) {
                continue;
            }
            for (final Card a : blocked) {
                combat.addBlocker(a, blocker);
            }
            assign(index + 1, assignedBlockers + (blocked.isEmpty() ? 0 : 1));
            for (final Card a : blocked) {
                combat.removeBlockAssignment(a, blocker);
            }
            if (tooManyAssignments) {
                return;
            }
        }
    }

    private void consider() {
        if (CombatUtil.validateTeamBlock(combat, defendingPlayer) != null) {
            return;
        }
        final int met = requirementsMet();
        if (met < mostRequirements) {
            return;
        }
        if (met > mostRequirements) {
            mostRequirements = met;
            found.clear();
        }
        found.add(new HashSet<>(combat.getBlockers(attacker)));
    }

    private int requirementsMet() {
        int met = 0;
        for (final Card a : combat.getAttackers()) {
            // a player is never required to pay a cost to block
            final List<Card> blocking = new ArrayList<>(combat.getBlockers(a));
            blocking.removeIf(b -> CombatUtil.getBlockCost(b.getGame(), b, a) != null);

            if (a.hasStartOfKeyword("CARDNAME must be blocked if able.") && !blocking.isEmpty()) {
                met++;
            }
            if (a.hasStartOfKeyword("CARDNAME must be blocked by exactly one creature if able.") && blocking.size() == 1) {
                met++;
            }
            if (a.hasStartOfKeyword("CARDNAME must be blocked by two or more creatures if able.") && blocking.size() >= 2) {
                met++;
            }
            if (a.hasStartOfKeyword("All creatures able to block CARDNAME do so.")) {
                met += blocking.size();
            }
            for (final KeywordInterface inst : a.getKeywords()) {
                final String keyword = inst.getOriginal();
                if (keyword.startsWith("MustBeBlockedByAll")) {
                    final String valid = keyword.split(":")[1];
                    met += (int) blocking.stream().filter(b -> b.isValid(valid, null, null, null)).count();
                } else if (keyword.startsWith("MustBeBlockedBy ")) {
                    final String valid = keyword.substring("MustBeBlockedBy ".length());
                    if (blocking.stream().anyMatch(b -> b.isValid(valid, null, null, null))) {
                        met++;
                    }
                }
            }
            for (final Card b : blocking) {
                if (b.getMustBlockCards().contains(a)) {
                    met++;
                }
            }
        }
        for (final Card b : blockers) {
            if (StaticAbilityMustBlock.blocksEachCombatIfAble(b) && combat.getAttackersBlockedBy(b).stream()
                    .anyMatch(a -> CombatUtil.getBlockCost(b.getGame(), b, a) == null)) {
                met++;
            }
        }
        return met;
    }
}
