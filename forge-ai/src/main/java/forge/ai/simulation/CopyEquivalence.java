package forge.ai.simulation;

import com.google.common.collect.Multiset;
import com.google.common.collect.Table;
import forge.card.CardStateName;
import forge.game.CardTraitBase;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.card.Card;
import forge.game.card.ActivationTable;
import forge.game.card.CardState;
import forge.game.card.CounterType;
import forge.game.combat.Combat;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.Mana;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetChoices;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

// compares a game with its copy through the copier's original-to-copy mapping; call it before HiddenInfoShuffler runs
public final class CopyEquivalence {
    // facts this check cannot read yet
    public static final List<String> UNCHECKED = Collections.unmodifiableList(java.util.Arrays.asList(
            "waiting triggers", "delayed triggers set up by an effect that waits for a later turn (the copier cannot see them yet)", "replacement/prevention effect runtime state", "damage assignment order",
            "effects with a duration other than this turn, this combat or while their host is in play", "activation history of granted abilities",
            "priority", "pending decisions", "temporary control with an end that the copier does not know (a static-command check, an unattached source, the end of your next turn)",
            "cleanup of command-zone effects that carry no EffectDuration (only shields, skipped phases, Amass, Reconfigure, Unearth and the marked ones end in the copy)"));

    private static final ZoneType[] ZONES = {
        ZoneType.Hand, ZoneType.Library, ZoneType.Graveyard, ZoneType.Exile, ZoneType.Battlefield, ZoneType.Command
    };

    private CopyEquivalence() { }

    // one line per difference, empty if the copy is equivalent
    public static List<String> diff(final Game orig, final Game copy, final GameCopier copier) {
        final Map<String, String> expected = signature(orig, o -> o, o -> o);
        final Map<String, String> actual = signature(copy, o -> (GameObject) copier.reverseFind(o), o -> (GameObject) copier.reverseFind(o));
        final List<String> result = diff(expected, actual);
        for (final String issue : copier.getIssues()) {
            result.add("copier." + issue + ": [supported] vs [unsupported" + (copier.getIssueDetails(issue).isEmpty() ? "" : " " + copier.getIssueDetails(issue)) + "]");
        }
        return result;
    }

    // "[a] vs [b]", and for long texts only what surrounds the first place where they differ (what is shown is cut short)
    private static String windowAroundDifference(final String a, final String b) {
        if (b == null || Math.max(a.length(), b.length()) <= 240) {
            return "[" + a + "] vs [" + b + "]";
        }
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        final int from = Math.max(0, i - 60);
        // the position goes last: what comes before the first ": [" is what groups the differences
        return "[" + (from > 0 ? "..." : "") + a.substring(from, Math.min(a.length(), i + 120)) + "] vs ["
                + (from > 0 ? "..." : "") + b.substring(from, Math.min(b.length(), i + 120)) + "] (differ at " + i + " of "
                + a.length() + "/" + b.length() + ")";
    }

    static List<String> diff(final Map<String, String> expected, final Map<String, String> actual) {
        final List<String> result = new ArrayList<>();
        for (final Map.Entry<String, String> e : expected.entrySet()) {
            final String other = actual.get(e.getKey());
            if (!e.getValue().equals(other)) {
                result.add(e.getKey() + ": " + windowAroundDifference(e.getValue(), other));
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
        sig.put("game.phase", game.getPhaseHandler().getPhase() + "/" + game.getPhaseHandler().getTurn() + "/"
                + labels.player(game.getPhaseHandler().getPlayerTurn()));
        sig.put("game.leftBattlefieldThisTurn", byName(labels, game.getLeftBattlefieldThisTurn()));
        sig.put("game.stack", stack(game, labels));
        sig.put("game.delayedTriggers", delayedTriggers(game, labels));
        sig.put("game.combat", combat(game.getCombat(), labels));

        for (final Player p : game.getPlayers()) {
            final String who = labels.player(p);
            sig.put(who + ".life", String.valueOf(p.getLife()));
            sig.put(who + ".poison", String.valueOf(p.getPoisonCounters()));
            sig.put(who + ".counters", counters(p.getCounters()));
            sig.put(who + ".speed", String.valueOf(p.getSpeed()));
            sig.put(who + ".landsPlayed", String.valueOf(p.getLandsPlayedThisTurn()));
            sig.put(who + ".drawnThisTurn", String.valueOf(p.getNumDrawnThisTurn()));
            sig.put(who + ".mana", mana(p, game));
            sig.put(who + ".keywords", keywords(p.getKeywords()));
            sig.put(who + ".commanderDamage", commanderDamage(p, labels));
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
            // a card the copy made anew has no counterpart: only its name can be the same
            if (!(o instanceof Card)) {
                return "~" + c.getName() + "/" + (c.getOwner() == null ? "-" : player(c.getOwner()));
            }
            return (((Card) o).isImmutable() ? "~" : "c") + ((Card) o).getId();
        }

        /**
         * A card that something refers to: by its counterpart when it is in a zone, and by what it was when it is not (a token
         * that was sacrificed, a card the game no longer has: the copy made it anew, so it has no original to be labelled by).
         */
        String ref(final Card c) {
            if (c == null) {
                return "-";
            }
            // a card the game no longer has (a token that ceased to exist, whose object may still name a zone) is told by what it was;
            // a stale object of a card that moved on (the spell that became the permanent) is still that card
            if (c.getGame() == null || c.getGame().findById(c.getId()) == null) {
                return "last-known " + c.getName() + "/" + (c.getOwner() == null ? "-" : player(c.getOwner()));
            }
            return card(c);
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

    // each mana with where it came from, and whether that is this game
    private static String mana(final Player p, final Game game) {
        final List<String> list = new ArrayList<>();
        for (final Mana m : p.getManaPool()) {
            // the mana holds a last-known copy of its source: the id says which card, the game that it is not the other game's
            final AbilityManaPart part = m.getManaAbility();
            // what the mana may pay for, what it adds and what it does when it is spent
            final String config = part == null ? "-" : part.getManaRestrictions() + "|" + part.getExtraManaRestriction() + "|"
                    + part.getKeywords() + "|" + part.getAddsKeywordsType() + "|" + part.getAddsKeywordsUntil() + "|"
                    + part.getTriggersWhenSpentName() + "=" + part.getTriggerWhenSpentScript() + "|" + part.isPersistentMana() + "|"
                    + part.isCombatMana() + "|" + part.getAddsCounters() + "|" + part.getCannotCounterSpell()
                    // the ability that made it: the trigger takes it as its spawning ability
                    + "|" + (part.getSourceSA() == null ? "-" : fingerprint(part.getSourceSA()));
            list.add(m.getColor() + "@" + m.getSourceCard().getId() + (m.getSourceCard().getGame() == game ? "" : " OTHER GAME")
                    + (m.isSnow() ? " snow" : "") + " " + config);
        }
        Collections.sort(list);
        return list.toString();
    }

    private static String keywords(final Iterable<KeywordInterface> keywords) {
        final List<String> list = new ArrayList<>();
        for (final KeywordInterface kw : keywords) {
            list.add(kw.getOriginal());
        }
        Collections.sort(list);
        return list.toString();
    }

    // how often each ability ran this turn, this game and resolved this turn
    private static String activations(final Card c) {
        final List<String> list = new ArrayList<>();
        addActivations("turn", c.getAbilityActivatedThisTurn(), list);
        addActivations("game", c.getAbilityActivatedThisGame(), list);
        addActivations("resolved", c.getAbilityResolvedThisTurn(), list);
        Collections.sort(list);
        return list.toString();
    }

    private static void addActivations(final String name, final ActivationTable table, final List<String> list) {
        for (final Table.Cell<SpellAbility, Optional<StaticAbility>, Multiset<Player>> cell : table.cellSet()) {
            if (!GameCopier.activationMatters(cell.getRowKey())) {
                continue;
            }
            final List<String> activators = new ArrayList<>();
            for (final Multiset.Entry<Player> e : cell.getValue().entrySet()) {
                // an activation with no player on record is possible: count it, do not fail the audit on it
                activators.add((e.getElement() == null ? "-" : String.valueOf(e.getElement().getId())) + "x" + e.getCount());
            }
            Collections.sort(activators);
            list.add(name + " " + fingerprint(cell.getRowKey()) + " by " + activators);
        }
    }

    private static String commanderDamage(final Player p, final Labels labels) {
        final List<String> list = new ArrayList<>();
        for (final Map.Entry<Card, Integer> e : p.getCommanderDamage()) {
            list.add(labels.card(e.getKey()) + "=" + e.getValue());
        }
        Collections.sort(list);
        return list.toString();
    }

    // the script parameters decide what an ability does, so those are compared, in a fixed order
    private static String fingerprint(final CardTraitBase t) {
        final Map<String, String> params = t.getMapParams() == null ? null : new TreeMap<>(t.getMapParams());
        if (params != null) {
            // only how the ability reads: the copy has the card's own, the game may have made its own for an alternative cost
            params.keySet().removeAll(java.util.Arrays.asList("CostDesc", "PrecostDesc", "AfterDescription"));
        }
        final StringBuilder sb = new StringBuilder(params == null ? "-" : params.toString());
        if (t instanceof SpellAbility) {
            // what is paid and what follows are built from the script, but can differ in the copy
            final SpellAbility sa = (SpellAbility) t;
            sb.append(" cost=").append(sa.getPayCosts());
            // the chain of a charm is the modes that were chosen, which the card in hand does not have: not part of the card
            if (sa.getSubAbility() != null && sa.getApi() != forge.game.ability.ApiType.Charm) {
                sb.append(" -> ").append(fingerprint(sa.getSubAbility()));
            }
            sb.append(" limits=").append(sa.getRestrictions() == null ? "-" : sa.getRestrictions().getLimitToCheck())
                    .append('/').append(sa.getConditions() == null ? "-" : sa.getConditions().getLimitToCheck());
            final Map<String, SpellAbility> additional = sa.getAdditionalAbilities();
            if (additional != null && !additional.isEmpty()) {
                final TreeMap<String, String> sorted = new TreeMap<>();
                for (final Map.Entry<String, SpellAbility> e : additional.entrySet()) {
                    sorted.put(e.getKey(), fingerprint(e.getValue()));
                }
                sb.append(" additional=").append(sorted);
            }
        }
        return sb.toString();
    }

    private static String fingerprints(final Iterable<? extends CardTraitBase> traits) {
        final List<String> list = new ArrayList<>();
        for (final CardTraitBase t : traits) {
            list.add(fingerprint(t));
        }
        Collections.sort(list);
        return list.toString();
    }

    private static String triggers(final Iterable<Trigger> triggers) {
        final List<String> list = new ArrayList<>();
        for (final Trigger t : triggers) {
            final CardTraitBase executed = t.getOverridingAbility();
            list.add(fingerprint(t) + (executed == null ? "" : " -> " + fingerprint(executed)));
        }
        Collections.sort(list);
        return list.toString();
    }

    private static Map<String, String> fields(final Card c, final Labels labels) {
        final Map<String, String> f = new LinkedHashMap<>();
        f.put("name", c.getName());
        f.put("owner", labels.player(c.getOwner()));
        f.put("controller", labels.player(c.getController()));
        final List<String> temp = new ArrayList<>();
        for (final Map.Entry<Long, Player> t : c.getTempControllers().entrySet()) {
            temp.add(labels.player(t.getValue()) + " until " + c.getTempControllerEnd(t.getKey()));
        }
        f.put("tempControllers", temp.toString());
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
        f.put("abilities", fingerprints(c.getSpellAbilities()) + "/" + fingerprints(c.getManaAbilities()));
        f.put("triggers", triggers(c.getTriggers()));
        f.put("statics", fingerprints(c.getStaticAbilities()));
        f.put("replacements", fingerprints(c.getReplacementEffects()));
        f.put("keywords", keywords(c.getKeywords()));
        // a card with several faces (the speed effect) must have each of them right, not only the one that is up
        if (faces.size() > 1) {
            for (final CardStateName name : c.getStates()) {
                final CardState face = c.getOriginalState(name);
                f.put("face " + name, fingerprints(face.getSpellAbilities()) + triggers(face.getTriggers())
                        + fingerprints(face.getStaticAbilities()) + fingerprints(face.getReplacementEffects())
                        + new TreeMap<>(face.getSVars()));
            }
        }
        f.put("classLevel", String.valueOf(c.getClassLevel()));
        // how it was cast, which "dashed", "escaped" and "kicked" read
        final SpellAbility cast = c.getCastSA();
        f.put("cast", castState(c, labels));
        final List<String> imprinted = new ArrayList<>();
        for (final Card i : c.getImprintedCards()) {
            imprinted.add(labels.ref(i));
        }
        Collections.sort(imprinted);
        f.put("imprinted", imprinted.toString());
        // what the abilities read when they run, with the values that effects changed over the card's own
        f.put("chosenMode", c.getChosenMode());
        f.put("damageHistory", c.getDamageHistory().getHasdealtDamagetoAny() + "/" + c.getDamageHistory().getHasdealtCombatDamagetoAny()
                + "/" + c.getDamageHistory().getAttacksThisGame());
        f.put("svars", c.getEffectiveSVars().toString());
        f.put("activations", activations(c));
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

    // the delayed triggers that wait for their event, by what they are and what they remember
    // how a permanent was cast: from where, at what alternative cost, with which optional ones, and the cards that paid for it
    private static String castState(final Card c, final Labels labels) {
        final SpellAbility cast = c.getCastSA();
        final StringBuilder sb = new StringBuilder(c.getCastFrom() == null ? "-" : c.getCastFrom().getZoneType().toString());
        if (cast != null) {
            final List<String> convoked = new ArrayList<>();
            for (final Card x : cast.getTappedForConvoke()) {
                convoked.add(labels.ref(x));
            }
            Collections.sort(convoked);
            final List<String> spliced = new ArrayList<>();
            if (cast.getSplicedCards() != null) {
                for (final Card x : cast.getSplicedCards()) {
                    spliced.add(labels.ref(x));
                }
            }
            Collections.sort(spliced);
            final List<String> mana = new ArrayList<>();
            for (final forge.game.mana.Mana m : cast.getPayingMana()) {
                // the card that made it is the game's record of it (what it was then), so it is named, not labelled by identity
                final Card src = m.getSourceCard();
                mana.add(m + "<" + (src == null ? "-" : src.getName() + "/" + (src.getOwner() == null ? "-" : labels.player(src.getOwner()))
                        + (src.isSnow() ? " snow" : "")) + " by " + labels.player(m.getPlayer())
                        + (m.getManaAbility() == null ? " noability" : " " + m.getManaAbility().getOrigProduced()
                        + (m.isRestricted() ? " restricted" : "")) + ">");
            }
            sb.append(" alt=").append(cast.getAlternativeCost())
                    .append(" optional=").append(cast.getOptionalCosts())
                    .append(" dash=").append(cast.isDash()).append(" blitz=").append(cast.isBlitz())
                    .append(" warp=").append(cast.isWarp()).append(" escape=").append(cast.isEscape())
                    .append(" evoke=").append(cast.isEvoke()).append(" emerge=").append(cast.isEmerge())
                    .append(" convoked=").append(convoked)
                    .append(" emerged=").append(labels.ref(cast.getSacrificedAsEmerge()))
                    .append(" offered=").append(labels.ref(cast.getSacrificedAsOffering()))
                    .append(" spliced=").append(spliced)
                    .append(" cost=").append(cast.getPayCosts())
                    .append(" mana=").append(mana);
        }
        return sb.toString();
    }

    private static String delayedTriggers(final Game game, final Labels labels) {
        final List<String> list = new ArrayList<>();
        for (final forge.game.trigger.Trigger t : game.getTriggerHandler().getPendingDelayedTriggers()) {
            final List<String> remembered = new ArrayList<>();
            for (final Object o : t.getTriggerRemembered()) {
                remembered.add(o instanceof Card ? labels.ref((Card) o) : o instanceof Player ? labels.player((Player) o) : String.valueOf(o));
            }
            Collections.sort(remembered);
            final SpellAbility spawning = t.getSpawningAbility();
            final SpellAbility executed = t.getOverridingAbility();
            list.add("host=" + labels.ref(t.getHostCard()) + " " + t.getMode() + " " + fingerprint(t)
                    + " remembers=" + remembered
                    + " spawnedBy=" + (spawning == null ? "-" : labels.player(spawning.getActivatingPlayer()) + " " + fingerprint(spawning))
                    + " runs=" + (executed == null ? "-" : labels.player(executed.getActivatingPlayer()) + " " + fingerprint(executed)));
        }
        Collections.sort(list);
        return list.toString();
    }

    private static String stack(final Game game, final Labels labels) {
        final List<String> list = new ArrayList<>();
        for (final SpellAbilityStackInstance entry : game.getStack()) {
            final SpellAbility sa = entry.getSpellAbility();
            final StringBuilder sb = new StringBuilder();
            sb.append(sa.isSpell() ? "spell " : sa.isTrigger() ? "trigger " : sa.isActivatedAbility() ? "activated " : "other ");
            sb.append(sa.getHostCard() == null ? "-" : sa.getHostCard().getName());
            sb.append(' ').append(fingerprint(sa));
            sb.append(" x=").append(sa.getXManaCostPaid());
            final List<String> optional = new ArrayList<>();
            for (final OptionalCost cost : sa.getOptionalCosts()) {
                optional.add(cost.toString());
            }
            Collections.sort(optional);
            sb.append(" optional=").append(optional);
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
