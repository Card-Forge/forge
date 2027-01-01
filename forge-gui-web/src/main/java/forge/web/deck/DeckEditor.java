package forge.web.deck;

import forge.StaticData;
import forge.card.CardEdition;
import forge.card.CardRules;
import forge.card.MagicColor;
import forge.card.mana.ManaCostShard;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckGroup;
import forge.deck.DeckProxy;
import forge.deck.DeckSection;
import forge.deck.DeckgenUtil;
import forge.deck.FormatChoices;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.ImageUtil;
import forge.util.Localizer;
import forge.util.storage.IStorage;
import forge.web.protocol.ToBrowser.Edition;
import forge.web.protocol.ToBrowser.EditorLand;
import forge.web.protocol.ToBrowser.EditorRemovals;
import forge.web.protocol.ToBrowser.EditorSection;
import forge.web.protocol.ToBrowser.EditorState;
import forge.web.protocol.ToBrowser.FormatCheck;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** One deck open in the browser's editor. Every change is checked against the engine's limits, applied and saved at once. */
public final class DeckEditor {
    private static final int MOST_UNDO = 100;
    /** The fewest cards a planar deck may have, as DeckFormat checks it. */
    private static final int FEWEST_PLANES = 10;
    /** The message key for the reply to renaming, duplicating or deleting a pool's deck. */
    private static final String GROUP_OWNS_IT = "lblWebEditorPoolOwnsDeck";
    /** The message keys for the replies to changing what a collection's deck keeps fixed, and to adding a card it does not own. */
    private static final String DECK_FIXED = "lblWebCollectionDeckFixed";
    private static final String MAIN_ONLY = "lblWebCollectionMainOnly";
    static final String NOT_OWNED = "lblWebCollectionNotOwned";
    /** The basics the land row offers, with the colour each makes. */
    static final Map<String, MagicColor.Color> BASICS = new LinkedHashMap<>();
    private final DeckStore.Storages storages;
    private final boolean guest;
    private final DeviceSink sink;
    /** The cards the deck is built from, or null when it is built from every card. */
    private final Collection collection;
    /** The collection's rules, or null when it has none. */
    private final Rules rules;
    private final Deque<Snapshot> undo = new ArrayDeque<>();
    private Deck deck;
    private Target target;
    private LegalityScope check;
    /** The name of the deck that this editor cannot change in place, until the first change copies it. */
    private String copyOf;
    /** The name this editor has saved the deck under, or null before its first save. */
    private String owned;
    /** Whether the deck exists where this editor saves it: it was opened from there, or saved there since. */
    private boolean saved;
    private String landed;
    /** The edition new basic lands come from, or null for the usual printing when a collection owns no set's basics. */
    private String landSet;
    /** False for a new deck until its commander or the player names it. */
    private boolean named = true;

    static {
        for (final MagicColor.Color colour : MagicColor.Color.values()) {
            BASICS.put(colour == MagicColor.Color.COLORLESS ? "Wastes" : colour.getBasicLandType(), colour);
        }
    }

    /** saved says the deck was opened from where target saves it. A new deck, or one that is only being viewed, was not. */
    DeckEditor(final Deck deck, final boolean readOnly, final boolean saved, final Target target, final LegalityScope check,
            final DeckStore.Storages storages, final boolean guest, final DeviceSink sink, final Collection collection) {
        // Edit a copy, so a deck that another screen holds (a catalogue entry, a seat) never changes under that screen
        this.deck = new Deck(deck, deck.getName());
        this.target = target;
        this.check = check;
        this.storages = storages;
        this.guest = guest;
        this.sink = sink;
        this.collection = collection;
        this.rules = collection == null ? null : collection.rules();
        this.copyOf = readOnly ? deck.getName() : null;
        this.saved = saved && !readOnly;
        this.owned = this.saved && target instanceof Stored ? deck.getName() : null;
        this.landSet = limited() || collection == null ? DeckProxy.getDefaultLandSet(deck).getCode() : firstLandSet();
    }

    Collection collection() {
        return collection;
    }

    /** Whether this is a sealed or draft deck. The pool is the catalogue, and cards move between the pool and the deck instead of being created. */
    boolean limited() {
        return !check.unrestricted() && (check.deckFormat() == DeckFormat.Limited || commanderDraft());
    }

    /** Whether this is a Commander Draft pool. Its commander comes from the pool, or from the few that every player may use without drafting them. */
    private boolean commanderDraft() {
        return !check.unrestricted() && check.deckFormat() == DeckFormat.CommanderDraft;
    }

    /** Whether this is a planar deck. All its cards are in its Planes section, with at most one of each. */
    boolean planar() {
        return !check.unrestricted() && check.format() == GameType.Planechase;
    }

    /** Marks a new deck, whose name is a placeholder that its first commander replaces. */
    void unnamed() {
        named = false;
    }

    private List<String> freeCommanders() {
        return DeckFormat.getFreeCommanders(deck.getAllCardsInASinglePool(false, false).toFlatList());
    }

    private boolean isFreeCommander(final String name) {
        return commanderDraft() && freeCommanders().contains(name);
    }

    /** The cards the catalogue offers: the pool in limited mode, a collection's cards, otherwise every card. */
    CardCatalog catalogue() {
        if (collection != null) {
            return CardCatalog.of(ownedByName().values());
        }
        if (!limited()) {
            return CardCatalog.get();
        }
        final Map<String, PaperCard> byName = new LinkedHashMap<>();
        final CardPool side = deck.get(DeckSection.Sideboard);
        if (side != null) {
            side.forEach(e -> byName.putIfAbsent(e.getKey().getName(), e.getKey()));
        }
        for (final Map.Entry<PaperCard, Integer> e : deck.getMain()) {
            if (!e.getKey().getRules().getType().isBasicLand()) {
                byName.putIfAbsent(e.getKey().getName(), e.getKey());
            }
        }
        if (commanderDraft()) {
            final CardPool commanders = deck.get(DeckSection.Commander);
            if (commanders != null) {
                commanders.forEach(e -> byName.putIfAbsent(e.getKey().getName(), e.getKey()));
            }
            for (final String name : freeCommanders()) {
                final PaperCard free = FModel.getMagicDb().getCommonCards().getCard(name);
                if (free != null) {
                    byName.putIfAbsent(name, free);
                }
            }
        }
        return CardCatalog.of(byName.values());
    }

    Deck deck() {
        return deck;
    }

    LegalityScope check() {
        return check;
    }

    Target target() {
        return target;
    }

    String copyOf() {
        return copyOf;
    }

    /** Whether the deck exists where it is saved, so Done has a deck to put on a seat. */
    boolean saved() {
        return saved;
    }

    String add(final String name, final DeckSection to, final int count) {
        if (limited()) {
            return addFromPool(name, to, count);
        }
        if (fixedSection(to)) {
            return Localizer.getInstance().getMessage(MAIN_ONLY);
        }
        final PaperCard card = collection == null || freeBasic(name) ? printingFor(name) : ownedByName().get(name);
        if (card == null || wrongKind(card, to)) {
            return Localizer.getInstance().getMessage(collection == null ? "lblWebEditorNoSuchCard" : NOT_OWNED, String.valueOf(name));
        }
        final String limit = overLimit(card, count);
        if (limit != null) {
            return limit;
        }
        return change(name, () -> addOwned(deck.getOrCreate(to), card, count));
    }

    /** Adds one copy of the printing chosen by its image key. A pool or a collection holds its own printings, so there the card is added like any other. */
    String addPrinting(final String name, final DeckSection to, final String imageKey) {
        if (limited() || collection != null) {
            return add(name, to, 1);
        }
        if (fixedSection(to)) {
            return Localizer.getInstance().getMessage(MAIN_ONLY);
        }
        final PaperCard card = ImageUtil.getPaperCardFromImageKey(imageKey);
        if (card == null || !card.getName().equals(name) || wrongKind(card, to)) {
            return Localizer.getInstance().getMessage("lblWebEditorNotAPrinting", String.valueOf(name));
        }
        final String limit = overLimit(card, 1);
        if (limit != null) {
            return limit;
        }
        return change(name, () -> addOwned(deck.getOrCreate(to), card, 1));
    }

    /** A planar deck holds only planes and phenomena, all in one section. */
    private boolean wrongKind(final PaperCard card, final DeckSection to) {
        return planar() && (to != DeckSection.Planes || DeckSection.matchingSection(card) != DeckSection.Planes);
    }

    /** Adds random planes to a planar deck until it has the fewest cards it may be played with. */
    String fillWithRandomPlanes() {
        if (!planar()) {
            return null;
        }
        final CardPool held = deck.getOrCreate(DeckSection.Planes);
        final int wanted = FEWEST_PLANES - held.countAll();
        if (wanted <= 0) {
            return null;
        }
        final List<PaperCard> left = StaticData.instance().getVariantCards().getUniqueCards().stream()
                .filter(c -> c.getRules().getType().isPlane() && held.countByName(c.getName()) == 0).toList();
        return change(null, () -> Aggregates.random(left, wanted).forEach(held::add));
    }

    /** Makes every copy of a card in a section foil, or plain again when all copies are foil, as desktop's editor does. */
    String toggleFoil(final String name, final DeckSection in) {
        if (limited() || collection != null) {
            return Localizer.getInstance().getMessage(DECK_FIXED);
        }
        final CardPool pool = deck.get(in);
        final int have = pool == null ? 0 : pool.countByName(name);
        if (have == 0) {
            return Localizer.getInstance().getMessage("lblWebEditorNoneToMove", String.valueOf(name));
        }
        return change(name, () -> {
            final CardPool copies = take(pool, name, have);
            final boolean plain = copies.toFlatList().stream().anyMatch(c -> !c.isFoil());
            copies.forEach(e -> pool.add(plain ? e.getKey().getFoiled() : e.getKey().getUnFoiled(), e.getValue()));
        });
    }

    String remove(final String name, final DeckSection from, final int count) {
        if (limited() && from != DeckSection.Sideboard) {
            return move(name, from, DeckSection.Sideboard, count);
        }
        if (fixedSection(from)) {
            return Localizer.getInstance().getMessage(MAIN_ONLY);
        }
        final CardPool pool = deck.get(from);
        final int have = pool == null ? 0 : pool.countByName(name);
        if (have == 0) {
            return Localizer.getInstance().getMessage("lblWebEditorNoneToRemove", String.valueOf(name));
        }
        return change(name, () -> take(pool, name, Math.min(count, have)));
    }

    /** Takes several cards out of the main deck as one change, so the collection's rules judge and charge it once and one undo puts it all back. */
    String removeCards(final Map<String, Integer> countsByName) {
        if (countsByName.isEmpty()) {
            return null;
        }
        final CardPool main = deck.getMain();
        for (final String name : countsByName.keySet()) {
            if (main.countByName(name) == 0) {
                return Localizer.getInstance().getMessage("lblWebEditorNoneToRemove", String.valueOf(name));
            }
        }
        return change(null, () -> countsByName.forEach((name, count) -> take(main, name, Math.min(Math.max(1, count), main.countByName(name)))));
    }

    String move(final String name, final DeckSection from, final DeckSection to, final int count) {
        if (fixedSection(from) || fixedSection(to)) {
            return Localizer.getInstance().getMessage(MAIN_ONLY);
        }
        if (to == DeckSection.Commander) {
            return makeCommander(name, from);
        }
        final CardPool pool = deck.get(from);
        final int have = pool == null ? 0 : pool.countByName(name);
        if (have == 0 || from == to) {
            return Localizer.getInstance().getMessage("lblWebEditorNoneToMove", String.valueOf(name));
        }
        // A drafted commander that is removed goes back to the pool. A commander that was never drafted is dropped
        final boolean leaving = commanderDraft() && from == DeckSection.Commander;
        final DeckSection home = leaving ? DeckSection.Sideboard : to;
        return change(name, () -> {
            final CardPool moving = take(pool, name, Math.min(count, have));
            if (!(leaving && isFreeCommander(name))) {
                deck.getOrCreate(home).addAll(moving);
            }
        });
    }

    /** Makes a card the commander, from a section of the deck or, when from is null, from the catalogue. A commander it replaces goes to the main deck, or back to the pool in Commander Draft. */
    String makeCommander(final String name, final DeckSection from) {
        return placeLeader(name, from, false);
    }

    /** Adds a card to the commanders beside the current one, as the desktop editor's partner action does. */
    String makePartner(final String name, final DeckSection from) {
        return placeLeader(name, from, true);
    }

    private String placeLeader(final String name, final DeckSection from, final boolean partner) {
        if (fixedSection(DeckSection.Commander)) {
            return Localizer.getInstance().getMessage(MAIN_ONLY);
        }
        final DeckFormat df = check.deckFormat();
        if (!df.hasCommander()) {
            return Localizer.getInstance().getMessage("lblWebCardMenuOnlyCommanderFormats");
        }
        final CardPool source = from != null ? deck.get(from) : commanderDraft() ? holding(name) : null;
        final PaperCard card = source != null ? source.find(c -> c.getName().equals(name))
                : commanderDraft() ? (isFreeCommander(name) ? FModel.getMagicDb().getCommonCards().getCard(name) : null)
                : collection == null ? printingFor(name) : ownedByName().get(name);
        if (card == null && commanderDraft()) {
            return Localizer.getInstance().getMessage("lblWebEditorNoneInPool", String.valueOf(name));
        }
        if (card == null) {
            return Localizer.getInstance().getMessage(collection == null ? "lblWebEditorNoSuchCard" : NOT_OWNED, String.valueOf(name));
        }
        final CardRules rules = card.getRules();
        if (!df.isAllowedCommander(rules, Legality.enforced()) && !(df.hasSignatureSpell() && rules.canBeSignatureSpell())) {
            return Localizer.getInstance().getMessage("lblWebEditorCannotCommand", String.valueOf(name));
        }
        final CardPool commanders = deck.getOrCreate(DeckSection.Commander);
        if (commanders.countByName(name) > 0) {
            return Localizer.getInstance().getMessage("lblWebEditorAlreadyCommander", String.valueOf(name));
        }
        if (partner && df.getPartnerableCommander(deck, card, Legality.enforced()) == null) {
            return Localizer.getInstance().getMessage("lblWebEditorCannotPartner", String.valueOf(name));
        }
        if (source == null && !commanderDraft()) {
            final String limit = overLimit(card, 1);
            if (limit != null) {
                return limit;
            }
        }
        return change(name, () -> {
            // Before the card leaves the pool, which the Commander Draft partner rule reads
            placeCommander(card, commanders, partner);
            if (source != null) {
                source.remove(card, 1);
            }
            if (!named) {
                nameAfterCommander();
            }
        });
    }

    /** Sets how many copies of each printing of one card a section holds. The total cannot change. */
    String setPrintings(final String name, final DeckSection in, final Map<String, Integer> countsByImageKey) {
        final CardPool pool = deck.get(in);
        final int have = pool == null ? 0 : pool.countByName(name);
        final int total = countsByImageKey.values().stream().mapToInt(Integer::intValue).sum();
        if (total != have) {
            return Localizer.getInstance().getMessage("lblWebEditorTotalFixed", have);
        }
        final Map<PaperCard, Integer> wanted = new LinkedHashMap<>();
        for (final Map.Entry<String, Integer> e : countsByImageKey.entrySet()) {
            final PaperCard printing = ImageUtil.getPaperCardFromImageKey(e.getKey());
            if (printing == null || !printing.getName().equals(name)) {
                return Localizer.getInstance().getMessage("lblWebEditorNotAPrinting", String.valueOf(name));
            }
            wanted.merge(printing, e.getValue(), Integer::sum);
        }
        // With a collection, each printing may be used only as many times as it is owned and not used elsewhere in the deck
        if (collection != null && !freeBasic(name)) {
            for (final Map.Entry<PaperCard, Integer> e : wanted.entrySet()) {
                final int here = pool == null ? 0 : pool.count(e.getKey());
                if (e.getValue() > spare(e.getKey()) + here) {
                    return Localizer.getInstance().getMessage(NOT_OWNED, String.valueOf(name));
                }
            }
        }
        return change(name, () -> {
            take(pool, name, have);
            wanted.forEach((printing, n) -> pool.add(printing, n));
        });
    }

    String setLands(final Map<String, Integer> countsByLand) {
        for (final Map.Entry<String, Integer> e : countsByLand.entrySet()) {
            if (!BASICS.containsKey(e.getKey())) {
                return Localizer.getInstance().getMessage("lblWebEditorNotBasic", String.valueOf(e.getKey()));
            }
            if (e.getValue() > deck.getMain().countByName(e.getKey()) && !landAllowed(e.getKey())) {
                return Localizer.getInstance().getMessage("lblWebEditorOutsideColours", e.getKey());
            }
        }
        return change(countsByLand.keySet().iterator().next(), () -> {
            for (final Map.Entry<String, Integer> e : countsByLand.entrySet()) {
                final int have = deck.getMain().countByName(e.getKey());
                if (e.getValue() > have) {
                    addLands(e.getKey(), e.getValue() - have);
                } else if (e.getValue() < have) {
                    final CardPool taken = take(deck.getMain(), e.getKey(), have - e.getValue());
                    // A pool's lands belong to the pool, and desktop's limited editor moves them back to it
                    if (limited()) {
                        deck.getOrCreate(DeckSection.Sideboard).addAll(taken);
                    }
                }
            }
        });
    }

    /** Chooses the edition new basic lands come from, as desktop's Add Basic Lands dialog does. */
    String setLandSet(final String editionCode) {
        final CardEdition edition = StaticData.instance().getEditions().get(editionCode);
        final boolean offered = collection == null || collection.landSets().apply(deck).contains(edition);
        if (!offered || edition == null || !edition.hasBasicLands()) {
            return Localizer.getInstance().getMessage("lblWebEditorNoBasicsFrom", String.valueOf(editionCode));
        }
        landSet = edition.getCode();
        return null;
    }

    /** Sets the basics to the counts desktop's Add Basic Lands dialog suggests for the rest of the deck. */
    String suggestLands() {
        final Map<ManaCostShard, Integer> suggested = DeckgenUtil.suggestBasicLandCount(deck);
        final Map<String, Integer> counts = new LinkedHashMap<>();
        BASICS.forEach((land, colour) -> {
            if (colour != MagicColor.Color.COLORLESS) {
                counts.put(land, suggested.getOrDefault(ManaCostShard.valueOf(colour.getColorMask()), 0));
            }
        });
        return setLands(counts);
    }

    /** Whether a collection, a game mode or a tournament owns the deck, so its name and check cannot change and it cannot be deleted. */
    private boolean fixed() {
        return collection != null || target instanceof Run;
    }

    String rename(final String wanted) {
        if (fixed()) {
            return Localizer.getInstance().getMessage(DECK_FIXED);
        }
        if (target instanceof Group) {
            return Localizer.getInstance().getMessage(GROUP_OWNS_IT);
        }
        final String problem = DeckStore.nameProblem(wanted);
        if (problem != null) {
            return problem;
        }
        final String name = wanted.trim();
        if (target instanceof Stored s && copyOf == null) {
            final String existing = DeckStore.taken(s.storage(), name);
            if (existing != null && (owned == null || !DeckStore.sameFile(existing, owned))) {
                return Localizer.getInstance().getMessage("lblWebEditorNameTaken", existing);
            }
        }
        named = true;
        return change(null, () -> renameTo(name));
    }

    /** Changes what the deck is checked against. A change of format family moves the deck to that format's folder. */
    String setCheck(final LegalityScope wanted) {
        if (fixed()) {
            return Localizer.getInstance().getMessage(DECK_FIXED);
        }
        // A planar deck is not a deck of any other format
        if (planar()) {
            return null;
        }
        return change(null, () -> moveTo(wanted));
    }

    String undo() {
        final Snapshot previous = undo.peek();
        if (previous == null) {
            return Localizer.getInstance().getMessage("lblWebEditorNothingToUndo");
        }
        final String refused = obey(deck.getMain(), previous.deck().getMain(), true);
        if (refused != null) {
            return refused;
        }
        undo.pop();
        landed = null;
        moveTo(previous.check());
        if (!previous.deck().getName().equals(deck.getName())) {
            // Another deck may have taken the old name since then, and storage would overwrite that deck
            final String name = previous.deck().getName();
            renameTo(target instanceof Stored s ? DeckStore.freeName(s.storage(), name, owned) : name);
        }
        // Replace every section, because a limited deck's Attractions and Contraptions move there from the pool
        replaceCards(previous.deck(), List.of(DeckSection.values()));
        return save();
    }

    /** Saves a copy under a free name, and continues editing the copy. */
    String duplicate() {
        if (fixed()) {
            return Localizer.getInstance().getMessage(DECK_FIXED);
        }
        if (target instanceof Group) {
            return Localizer.getInstance().getMessage(GROUP_OWNS_IT);
        }
        if (copyOf != null) {
            becomeCopy();
            return save();
        }
        final Deck copy = new Deck(deck, deck.getName());
        if (target instanceof Stored s) {
            copy.setName(DeckStore.freeName(s.storage(), deck.getName(), null));
            owned = null;
        } else {
            target = new Device(UUID.randomUUID().toString());
            copy.setName(Localizer.getInstance().getMessage("lblWebEditorCopyName", deck.getName()));
        }
        deck = copy;
        undo.clear();
        landed = null;
        return save();
    }

    String delete() {
        if (fixed()) {
            return Localizer.getInstance().getMessage(DECK_FIXED);
        }
        if (target instanceof Group) {
            return Localizer.getInstance().getMessage(GROUP_OWNS_IT);
        }
        // The player is only viewing a precon or another player's deck, so there is no saved deck of theirs to delete
        if (copyOf != null) {
            return Localizer.getInstance().getMessage("lblWebEditorOnlyOwnDelete");
        }
        return delete(target, owned, check.format(), sink);
    }

    /** Deletes a deck from where it is saved. name is the deck's saved name, or null when it was never saved. Returns why it failed, or null. */
    static String delete(final Target target, final String name, final GameType format, final DeviceSink sink) {
        try {
            if (target instanceof Device d) {
                sink.deviceDeck(d.id(), null, format);
            } else if (target instanceof Stored s && name != null) {
                synchronized (DeckCatalog.DECKS) {
                    s.storage().delete(name);
                }
            }
        } catch (final RuntimeException e) {
            return Localizer.getInstance().getMessage("lblWebEditorDeleteFailed", String.valueOf(e.getMessage()));
        }
        return null;
    }

    /** Adds another deck's cards, as far as the copy limit allows. */
    String addAll(final Deck other) {
        return change(null, () -> addCards(other));
    }

    private void addCards(final Deck other) {
        for (final DeckSection section : List.of(DeckSection.Main, DeckSection.Sideboard)) {
            final CardPool from = other.get(section);
            if (from == null || fixedSection(section)) {
                continue;
            }
            for (final Map.Entry<PaperCard, Integer> e : from) {
                final int room = room(e.getKey());
                if (room > 0) {
                    addOwned(deck.getOrCreate(section), e.getKey(), Math.min(room, e.getValue()));
                }
            }
        }
    }

    /** Replaces the deck's cards with another deck's cards. The deck keeps its name and save location. */
    String replaceAll(final Deck other) {
        if (collection != null) {
            // Only the sections that can change are replaced, and only with cards the collection can supply
            return change(null, () -> {
                deck.getMain().clear();
                if (!collection.mainOnly()) {
                    deck.getOrCreate(DeckSection.Sideboard).clear();
                }
                addCards(other);
            });
        }
        return change(null, () -> replaceCards(other, List.of(DeckSection.Main, DeckSection.Sideboard, DeckSection.Commander)));
    }

    EditorState state() {
        final DeckFormat df = check.deckFormat();
        // A collection's deck has a commander that its format does not know about. The catalogue starts filtered to that commander's colours
        final List<PaperCard> leaders = collection != null ? deck.getCommanders() : Legality.commanders(deck, check);
        final Legality.Result legality = rules != null ? new Legality.Result(Map.of(), null) : Legality.check(deck, check);
        final boolean wanted = df.hasCommander() && (leaders.isEmpty() || (df.hasSignatureSpell() && deck.getSignatureSpell() == null));
        // Real partners already pair through makeCommander, so the partner action is only needed when legality is off
        final boolean anyPartner = !Legality.enforced() && df.hasCommander() && !df.hasSignatureSpell() && !deck.getCommanders().isEmpty();
        final int most = planar() ? 1 : df.getMaxCardCopies();
        return new EditorState(deck.getName(), check.label(), check.format(),
                check.pool() == null ? null : check.pool().getName(), check.unrestricted(),
                target instanceof Device, copyOf,
                CardCatalog.cards(deck.get(DeckSection.Commander), legality), df.hasCommander(), wanted, anyPartner, most == Integer.MAX_VALUE ? null : most,
                Legality.identityLetters(leaders),
                CardCatalog.groups(planar() ? deck.getOrCreate(DeckSection.Planes) : deck.getMain(), legality),
                CardCatalog.cards(deck.get(DeckSection.Sideboard), legality), lands(),
                DeckFacts.stats(deck), legality.verdict(), !undo.isEmpty(), landed,
                limited(), landSet, limited() || collection == null ? LandSets.ALL
                        : collection.landSets().apply(deck).stream().map(e -> new Edition(e.getCode(), e.getName())).toList(),
                collection == null ? null : collection.owner(), fixed(), collection != null && collection.mainOnly(), sections(legality), removals(), formats());
    }

    /** The deck checked against each entry of the format menu. A pool, a fixed deck or a planar deck keeps to its own rules, so it gets none. */
    private List<FormatCheck> formats() {
        if (limited() || fixed() || planar()) {
            return List.of();
        }
        final List<FormatCheck> out = new ArrayList<>();
        for (final Object choice : FormatChoices.get(true)) {
            if (choice instanceof GameType type && !type.isAutoGenerated()) {
                out.add(formatCheck(type.name(), LegalityScope.of(type, null)));
            } else if (choice instanceof GameFormat format) {
                out.add(formatCheck(format.getName(), LegalityScope.of(GameType.Constructed, format)));
            }
        }
        return out;
    }

    private FormatCheck formatCheck(final String id, final LegalityScope scope) {
        final Legality.Result result = Legality.check(deck, scope);
        final int problems = result.verdict() == null ? 0 : Math.max(1, result.flags().size());
        return new FormatCheck(id, problems, result.verdict(), scope.deckFormat().hasCommander() && Legality.commanders(deck, scope).isEmpty());
    }

    /**
     * Fixes a card's problem as one change. Extra copies leave the sideboard first, as long as the sideboard counts towards the limit.
     * A card the deck may not hold leaves every section it is in.
     */
    String fix(final String name) {
        final Legality.Result legality = Legality.check(deck, check);
        if (limited() || collection != null || !legality.flags().containsKey(name)) {
            return null;
        }
        final Integer most = legality.most().get(name);
        // A card with its own copy limit is counted in the main deck only, as Legality counts it
        final boolean ownLimit = most != null && DeckFormat.canHaveSpecificNumberInDeck(StaticData.instance().getCommonCards().getCard(name)) != null;
        final List<CardPool> pools = (ownLimit ? List.of(DeckSection.Main) : List.of(DeckSection.Sideboard, DeckSection.Main, DeckSection.Commander))
                .stream().map(deck::get).filter(p -> p != null && p.countByName(name) > 0).toList();
        return change(null, () -> {
            int extra = most == null ? Integer.MAX_VALUE : pools.stream().mapToInt(p -> p.countByName(name)).sum() - most;
            for (final CardPool pool : pools) {
                final int n = Math.min(extra, pool.countByName(name));
                take(pool, name, n);
                extra -= n;
            }
        });
    }

    private EditorRemovals removals() {
        if (rules == null) {
            return null;
        }
        final List<String> free = deck.getMain().toFlatList().stream().filter(rules::free).map(PaperCard::getName).distinct().toList();
        return new EditorRemovals(rules.credits(), free);
    }

    /** Every section beyond the main deck that a constructed deck can have, as desktop's editor offers them. A pool, a collection or a planar deck has none. */
    private List<EditorSection> sections(final Legality.Result legality) {
        if (limited() || collection != null || planar()) {
            return List.of();
        }
        final List<EditorSection> out = new ArrayList<>();
        for (final DeckSection section : DeckSection.NONTRADITIONAL_SECTIONS) {
            out.add(new EditorSection(section, section.getLocalizedName(), CardCatalog.cards(deck.get(section), legality)));
        }
        return out;
    }

    private String change(final String cardName, final Runnable op) {
        final Snapshot before = new Snapshot(new Deck(deck, deck.getName()), check);
        op.run();
        final String refused = obey(before.deck().getMain(), deck.getMain(), false);
        if (refused != null) {
            replaceCards(before.deck(), List.of(DeckSection.values()));
            return refused;
        }
        undo.push(before);
        if (undo.size() > MOST_UNDO) {
            undo.removeLast();
        }
        landed = cardName;
        if (copyOf != null) {
            becomeCopy();
        }
        return save();
    }

    /** Asks the collection's rules whether the main deck may change so, and tells them when it does. Returns why they refused it, or null. */
    private String obey(final CardPool before, final CardPool after, final boolean undoing) {
        if (rules == null) {
            return null;
        }
        final CardPool removed = new CardPool(before);
        removed.removeAll(after);
        final String refused = removed.isEmpty() ? null : rules.refuse(removed);
        if (refused == null) {
            rules.changed(removed, undoing);
        }
        return refused;
    }

    /** The first change to a deck that cannot be changed in place. From now on the editor works on its own copy. */
    private void becomeCopy() {
        if (deck.getName().equals(copyOf)) {
            deck.setName(Localizer.getInstance().getMessage("lblWebEditorCopyName", copyOf));
        }
        copyOf = null;
        owned = null;
        target = guest ? new Device(UUID.randomUUID().toString()) : new Stored(storages.of(check.format()));
    }

    private String save() {
        try {
            if (target instanceof Device d) {
                sink.deviceDeck(d.id(), DeckWorkspace.text(deck), check.format());
                saved = true;
                return null;
            }
            if (target instanceof Group g) {
                synchronized (DeckCatalog.DECKS) {
                    final DeckGroup group = g.storage().get(deck.getName());
                    if (group == null) {
                        return Localizer.getInstance().getMessage("lblWebEditorPoolGone", deck.getName());
                    }
                    group.setHumanDeck(new Deck(deck, deck.getName()));
                    g.storage().add(group);
                }
                saved = true;
                g.saved().run();
                return null;
            }
            if (target instanceof Run r) {
                r.save().accept(new Deck(deck, deck.getName()));
                saved = true;
                if (collection != null) {
                    collection.saved().run();
                }
                return null;
            }
            final IStorage<Deck> storage = ((Stored) target).storage();
            synchronized (DeckCatalog.DECKS) {
                // Storage overwrites by file name, so a deck saved for the first time gets a name that no other deck uses
                if (owned == null) {
                    deck.setName(DeckStore.freeName(storage, deck.getName(), null));
                }
                storage.add(deck);
                // Storage keeps this same deck object, which is still being edited, so the list's cached facts about it are out of date
                DeckFacts.changed(deck);
                owned = deck.getName();
            }
            saved = true;
            if (collection != null) {
                collection.saved().run();
            }
            return null;
        } catch (final RuntimeException e) {
            return Localizer.getInstance().getMessage("lblWebEditorSaveFailed", String.valueOf(e.getMessage()));
        }
    }

    /** Renames the deck, and its file with it. */
    private void renameTo(final String name) {
        if (!(target instanceof Stored s) || owned == null) {
            deck.setName(name);
            return;
        }
        synchronized (DeckCatalog.DECKS) {
            moveFile(s.storage(), s.storage(), name);
        }
    }

    /** Changes the check. Moves the deck when the new format stores its decks in another folder. */
    private void moveTo(final LegalityScope wanted) {
        final boolean newFamily = DeckStore.family(wanted.format()) != DeckStore.family(check.format());
        check = wanted;
        if (!newFamily || !(target instanceof Stored s) || copyOf != null) {
            return;
        }
        final IStorage<Deck> to = storages.of(wanted.format());
        synchronized (DeckCatalog.DECKS) {
            if (owned == null) {
                target = new Stored(to);
                return;
            }
            moveFile(s.storage(), to, DeckStore.freeName(to, deck.getName(), null));
        }
    }

    /** Storage deletes by the deck's own name, so the old deck keeps its name until it is deleted, and it is deleted first when both names map to one file. */
    private void moveFile(final IStorage<Deck> from, final IStorage<Deck> to, final String name) {
        if (from == to && DeckStore.sameFile(owned, name)) {
            from.delete(owned);
            deck.setName(name);
            to.add(deck);
        } else {
            final Deck moved = new Deck(deck, name);
            to.add(moved);
            from.delete(owned);
            deck = moved;
        }
        owned = name;
        target = new Stored(to);
    }

    private void nameAfterCommander() {
        named = true;
        final String wanted = Localizer.getInstance().getMessage("lblDeckUrlDefaultDeckName", deck.getCommanders().get(0).getName());
        if (target instanceof Stored s) {
            renameTo(DeckStore.freeName(s.storage(), wanted, owned));
        } else {
            deck.setName(wanted);
        }
    }

    /** Puts a card in the command zone as desktop's editors do. A partner, or any card the partner action adds, joins the commander, any other card replaces it, and in Oathbreaker each slot holds one card. Desktop keeps a copy of this rule in each of its editors, so there is no shared one to call. */
    private void placeCommander(final PaperCard card, final CardPool commanders, final boolean join) {
        if (check.format() == GameType.Oathbreaker) {
            final boolean oathbreaker = card.getRules().canBeOathbreaker();
            final PaperCard sameSlot = commanders.find(c -> c.getRules().canBeOathbreaker() == oathbreaker);
            if (sameSlot != null) {
                deck.getMain().add(sameSlot, commanders.count(sameSlot));
                commanders.remove(sameSlot, commanders.count(sameSlot));
            }
        } else if (!join && commanders.countAll() > 0) {
            final List<PaperCard> existing = commanders.toFlatList();
            final boolean partner = existing.size() == 1 && (card.getRules().canBePartnerCommander()
                    && existing.get(0).getRules().canBePartnerCommanders(card.getRules())
                    // A Commander Draft also pairs two commanders that the draft rules allow as partners, such as two one-colour legends
                    || commanderDraft() && DeckFormat.CommanderDraft.getPartnerableCommander(deck, card, true) != null);
            if (!partner) {
                final CardPool home = commanderDraft() ? deck.getOrCreate(DeckSection.Sideboard) : deck.getMain();
                for (final Map.Entry<PaperCard, Integer> e : commanders) {
                    if (!isFreeCommander(e.getKey().getName())) {
                        home.add(e.getKey(), e.getValue());
                    }
                }
                commanders.clear();
            }
        }
        commanders.add(card, 1);
    }

    private void replaceCards(final Deck from, final List<DeckSection> sections) {
        for (final DeckSection section : sections) {
            if (!deck.has(section) && !from.has(section)) {
                continue;
            }
            final CardPool pool = deck.getOrCreate(section);
            pool.clear();
            final CardPool source = from.get(section);
            if (source != null) {
                pool.addAll(source);
            }
        }
    }

    /** Removes copies of one card from a pool, starting with the printings that have the fewest copies. Returns the removed copies. */
    private static CardPool take(final CardPool pool, final String name, final int count) {
        final CardPool taken = new CardPool();
        final List<Map.Entry<PaperCard, Integer>> printings = new ArrayList<>();
        for (final Map.Entry<PaperCard, Integer> e : pool) {
            if (e.getKey().getName().equals(name)) {
                printings.add(Map.entry(e.getKey(), e.getValue()));
            }
        }
        printings.sort(Map.Entry.comparingByValue());
        int left = count;
        for (final Map.Entry<PaperCard, Integer> e : printings) {
            final int n = Math.min(left, e.getValue());
            pool.remove(e.getKey(), n);
            taken.add(e.getKey(), n);
            left -= n;
            if (left == 0) {
                break;
            }
        }
        return taken;
    }

    /** The section of a pool's deck that holds the card to make commander. The pool is checked first, then the main deck. */
    private CardPool holding(final String name) {
        for (final DeckSection section : List.of(DeckSection.Sideboard, DeckSection.Main)) {
            final CardPool pool = deck.get(section);
            if (pool != null && pool.countByName(name) > 0) {
                return pool;
            }
        }
        return null;
    }

    private String addFromPool(final String name, final DeckSection to, final int count) {
        final CardPool side = deck.get(DeckSection.Sideboard);
        final PaperCard card = side == null ? null : side.find(c -> c.getName().equals(name));
        if (card == null) {
            return Localizer.getInstance().getMessage("lblWebEditorNoneInPool", String.valueOf(name));
        }
        // Attractions and Contraptions go to their own sections, as in desktop's limited editor
        return move(name, DeckSection.Sideboard, to == DeckSection.Main ? DeckSection.matchingSection(card) : to, count);
    }

    /** Adds basics to the main deck. In limited mode the pool's own basics are used first, then new ones. */
    private void addLands(final String name, final int count) {
        int wanted = count;
        if (limited()) {
            final CardPool side = deck.get(DeckSection.Sideboard);
            final int fromPool = side == null ? 0 : Math.min(wanted, side.countByName(name));
            if (fromPool > 0) {
                deck.getMain().addAll(take(side, name, fromPool));
                wanted -= fromPool;
            }
        }
        if (wanted > 0) {
            deck.getMain().add(newLand(name), wanted);
        }
    }

    /** The printing a new basic land uses: the chosen land set's, or else the usual one. */
    private PaperCard newLand(final String name) {
        final PaperCard fromSet = landSet == null ? null : StaticData.instance().getCommonCards().getCard(name, landSet);
        return fromSet != null ? fromSet : printingFor(name);
    }

    /** The printing a new copy uses: the one the deck already holds if it holds only one, otherwise the preferred art. */
    private PaperCard printingFor(final String name) {
        PaperCard only = null;
        for (final Map.Entry<PaperCard, Integer> e : deck.getAllCardsInASinglePool(true, false)) {
            if (e.getKey().getName().equals(name)) {
                if (only != null && !only.equals(e.getKey())) {
                    only = null;
                    break;
                }
                only = e.getKey();
            }
        }
        if (only != null) {
            return only;
        }
        // Planes, schemes and avatars are stored separately from all other cards
        final PaperCard common = StaticData.instance().getCommonCards().getCard(name);
        return common != null ? common : StaticData.instance().getVariantCards().getCard(name);
    }

    /** A planar deck has no second copy of a phenomenon either, though the format's copy limit allows two. */
    private int most(final PaperCard card) {
        return planar() ? 1 : check.deckFormat().getMaxCardCopies(card);
    }

    /** How many more copies of a card are allowed: by the copy limit, counted by name across the deck, and by what a collection can supply. */
    private int room(final PaperCard card) {
        final int most = most(card);
        final CardPool held = planar() ? deck.getOrCreate(DeckSection.Planes)
                : deck.getAllCardsInASinglePool(check.deckFormat().hasCommander(), false);
        final int byLimit = most == Integer.MAX_VALUE ? Integer.MAX_VALUE : most - held.countByName(card.getName());
        // A basic land is unlimited. Any other card is limited to the number owned, however many the rules allow
        if (collection == null || freeBasic(card.getName())) {
            return byLimit;
        }
        // Copies in the Commander section are owned copies too
        final int spare = collection.cards().get().countByName(card.getName())
                - deck.getAllCardsInASinglePool(true, false).countByName(card.getName());
        return Math.min(byLimit, spare);
    }

    /** How many more copies of this exact printing the collection can supply, counting the whole deck. */
    private int spare(final PaperCard printing) {
        return collection.cards().get().count(printing) - deck.getAllCardsInASinglePool(true, false).count(printing);
    }

    /** Adds copies of a card. Without a collection, or for a basic land, the card is added as given. Otherwise the owned printings are used, the requested one first. */
    private void addOwned(final CardPool to, final PaperCard card, final int count) {
        if (collection == null || freeBasic(card.getName())) {
            to.add(card, count);
            return;
        }
        final List<PaperCard> printings = new ArrayList<>();
        collection.cards().get().forEach(e -> {
            if (e.getKey().getName().equals(card.getName())) {
                printings.add(e.getKey());
            }
        });
        // An imported list names a printing, which is used first when it is owned
        printings.sort((a, b) -> Boolean.compare(!a.equals(card), !b.equals(card)));
        int left = count;
        for (final PaperCard printing : printings) {
            final int take = Math.min(left, spare(printing));
            if (take > 0) {
                to.add(printing, take);
                left -= take;
            }
        }
    }

    /** Whether a collection's deck keeps this section unchanged. */
    private boolean fixedSection(final DeckSection section) {
        return collection != null && collection.mainOnly() && section != DeckSection.Main;
    }

    /** Whether this is a basic land that a collection's deck takes without owning it. */
    private boolean freeBasic(final String name) {
        return BASICS.containsKey(name) && (rules == null || rules.basics().contains(name));
    }

    /** The collection's cards by name, one printing each. */
    private Map<String, PaperCard> ownedByName() {
        final Map<String, PaperCard> byName = new LinkedHashMap<>();
        collection.cards().get().forEach(e -> byName.putIfAbsent(e.getKey().getName(), e.getKey()));
        return byName;
    }

    /** The first edition a collection's basic lands may come from, or null when it names none. */
    private String firstLandSet() {
        final List<CardEdition> sets = collection.landSets().apply(deck);
        return sets.isEmpty() ? null : sets.get(0).getCode();
    }

    private String overLimit(final PaperCard card, final int adding) {
        final int room = room(card);
        if (adding <= room) {
            return null;
        }
        final int most = most(card);
        if (most == Integer.MAX_VALUE) {
            return Localizer.getInstance().getMessage("lblWebDeckNoneLeft", card.getName());
        }
        return most == 1 ? Localizer.getInstance().getMessage("lblWebEditorOnlyOne", card.getName())
                : Localizer.getInstance().getMessage("lblWebEditorCopiesAlready", most - room, most);
    }

    private boolean landAllowed(final String land) {
        if (!freeBasic(land)) {
            return false;
        }
        final List<PaperCard> leaders = Legality.commanders(deck, check);
        if (leaders.isEmpty()) {
            return true;
        }
        // The engine's own test, so a colourless basic such as Wastes is allowed under any commander
        return check.deckFormat().isLegalCardForCommanderPredicate(leaders).test(newLand(land));
    }

    private List<EditorLand> lands() {
        return BASICS.keySet().stream().map(name -> new EditorLand(name, deck.getMain().countByName(name), landAllowed(name),
                newLand(name).getImageKey(false))).toList();
    }

    public sealed interface Target permits Stored, Device, Group, Run {
    }

    /** A folder of the host's decks: a format's own, or a subfolder of it. */
    public record Stored(IStorage<Deck> storage) implements Target {
    }

    /** A guest's browser, which stores the deck under this id. */
    record Device(String id) implements Target {
    }

    /** A sealed or draft pool. The deck is the human deck of the group with its name, and the group's opponents stay unchanged. saved runs after each save. */
    record Group(IStorage<DeckGroup> storage, Runnable saved) implements Target {
    }

    /** A game mode or tournament that keeps the deck in its own state. save is given a copy of the deck after each change. */
    public record Run(Consumer<Deck> save) implements Target {
    }

    /**
     * A game mode's own cards, which a deck of that mode is built from. cards is read at each use, and saved runs after each save.
     * seen runs when the editor closes, because the player has now seen the new cards. mainOnly keeps every section but the main deck unchanged.
     * rules, or null, limits what may be taken out. Such a deck is not checked against its format.
     */
    public record Collection(String owner, Supplier<CardPool> cards, Predicate<PaperCard> isNew, Runnable seen,
            Function<Deck, List<CardEdition>> landSets, Runnable saved, boolean mainOnly, Rules rules) {
    }

    /** A collection's rules for taking cards out of the main deck. */
    public interface Rules {
        /** Why these cards cannot be taken out, or null. */
        String refuse(CardPool removed);

        /** The main deck changed, by undo or not, and lost these cards. It runs before the deck is saved. */
        void changed(CardPool removed, boolean undo);

        /** How many cards that are not free may be taken out. */
        int credits();

        /** Whether taking this card out costs nothing. */
        boolean free(PaperCard card);

        /** The names of the basic lands that may be added. */
        Set<String> basics();
    }

    /** Tells a guest's browser that its deck changed. text is the deck as .dck text, or null when it was deleted. */
    interface DeviceSink {
        void deviceDeck(String id, String text, GameType format);
    }

    private record Snapshot(Deck deck, LegalityScope check) {
    }

    /** Built once here. StaticData's sorted list is built lazily without a lock, so two editors opening at once could read it half sorted. */
    private static final class LandSets {
        static final List<Edition> ALL = build();

        private static List<Edition> build() {
            final List<CardEdition> editions = new ArrayList<>();
            for (final CardEdition e : StaticData.instance().getEditions()) {
                if (e.hasBasicLands()) {
                    editions.add(e);
                }
            }
            editions.sort(Comparator.reverseOrder());
            return editions.stream().map(e -> new Edition(e.getCode(), e.getName())).toList();
        }
    }
}
