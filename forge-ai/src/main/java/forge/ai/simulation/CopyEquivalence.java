package forge.ai.simulation;

import com.google.common.collect.Multiset;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.card.CounterType;
import forge.game.combat.Combat;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetChoices;
import forge.game.staticability.StaticAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;

// compares a game with its copy through the copier's original-to-copy mapping; call it before HiddenInfoShuffler runs
public final class CopyEquivalence {
    // facts this check cannot read yet
    public static final List<String> UNCHECKED = Collections.unmodifiableList(java.util.Arrays.asList(
            "waiting triggers", "delayed triggers", "replacement/prevention effect contents", "damage assignment order"));

    private static final ZoneType[] ZONES = {
        ZoneType.Hand, ZoneType.Library, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Battlefield, ZoneType.Command
    };

    // makes FlatMC reject a rollout whose copy differs (-Dflatmc.verifyCopy=true), off because it costs two game descriptions per rollout
    public static final boolean VERIFY = Boolean.getBoolean("flatmc.verifyCopy");

    private CopyEquivalence() { }

    // true if the copy may be used, otherwise counts its differences in SimAudit
    public static boolean passes(final Game orig, final Game copy, final GameCopier copier) {
        final List<String> differences = diff(orig, copy, copier);
        if (!differences.isEmpty()) {
            SimAudit.recordCopyDifferences(differences);
        }
        return differences.isEmpty();
    }

    // one line per difference, empty if the copy is equivalent
    public static List<String> diff(final Game orig, final Game copy, final GameCopier copier) {
        final Map<String, String> expected = signature(orig, o -> o, o -> o);
        final Map<String, String> actual = signature(copy, o -> (GameObject) copier.reverseFind(o), o -> (GameObject) copier.reverseFind(o));
        return diff(expected, actual);
    }

    static List<String> diff(final Map<String, String> expected, final Map<String, String> actual) {
        final List<String> result = new ArrayList<>();
        for (final Map.Entry<String, String> e : expected.entrySet()) {
            final String other = actual.get(e.getKey());
            if (!e.getValue().equals(other)) {
                result.add(e.getKey() + ": [" + e.getValue() + "] vs [" + other + "]");
            }
        }
        for (final String key : actual.keySet()) {
            if (!expected.containsKey(key)) {
                result.add(key + ": [" + null + "] vs [" + actual.get(key) + "]");
            }
        }
        return result;
    }

    // the key of a difference line without the identity of its object, e.g. "card.tapped", "effect.triggers", "player.life"
    public static String kindOf(final String line) {
        final int end = line.indexOf(": [");
        final String key = end < 0 ? line : line.substring(0, end);
        final int hash = key.lastIndexOf('#');
        if (hash >= 0) {
            return (key.startsWith("~") ? "effect." : "card.") + key.substring(hash + 1);
        }
        final int dot = key.indexOf('.');
        if (dot > 0 && key.charAt(0) == 'p' && Character.isDigit(key.charAt(1))) {
            return "player" + key.substring(dot).replaceAll("\\.(Hand|Library|Graveyard|Exile|Battlefield|Command)$", ".zone");
        }
        return key;
    }

    // describes a game as named facts, naming objects by the original object they stand for
    static Map<String, String> signature(final Game game, final Function<Card, GameObject> toOrigCard,
                                         final Function<Player, GameObject> toOrigPlayer) {
        final Labels labels = new Labels(toOrigCard, toOrigPlayer);
        final Map<String, String> sig = new LinkedHashMap<>();

        sig.put("game.monarch", labels.player(game.getMonarch()));
        sig.put("game.initiative", labels.player(game.getHasInitiative()));
        sig.put("game.turnOrder", playersInOrder(game, labels));
        sig.put("game.leftBattlefieldThisTurn", byName(labels, game.getLeftBattlefieldThisTurn()));
        sig.put("game.stack", stack(game, labels));
        sig.put("game.combat", combat(game.getCombat(), labels));

        for (final Player p : game.getPlayers()) {
            final String who = labels.player(p);
            sig.put(who + ".life", String.valueOf(p.getLife()));
            sig.put(who + ".poison", String.valueOf(p.getPoisonCounters()));
            sig.put(who + ".counters", counters(p.getCounters()));
            sig.put(who + ".speed", String.valueOf(p.getSpeed()));
            sig.put(who + ".landsPlayed", String.valueOf(p.getLandsPlayedThisTurn()));
            sig.put(who + ".drawnThisTurn", String.valueOf(p.getNumDrawnThisTurn()));
            sig.put(who + ".ringTempted", String.valueOf(p.getNumRingTemptedYou()));
            sig.put(who + ".ringBearer", labels.card(p.getRingBearer()));
            sig.put(who + ".theRing", labels.card(p.getTheRing()));
            sig.put(who + ".spellsCast", String.valueOf(p.getSpellsCastThisTurn()));
            sig.put(who + ".commanders", ordered(labels, p.getCommanders()));
            for (final ZoneType zone : ZONES) {
                final Iterable<Card> cards = p.getCardsIn(zone);
                // the order of a library (and of a graveyard) is part of the game, that of the other zones is not
                final boolean ordered = zone == ZoneType.Library || zone == ZoneType.Graveyard;
                sig.put(who + "." + zone, ordered ? ordered(labels, cards) : sorted(labels, cards));
                for (final Card c : cards) {
                    // the name and zone are only there to make a report readable, both games name them the same way
                    final String label = labels.card(c) + " " + c.getName() + "@" + zone;
                    for (final Map.Entry<String, String> field : fields(c, labels).entrySet()) {
                        sig.put(label + "#" + field.getKey(), field.getValue());
                    }
                }
            }
        }
        return sig;
    }

    // ---------------------------------------------------------------------------------------------- objects

    private static final class Labels {
        private final Function<Card, GameObject> toOrigCard;
        private final Function<Player, GameObject> toOrigPlayer;

        Labels(final Function<Card, GameObject> toOrigCard, final Function<Player, GameObject> toOrigPlayer) {
            this.toOrigCard = toOrigCard;
            this.toOrigPlayer = toOrigPlayer;
        }

        String card(final Card c) {
            if (c == null) {
                return "-";
            }
            // the stand-in for a defender that left the game
            if (c.getId() < 0 || "<Nothing>".equals(c.getName())) {
                return "<nothing>";
            }
            final GameObject o = toOrigCard.apply(c);
            // The command zone's effect cards are made anew in a copy: only their name can be the same.
            if (!(o instanceof Card) || c.isImmutable() || ((Card) o).isImmutable()) {
                return "~" + c.getName() + "/" + (c.getOwner() == null ? "-" : player(c.getOwner()));
            }
            return "c" + ((Card) o).getId();
        }

        String player(final Player p) {
            if (p == null) {
                return "-";
            }
            final GameObject o = toOrigPlayer.apply(p);
            return o instanceof Player ? "p" + ((Player) o).getId() : "p?" + p.getId();
        }

        String entity(final GameEntity e) {
            if (e instanceof Card) {
                return card((Card) e);
            }
            if (e instanceof Player) {
                return player((Player) e);
            }
            return e == null ? "-" : "?" + e;
        }
    }

    private static Map<String, String> fields(final Card c, final Labels labels) {
        final Map<String, String> f = new LinkedHashMap<>();
        f.put("name", c.getName());
        f.put("owner", labels.player(c.getOwner()));
        f.put("controller", labels.player(c.getController()));
        f.put("state", String.valueOf(c.getCurrentStateName()));
        f.put("faceDown", String.valueOf(c.isFaceDown()));
        // every face that is not up must still be there, or the card cannot transform back
        final TreeSet<String> faces = new TreeSet<>();
        for (final CardStateName name : c.getStates()) {
            faces.add(name.toString());
        }
        f.put("faces", faces.toString());
        f.put("type", String.valueOf(c.getType()));
        f.put("color", String.valueOf(c.getColor()));
        f.put("tapped", String.valueOf(c.isTapped()));
        f.put("pt", c.isCreature() ? c.getNetPower() + "/" + c.getNetToughness() : "-");
        f.put("sick", String.valueOf(c.isCreature() && c.hasSickness()));
        f.put("damage", String.valueOf(c.getDamage()));
        f.put("counters", counters(c.getCounters()));
        f.put("on", labels.entity(c.getEntityAttachedTo()));
        f.put("attached", sorted(labels, c.getAttachedCards()));
        // the number of each kind of ability is cheap to compare and shows a lost or doubled one
        f.put("abilities", c.getSpellAbilities().size() + "/" + c.getManaAbilities().size());
        f.put("triggers", String.valueOf(c.getTriggers().size()));
        f.put("statics", String.valueOf(c.getStaticAbilities().size()));
        if (c.isImmutable()) {
            // which statics an effect card has, to tell a lost one from a doubled one
            final List<String> statics = new ArrayList<>();
            for (final StaticAbility st : c.getStaticAbilities()) {
                statics.add(String.valueOf(st));
            }
            Collections.sort(statics);
            f.put("staticList", statics.toString());
        }
        f.put("replacements", String.valueOf(c.getReplacementEffects().size()));
        f.put("keywords", String.valueOf(c.getKeywords().size()));
        return f;
    }

    private static String counters(final Multiset<CounterType> counters) {
        final List<String> list = new ArrayList<>();
        for (final Multiset.Entry<CounterType> e : counters.entrySet()) {
            if (e.getCount() > 0) {
                list.add(e.getElement() + "=" + e.getCount());
            }
        }
        Collections.sort(list);
        return list.toString();
    }

    private static String sorted(final Labels labels, final Iterable<Card> cards) {
        final List<String> list = new ArrayList<>();
        for (final Card c : cards) {
            list.add(labels.card(c));
        }
        Collections.sort(list);
        return list.toString();
    }

    // a token that left the battlefield has no counterpart in the copy, so identity cannot be compared
    private static String byName(final Labels labels, final Iterable<Card> cards) {
        final List<String> list = new ArrayList<>();
        for (final Card c : cards) {
            list.add(c.getName() + "/" + labels.player(c.getOwner()));
        }
        Collections.sort(list);
        return list.toString();
    }

    private static String ordered(final Labels labels, final Iterable<Card> cards) {
        final List<String> list = new ArrayList<>();
        for (final Card c : cards) {
            list.add(labels.card(c));
        }
        return list.toString();
    }

    private static String playersInOrder(final Game game, final Labels labels) {
        final List<String> list = new ArrayList<>();
        for (final Player p : game.getPlayers()) {
            list.add(labels.player(p) + "/team" + p.getTeam());
        }
        return list.toString();
    }

    // ---------------------------------------------------------------------------------------------- stack and combat

    private static String stack(final Game game, final Labels labels) {
        final List<String> list = new ArrayList<>();
        for (final SpellAbilityStackInstance entry : game.getStack()) {
            final SpellAbility sa = entry.getSpellAbility();
            final StringBuilder sb = new StringBuilder();
            sb.append(sa.getHostCard() == null ? "-" : sa.getHostCard().getName());
            sb.append(" by ").append(labels.player(sa.getActivatingPlayer()));
            sb.append(" alt=").append(sa.getAlternativeCost());
            final TargetChoices targets = sa.getTargets();
            if (targets != null) {
                sb.append(" cards=").append(sorted(labels, targets.getTargetCards()));
                final List<String> players = new ArrayList<>();
                for (final Player p : targets.getTargetPlayers()) {
                    players.add(labels.player(p));
                }
                Collections.sort(players);
                sb.append(" players=").append(players);
            }
            list.add(sb.toString());
        }
        return list.toString();
    }

    private static String combat(final Combat combat, final Labels labels) {
        if (combat == null) {
            return "none";
        }
        final List<String> list = new ArrayList<>();
        for (final Map.Entry<Card, GameEntity> e : combat.getAttackersAndDefenders().entrySet()) {
            list.add(labels.card(e.getKey()) + "->" + labels.entity(e.getValue())
                    + " blockedBy=" + sorted(labels, combat.getBlockers(e.getKey())));
        }
        Collections.sort(list);
        return "attacker=" + labels.player(combat.getAttackingPlayer()) + " " + list;
    }
}
