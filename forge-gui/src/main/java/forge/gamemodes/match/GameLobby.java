package forge.gamemodes.match;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.primitives.Ints;
import org.apache.commons.lang3.StringUtils;

import forge.LobbyPlayer;
import forge.PlayerIdentity;
import forge.ai.AIOption;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.deck.FormatChoices;
import forge.game.Game;
import forge.game.GameFormat;
import forge.game.GameType;
import forge.game.IHasGameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.net.NetworkEventView;
import forge.gamemodes.net.event.UpdateLobbyPlayerEvent;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.TournamentField;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.interfaces.IGuiGame;
import forge.gui.util.SOptionPane;
import forge.interfaces.IGameController;
import forge.interfaces.IUpdateable;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.Localizer;
import forge.util.NameGenerator;

import java.io.Serializable;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

public abstract class GameLobby implements IHasGameType {
    private final static int MAX_PLAYERS = 8;
    private static final char SETUP_SEPARATOR = '|';
    private static final String SETUP_VARIANTS = "variants:";
    private static final String SETUP_FORMAT = "format:";

    private GameLobbyData data = new GameLobbyData();
    private GameType currentGameType = GameType.Constructed;
    private int lastArchenemy = 0;

    private IUpdateable listener;

    // In the order they started
    private final List<HostedMatch> matches = new CopyOnWriteArrayList<>();
    private final Set<Integer> startingSeats = new HashSet<>();

    public boolean isAllowNetworking() {
        return true;
    }

    public final boolean isMatchActive() {
        return matches.stream().anyMatch(match -> !match.isMatchOver());
    }

    /** The match that started last, or null. */
    public HostedMatch getHostedMatch() {
        return matches.stream().reduce((earlier, later) -> later).orElse(null);
    }

    /** The seat's match, which may already be over, or null. */
    public HostedMatch getHostedMatch(final int index) {
        final LobbySlot seat = getSlot(index);
        return matches.stream().filter(match -> match.getSeats().contains(seat)).findFirst().orElse(null);
    }

    public boolean isPlaying(final int index) {
        final HostedMatch match = getHostedMatch(index);
        // A match that is only starting has no game yet
        return match != null && match.getGame() != null && !match.isMatchOver();
    }

    /** Whether the game belongs to a match of this lobby. The host can play another game beside them. */
    public boolean isHosting(final Game game) {
        return matches.stream().anyMatch(match -> match.getGame() == game);
    }

    public void setListener(final IUpdateable listener) {
        this.listener = listener;
    }

    public GameLobbyData getData() {
        return data;
    }
    public void setData(final GameLobbyData data) {
        this.data = data;
        updateView(true);
    }

    public GameType getGameType() {
        return currentGameType;
    }
    public void setGameType(final GameType type) {
        currentGameType = type;
    }

    public boolean hasAnyVariant() {
        return !data.appliedVariants.isEmpty();
    }

    public boolean hasVariant(final GameType variant) {
        return data.appliedVariants.contains(variant);
    }

    /** The format every deck must be legal in, or null when the lobby sets none. */
    @Override
    public GameFormat getFormat() {
        final String name = data.getFormatName();
        return name == null ? null : FModel.getFormats().get(name);
    }
    private void setFormat(final GameFormat format) {
        final String name = format == null || format == GameFormat.NoFormat ? null : format.getName();
        if (!Objects.equals(name, data.getFormatName())) {
            data.setFormatName(name);
            updateView(true);
        }
    }

    /** The Format dropdown entry the applied variants and format select: a GameType or a GameFormat. */
    public Object getFormatChoice() {
        for (final GameType type : FormatChoices.FORMAT_GAME_TYPES) {
            if (hasVariant(type)) {
                return type;
            }
        }
        final GameFormat format = getFormat();
        return format == null ? GameType.Constructed : format;
    }

    public void setFormatChoice(final Object choice) {
        if (choice instanceof GameType type && type != GameType.Constructed) {
            setFormat(null);
            applyVariant(type);
            return;
        }
        for (final GameType type : FormatChoices.FORMAT_GAME_TYPES) {
            removeVariant(type);
        }
        setFormat(choice instanceof GameFormat format ? format : null);
    }

    /**
     * Saves the applied variants and format for {@link #restoreSetup()} to apply in a later lobby.
     * Does nothing in a joined lobby, whose screens copy the host's setup into their controls.
     */
    public void saveSetup() {
        if (!hasControl()) {
            return;
        }
        final StringJoiner variants = new StringJoiner(",");
        for (final GameType variant : data.appliedVariants) {
            variants.add(variant.name());
        }
        String setup = SETUP_VARIANTS + variants;
        final String format = data.getFormatName();
        if (format != null) {
            try {
                // Custom format names may hold '=', which the preferences file splits each line on
                setup += SETUP_SEPARATOR + SETUP_FORMAT + URLEncoder.encode(format, "UTF-8");
            } catch (final UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        FModel.getPreferences().setPref(FPref.UI_LOBBY_SETUP, setup);
        FModel.getPreferences().save();
    }

    /**
     * Applies the variants and format that {@link #saveSetup()} saved. Any the lobby no longer offers are skipped,
     * for example an archived format once archived formats are turned off.
     */
    public void restoreSetup() {
        final List<Object> choices = FormatChoices.get(true);
        for (final String field : StringUtils.split(FModel.getPreferences().getPref(FPref.UI_LOBBY_SETUP), SETUP_SEPARATOR)) {
            if (field.startsWith(SETUP_VARIANTS)) {
                for (final String name : StringUtils.split(field.substring(SETUP_VARIANTS.length()), ',')) {
                    final GameType variant = GameType.smartValueOf(name);
                    if (variant != null && (choices.contains(variant) || FormatChoices.VARIANTS.contains(variant))) {
                        applyVariant(variant);
                    }
                }
            } else if (field.startsWith(SETUP_FORMAT)) {
                final GameFormat format;
                try {
                    format = FModel.getFormats().get(URLDecoder.decode(field.substring(SETUP_FORMAT.length()), "UTF-8"));
                } catch (final UnsupportedEncodingException | IllegalArgumentException e) {
                    // A hand-edited value can hold a broken escape
                    continue;
                }
                if (choices.contains(format)
                        || choices.contains(FormatChoices.ARCHIVED) && FormatChoices.getArchivedChoices().contains(format)) {
                    setFormat(format);
                }
            }
        }
    }

    public boolean hasAutoGeneratedVariant() {
        for (final GameType variant : data.appliedVariants) {
            if (variant.isAutoGenerated()) {
                return true;
            }
        }
        return false;
    }

    public int getNumberOfSlots() {
        return data.slots.size();
    }
    public LobbySlot getSlot(final int index) {
        if (index < 0 || index >= getNumberOfSlots()) {
            return null;
        }
        return data.slots.get(index);
    }

    /** First non-OPEN slot that isn't ready, or null if every filled slot is ready. */
    public LobbySlot findFirstUnreadySlot() {
        for (int i = 0; i < getNumberOfSlots(); i++) {
            LobbySlot slot = getSlot(i);
            if (slot == null || slot.getType() == LobbySlotType.OPEN || slot.isSittingOut()) continue;
            if (!slot.isReady()) return slot;
        }
        return null;
    }
    public void applyToSlot(final int index, final UpdateLobbyPlayerEvent event) {
        final LobbySlot slot = getSlot(index);
        if (slot == null || event == null) {
            throw new NullPointerException();
        }

        final int nSlots = getNumberOfSlots();
        final boolean triesToChangeArchenemy = event.getArchenemy() != null;
        final boolean archenemyRemoved = triesToChangeArchenemy && !event.getArchenemy();
        final boolean hasArchenemyChanged = triesToChangeArchenemy && slot.isArchenemy() != event.getArchenemy();

        final boolean changed = slot.apply(event) || hasArchenemyChanged;

        // Change archenemy teams
        if (hasVariant(GameType.Archenemy) && hasArchenemyChanged) {
            final int newArchenemy = archenemyRemoved ? lastArchenemy : index;
            if (archenemyRemoved) {
                lastArchenemy = index;
            }
            for (int otherIndex = 0; otherIndex < nSlots; otherIndex++) {
                final LobbySlot otherSlot = getSlot(otherIndex);
                final boolean becomesArchenemy = otherIndex == newArchenemy;
                if (!archenemyRemoved && otherSlot.isArchenemy() && !becomesArchenemy) {
                    lastArchenemy = otherIndex;
                }
                otherSlot.setIsArchenemy(becomesArchenemy);
            }
        }
        applyVariantTeams();

        if (event.getType() != null) {
            //refresh decklist for slot
            listener.update(index, event.getType());
        }

        if (changed) {
            updateView(false);
        }
    }

    public IGameController getController(final int index) {
        final HostedMatch match = getHostedMatch(index);
        return match == null ? null : match.getController(getSlot(index));
    }

    public abstract boolean hasControl();
    public abstract boolean mayEdit(int index);
    public abstract boolean mayControl(int index);
    public abstract boolean mayRemove(int index);
    protected abstract IGuiGame getGui(int index);
    protected abstract void onGameStarted();

    /** Largest number of slots this lobby may hold. Subclasses may narrow it. */
    public int getSlotLimit() {
        return MAX_PLAYERS;
    }
    public void addSlot() {
        final int newIndex = getNumberOfSlots();
        final LobbySlotType type = isAllowNetworking() ? LobbySlotType.OPEN : LobbySlotType.AI;
        addSlot(new LobbySlot(type, null, newIndex, newIndex, newIndex, false, !isAllowNetworking(), Collections.emptySet()));
    }
    protected final void addSlot(final LobbySlot slot) {
        if (slot == null) {
            throw new NullPointerException();
        }
        if (data.slots.size() >= getSlotLimit()) {
            return;
        }

        data.slots.add(slot);
        if (StringUtils.isEmpty(slot.getName()) && slot.getType() != LobbySlotType.OPEN) {
            slot.setName(randomName());
        }
        if (data.slots.size() == 1) {
            // If first slot, make archenemy
            slot.setIsArchenemy(true);
            lastArchenemy = 0;
        }
        applyVariantTeams();
        updateView(true);
    }
    public String randomName() {
        final List<String> names = Lists.newArrayListWithCapacity(MAX_PLAYERS);
        for (final LobbySlot slot : data.slots) {
            names.add(slot.getName());
        }
        return NameGenerator.getRandomName("Any", "Any", names);
    }
    protected final static String localName() {
        return FModel.getPreferences().getPref(FPref.PLAYER_NAME);
    }
    protected final static int[] localAvatarIndices() {
        return localIndices(FPref.UI_AVATARS);
    }
    protected final static int[] localSleeveIndices() {
        return localIndices(FPref.UI_SLEEVES);
    }
    /** Falls back to the seat's own index, as {@link #addSlot()} does, where a stored value is missing or invalid. */
    private static int[] localIndices(final FPref pref) {
        final String[] stored = FModel.getPreferences().getPref(pref).split(",");
        final int[] result = new int[stored.length];
        for (int i = 0; i < stored.length; i++) {
            final Integer val = Ints.tryParse(stored[i]);
            result[i] = val == null || val < 0 ? i : val;
        }
        return result;
    }

    public void removeSlot(final int index) {
        if (index < 0 || index >= data.slots.size()) {
            return;
        }

        if (getSlot(index).isArchenemy()) {
            getSlot(lastArchenemy).setIsArchenemy(true);
            // Should actually be a stack here, but that's rather involved for
            // such a nonimportant feature
            lastArchenemy = 0;
        } else if (lastArchenemy == index) {
            lastArchenemy = 0;
        } else if (index < lastArchenemy) {
            lastArchenemy--;
        }
        data.slots.remove(index);
        applyVariantTeams();
        updateView(false);
    }

    public void applyVariant(final GameType variant) {
        setGameType(variant);
        data.appliedVariants.add(variant);

        //ensure other necessary variants are unchecked
        switch (variant) {
        case Archenemy:
            data.appliedVariants.remove(GameType.ArchenemyRumble);
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            applyVariantTeams();
            break;
        case ArchenemyRumble:
            data.appliedVariants.remove(GameType.Archenemy);
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            break;
        case TwoHeadedGiant:
            // the other Commander variants and Vanguard set their own life totals, and Planechase has its own team rules (CR 901.12)
            data.appliedVariants.remove(GameType.Vanguard);
            data.appliedVariants.remove(GameType.Planechase);
            data.appliedVariants.remove(GameType.Archenemy);
            data.appliedVariants.remove(GameType.ArchenemyRumble);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            if (hasVariant(GameType.Commander)) {
                setGameType(GameType.Commander); // the desktop deck choosers follow the game type
            }
            applyVariantTeams();
            break;
        case Commander:
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case Oathbreaker:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case TinyLeaders:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case DuelCommander:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case Brawl:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case Planechase:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            break;
        case Vanguard:
            data.appliedVariants.remove(GameType.TwoHeadedGiant);
            data.appliedVariants.remove(GameType.MomirBasic);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case MomirBasic:
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.Vanguard);
            data.appliedVariants.remove(GameType.MoJhoSto);
            break;
        case MoJhoSto:
            data.appliedVariants.remove(GameType.Commander);
            data.appliedVariants.remove(GameType.Oathbreaker);
            data.appliedVariants.remove(GameType.TinyLeaders);
            data.appliedVariants.remove(GameType.DuelCommander);
            data.appliedVariants.remove(GameType.Brawl);
            data.appliedVariants.remove(GameType.Vanguard);
            data.appliedVariants.remove(GameType.MomirBasic);
            break;
        default:
            break;
        }
        updateView(true);
    }

    public void removeVariant(final GameType variant) {
        final boolean changed = data.appliedVariants.remove(variant);
        if (!changed) {
            return;
        }

        if (variant == GameType.TwoHeadedGiant || variant == GameType.Archenemy) {
            for (int i = 0; i < data.slots.size(); i++) {
                data.slots.get(i).setTeam(i);
            }
        }

        if (variant == currentGameType) {
            if (hasVariant(GameType.Commander)) {
                currentGameType = GameType.Commander;
            } else if (hasVariant(GameType.Oathbreaker)) {
                currentGameType = GameType.Oathbreaker;
            } else if (hasVariant(GameType.TinyLeaders)) {
                currentGameType = GameType.TinyLeaders;
            } else if (hasVariant(GameType.DuelCommander)) {
                currentGameType = GameType.DuelCommander;
            } else if (hasVariant(GameType.Brawl)) {
                currentGameType = GameType.Brawl;
            } else {
                currentGameType = GameType.Constructed;
            }
        }
        updateView(true);
    }

    public void clearVariants() {
        data.appliedVariants.clear();
    }

    public Iterable<GameType> getAppliedVariants() {
        return data.appliedVariants;
    }

    private static boolean isEnoughTeams(final List<LobbySlot> slots) {
        int lastTeam = -1;
        for (final LobbySlot slot : slots) {
            final int team = slot.getTeam();
            if (lastTeam == -1) {
                lastTeam = team;
            } else if (lastTeam != team) {
                return true;
            }
        }
        return false;
    }

    /** Under Archenemy a seat's team follows its archenemy flag. Under Two-Headed Giant seats pair up in order, so teammates sit together (CR 805.1). */
    private void applyVariantTeams() {
        if (hasVariant(GameType.TwoHeadedGiant)) {
            for (int i = 0; i < data.slots.size(); i++) {
                data.slots.get(i).setTeam(i / 2);
            }
            return;
        }
        if (!hasVariant(GameType.Archenemy)) {
            return;
        }
        for (final LobbySlot slot : data.slots) {
            slot.setTeam(slot.isArchenemy() ? 0 : 1);
        }
    }

    protected void updateView(final boolean fullUpdate) {
        if (listener != null) {
            listener.update(fullUpdate);
        }
    }

    /** Formats one "name: problem" line, indenting any card list the problem appends. */
    private static String legalityProblemEntry(final String name, final String problem) {
        return name + ": " + problem.replace("\n", "\n    ");
    }

    /** Lists every illegal deck in one warning and offers to ignore it. Returns true if the user chose to continue anyway. */
    public static boolean confirmIgnoreDeckLegality(final List<String> problems) {
        final Localizer localizer = Localizer.getInstance();
        final StringBuilder message = new StringBuilder(localizer.getMessage("lblDecksNotLegal"));
        message.append('\n');
        for (final String problem : problems) {
            message.append('\n').append(problem);
        }
        return SOptionPane.showConfirmDialog(message.toString(), localizer.getMessage("lblInvalidDeck"),
                localizer.getMessage("lblIgnore"), localizer.getMessage("lblCancel"), false);
    }

    /** The seats that play the match: neither open nor sitting out. */
    private List<LobbySlot> activeSlots() {
        final List<LobbySlot> activeSlots = Lists.newArrayListWithCapacity(getNumberOfSlots());
        for (final LobbySlot slot : data.slots) {
            if (slot.getType() != LobbySlotType.OPEN && !slot.isSittingOut()) {
                activeSlots.add(slot);
            }
        }
        return activeSlots;
    }

    private boolean isCommanderMatch() {
        final Set<GameType> variantTypes = data.appliedVariants;
        return variantTypes.contains(GameType.Brawl) || variantTypes.contains(GameType.TinyLeaders) || variantTypes.contains(GameType.Oathbreaker)
                || variantTypes.contains(GameType.DuelCommander) || variantTypes.contains(GameType.Commander);
    }

    /** The variant that deals every seat its deck, or null. A Commander match deals none. */
    private GameType autoGeneratedVariant() {
        if (isCommanderMatch()) {
            return null;
        }
        for (final GameType variant : data.appliedVariants) {
            if (variant.isAutoGenerated()) {
                return variant;
            }
        }
        return null;
    }

    /**
     * Everything that stops the match before a player is built, in the order startGame meets them: too few players or teams, a seat that
     * is not ready or has no deck, then a Vanguard seat with no avatar. deckOf gives the deck that the seat at each
     * index will play, which a screen can hold before the slot does.
     */
    public List<String> startProblems(final IntFunction<Deck> deckOf) {
        final Localizer localizer = Localizer.getInstance();
        final List<LobbySlot> activeSlots = activeSlots();
        if (activeSlots.size() < 2) {
            return List.of(localizer.getMessage("lblRequiredLeastTwoPlayerStartGame"));
        }
        if (hasVariant(GameType.TwoHeadedGiant) && (activeSlots.size() != 4 || data.slots.size() != 4)) {
            return List.of(localizer.getMessage("lblTwoHeadedGiantNeedsFourPlayers"));
        }
        final List<String> problems = new ArrayList<>();
        if (!isEnoughTeams(activeSlots)) {
            problems.add(localizer.getMessage("lblNotEnoughTeams"));
        }
        final boolean dealt = autoGeneratedVariant() != null;
        for (int i = 0; i < getNumberOfSlots(); i++) {
            final LobbySlot slot = getSlot(i);
            if (!activeSlots.contains(slot)) {
                continue;
            }
            if (!slot.isReady()) {
                problems.add(localizer.getMessage("lblPlayerIsNotReady", slot.getName()));
            }
            // A second match would take the seat, and the server would lose track of the first
            if (isAllowNetworking() && isPlaying(i)) {
                problems.add(localizer.getMessage("lblPlayerIsStillPlaying", slot.getName()));
            }
            if (deckOf.apply(i) == null && !dealt) {
                problems.add(localizer.getMessage("lblPleaseSpecifyPlayerDeck", slot.getName()));
            }
        }
        if (hasVariant(GameType.Vanguard)) {
            for (int i = 0; i < getNumberOfSlots(); i++) {
                final Deck deck = deckOf.apply(i);
                final CardPool avatarPool = deck == null ? null : deck.get(DeckSection.Avatar);
                if (activeSlots.contains(getSlot(i)) && (avatarPool == null || avatarPool.countAll() == 0)) {
                    problems.add(localizer.getMessage("lblNoSelectedVanguardAvatarForPlayer", getSlot(i).getName()));
                }
            }
        }
        return problems;
    }

    /** The seats in the order a tournament takes them: the player's first, then the player's team, then each other team's together. */
    private List<Integer> tournamentSeats(final int you) {
        final int yours = getSlot(you).getTeam();
        return IntStream.range(0, getNumberOfSlots()).boxed().sorted(Comparator.comparing((Integer i) -> i != you)
                .thenComparing(i -> getSlot(i).getTeam() != yours).thenComparingInt(i -> getSlot(i).getTeam())).collect(Collectors.toList());
    }

    /**
     * Why this table cannot play a tournament of this structure and shape against the computer, or null. you is the player's seat;
     * every other seat must be an AI's. A tournament plays its format without variants.
     */
    public String tournamentProblem(final int you, final Structure structure, final MatchShape shape) {
        final Localizer localizer = Localizer.getInstance();
        final GameType format = getFormatChoice() instanceof GameType type ? type : GameType.Constructed;
        for (final GameType variant : getAppliedVariants()) {
            if (variant != format || format.isAutoGenerated()) {
                return localizer.getMessage("lblTourneyNoVariants");
            }
        }
        final List<Integer> teamOf = new ArrayList<>();
        for (int i = 0; i < getNumberOfSlots(); i++) {
            if (i != you && getSlot(i).getType() != LobbySlotType.AI) {
                return localizer.getMessage("lblTourneyAiSeatsOnly");
            }
            teamOf.add(getSlot(i).getTeam());
        }
        return Tournament.problem(structure, shape, teamOf);
    }

    /**
     * Enters the seats in a new tournament. {@link #tournamentProblem} has checked that they can play it. you is the player's seat,
     * and deckOf is as for startProblems.
     */
    public TournamentField enterTournament(final int you, final String name, final Settings settings, final IntFunction<Deck> deckOf) {
        final List<PlayerIdentity> players = new ArrayList<>();
        final List<Deck> decks = new ArrayList<>();
        for (final int seat : tournamentSeats(you)) {
            final LobbySlot slot = getSlot(seat);
            players.add(new PlayerIdentity(slot.getName(), slot.getAvatarIndex(), slot.getSleeveIndex(), StringUtils.defaultString(slot.getAiProfile())));
            decks.add(deckOf.apply(seat));
        }
        return TournamentField.enter(name, settings, players, GameType.Constructed, data.appliedVariants, getFormat(), decks);
    }

    /**
     * The decks that break their format's rules, which startGame lets the player ignore. They are listed whether or not deck legality
     * is enforced. The deck format, card pool and commander checks skip a seat with no deck, because
     * startProblems reports it. deckOf is as for startProblems.
     */
    public List<String> legalityProblems(final IntFunction<Deck> deckOf) {
        final List<String> legalityProblems = new ArrayList<>();
        final List<LobbySlot> activeSlots = activeSlots();
        final Set<GameType> variantTypes = data.appliedVariants;
        final boolean isCommanderMatch = isCommanderMatch();
        final GameType autoGenerateVariant = autoGeneratedVariant();

        //Auto-generated decks don't need to be checked here
        //Commander deck replaces regular deck and is checked later
        if (autoGenerateVariant == null && !isCommanderMatch) {
            final DeckFormat deckFormat = data.isLimitedMode() ? DeckFormat.Limited : GameType.Constructed.getDeckFormat();
            for (final LobbySlot slot : activeSlots) {
                final Deck deck = deckOf.apply(data.slots.indexOf(slot));
                final String errMsg = deck == null ? null : deckFormat.getDeckConformanceProblem(deck);
                if (null != errMsg) {
                    legalityProblems.add(legalityProblemEntry(slot.getName(), errMsg));
                }
            }
        }

        final GameFormat format = getFormat();
        if (format != null && autoGenerateVariant == null && !data.isLimitedMode()) {
            for (final LobbySlot slot : activeSlots) {
                final Deck deck = deckOf.apply(data.slots.indexOf(slot));
                final String errMsg = deck == null ? null : format.getDeckConformanceProblem(deck);
                if (errMsg != null) {
                    legalityProblems.add(legalityProblemEntry(slot.getName(),
                            Localizer.getInstance().getMessage("lblNotLegalInFormat", format.getName(), errMsg)));
                }
            }
        }

        if (variantTypes.isEmpty()) {
            return legalityProblems;
        }
        final GameType baseGameType = data.isLimitedMode() ? data.getLimitedType() : GameType.Constructed;
        for (final LobbySlot slot : activeSlots) {
            final String name = slot.getName();
            // A dealt deck takes its planes and schemes from the seat's own deck
            final Deck deck = deckOf.apply(data.slots.indexOf(slot));
            if (isCommanderMatch && deck != null) {
                final GameType commanderGameType =
                        variantTypes.contains(GameType.Oathbreaker) ? GameType.Oathbreaker :
                            variantTypes.contains(GameType.TinyLeaders) ? GameType.TinyLeaders :
                                variantTypes.contains(GameType.DuelCommander) ? GameType.DuelCommander :
                                variantTypes.contains(GameType.Brawl) ? GameType.Brawl :
                                    baseGameType == GameType.CommanderDraft ? GameType.CommanderDraft :
                                        GameType.Commander;
                final String errMsg = commanderGameType.getDeckFormat().getDeckConformanceProblem(deck);
                if (errMsg != null) {
                    legalityProblems.add(legalityProblemEntry(name, errMsg));
                }
            }

            if (variantTypes.contains(GameType.ArchenemyRumble)
                    || (variantTypes.contains(GameType.Archenemy) && slot.isArchenemy())) {
                final String errMsg = DeckFormat.getSchemeSectionConformanceProblem(deck == null ? null : deck.get(DeckSection.Schemes));
                if (null != errMsg) {
                    legalityProblems.add(legalityProblemEntry(name, errMsg));
                }
            }

            if (variantTypes.contains(GameType.Planechase)) {
                final String errMsg = DeckFormat.getPlaneSectionConformanceProblem(deck == null ? null : deck.get(DeckSection.Planes));
                if (null != errMsg) {
                    legalityProblems.add(legalityProblemEntry(name, errMsg));
                }
            }
        }
        return legalityProblems;
    }

    /** Returns a runnable to start a match with the applied variants if allowed. */
    public Runnable startGame() {
        final List<String> problems = startProblems(i -> getSlot(i).getDeck());
        if (!problems.isEmpty()) {
            SOptionPane.showMessageDialog(problems.get(0));
            return null;
        }
        final List<LobbySlot> activeSlots = activeSlots();

        final Set<GameType> variantTypes = data.appliedVariants;
        final GameType autoGenerateVariant = autoGeneratedVariant();

        final List<String> legalityProblems = FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)
                ? legalityProblems(i -> getSlot(i).getDeck()) : List.of();

        final GameType baseGameType = data.isLimitedMode() ? data.getLimitedType() : GameType.Constructed;

        final List<RegisteredPlayer> players = new ArrayList<>();
        final Map<RegisteredPlayer, IGuiGame> guis = Maps.newHashMap();
        final Map<RegisteredPlayer, LobbySlot> playerToSlot = Maps.newHashMap();
        boolean hasNameBeenSet = false;
        for (final LobbySlot slot : activeSlots) {
            final IGuiGame gui = getGui(data.slots.indexOf(slot));
            final String name = slot.getName();
            final int avatar = slot.getAvatarIndex();
            final int sleeve = slot.getSleeveIndex();
            final boolean isArchenemy = slot.isArchenemy();
            final int team = slot.getTeam();
            final Set<AIOption> aiOptions = slot.getAiOptions(); // TODO: could AiOptions carry the choice of which AI is selected to play against?

            final boolean isAI = slot.getType() == LobbySlotType.AI;
            final LobbyPlayer lobbyPlayer;
            if (isAI) {
                String aiProfileOverride = slot.getAiProfile();
                lobbyPlayer = GamePlayerUtil.createAiPlayer(name, avatar, sleeve, aiOptions, aiProfileOverride);
            } else {
                boolean setNameNow = false;
                if (!hasNameBeenSet && slot.getType() == LobbySlotType.LOCAL) {
                    setNameNow = true;
                    hasNameBeenSet = true;
                }
                lobbyPlayer = GamePlayerUtil.getGuiPlayer(name, avatar, sleeve, setNameNow);
            }
            final Deck slotDeck = slot.getDeck();
            lobbyPlayer.setSleeveArtKey(slotDeck == null ? "" : slotDeck.getSleeveArtKey());
            lobbyPlayer.setSleeveArtOffset(slotDeck == null ? Deck.DEFAULT_SLEEVE_OFFSET : slotDeck.getSleeveArtOffset());

            Deck deck = slot.getDeck();
            if (autoGenerateVariant != null) {
                deck = autoGenerateVariant.autoGenerateDeck(null);
                // The generated deck replaces the seat's cards, not the planes and schemes it brought
                if (slotDeck != null) {
                    for (final DeckSection section : List.of(DeckSection.Planes, DeckSection.Schemes)) {
                        if (slotDeck.has(section)) {
                            deck.putSection(section, slotDeck.get(section));
                        }
                    }
                }
            }

            RegisteredPlayer rp;
            if (variantTypes.isEmpty()) {
                rp = new RegisteredPlayer(deck);
            } else {
                final CardPool avatarPool = deck.get(DeckSection.Avatar);

                Iterable<PaperCard> schemes = null;
                Iterable<PaperCard> planes = null;

                if (variantTypes.contains(GameType.ArchenemyRumble)
                        || (variantTypes.contains(GameType.Archenemy) && isArchenemy)) {
                    final CardPool schemePool = deck.get(DeckSection.Schemes);
                    schemes = schemePool == null ? Collections.emptyList() : schemePool.toFlatList();
                }

                if (variantTypes.contains(GameType.Planechase)) {
                    final CardPool planePool = deck.get(DeckSection.Planes);
                    planes = planePool == null ? Collections.emptyList() : planePool.toFlatList();
                }

                rp = RegisteredPlayer.forVariants(activeSlots.size(), variantTypes, deck, schemes, isArchenemy, planes, avatarPool);
            }

            rp.setTeamNumber(team);
            players.add(rp.setPlayer(lobbyPlayer));

            if (!isAI) {
                guis.put(rp, gui);
            }
            playerToSlot.put(rp, slot);
        }

        if (!legalityProblems.isEmpty() && !confirmIgnoreDeckLegality(legalityProblems)) {
            return null;
        }

        //if above checks succeed, return runnable that can be used to finish starting game
        return () -> {
            final HostedMatch match = GuiBase.getInterface().hostMatch();
            startAdopted(match, playerToSlot, () -> match.startMatch(baseGameType, variantTypes, players, guis));
        };
    }

    /**
     * Makes a match this lobby's, so the server finds each seat's controller and match through the lobby.
     * A seat belongs to the match it joined last, so an earlier match that shares one is no longer this lobby's.
     */
    public void adopt(final HostedMatch match, final Map<RegisteredPlayer, LobbySlot> seats) {
        match.setSeats(seats);
        match.setOnMatchOver(() -> {
            if (matches.remove(match)) {
                onMatchOver(match);
            }
        });
        matches.removeIf(earlier -> !Collections.disjoint(earlier.getSeats(), seats.values()));
        matches.add(match);
    }

    /** Adopts the match before it starts, so a player who drops during the start keeps the seat for a reconnect. */
    private void startAdopted(final HostedMatch match, final Map<RegisteredPlayer, LobbySlot> seats, final Runnable start) {
        adopt(match, seats);
        try {
            start.run();
        } catch (final RuntimeException | Error e) {
            matches.remove(match);
            throw e;
        }
        onGameStarted();
    }

    /**
     * Starts a match that a game mode built itself beside the ones already running, with each player in the given seat of
     * this lobby. An AI needs no seat. It does not read the seats' decks or the lobby's variants.
     * It throws if a seat is still playing, or if another thread is starting a match with it.
     */
    public final HostedMatch startPrepared(final PreparedMatch match, final Map<RegisteredPlayer, Integer> seats) {
        return startPrepared(match, seats, started -> { });
    }

    /** Lets the caller set hooks on the hosted match before it starts. */
    public HostedMatch startPrepared(final PreparedMatch match, final Map<RegisteredPlayer, Integer> seats, final Consumer<HostedMatch> beforeStart) {
        // The start waits for the EDT, so it reserves its seats instead of holding a lock
        synchronized (startingSeats) {
            for (final int seat : seats.values()) {
                if (startingSeats.contains(seat) || isPlaying(seat)) {
                    throw new IllegalStateException("Seat " + seat + " is still playing");
                }
            }
            startingSeats.addAll(seats.values());
        }
        try {
            return startInSeats(match, seats, beforeStart);
        } finally {
            synchronized (startingSeats) {
                startingSeats.removeAll(seats.values());
            }
        }
    }

    private HostedMatch startInSeats(final PreparedMatch match, final Map<RegisteredPlayer, Integer> seats, final Consumer<HostedMatch> beforeStart) {
        final AtomicBoolean rematchBegan = new AtomicBoolean();
        // A match that is over can still begin a rematch, which also happens on the EDT
        FThreads.invokeInEdtAndWait(() -> {
            if (seats.values().stream().anyMatch(this::isPlaying)) {
                rematchBegan.set(true);
                return;
            }
            seats.values().stream().map(this::getHostedMatch).filter(Objects::nonNull).forEach(HostedMatch::quit);
        });
        if (rematchBegan.get()) {
            throw new IllegalStateException("A seat has begun a rematch");
        }
        final Map<RegisteredPlayer, IGuiGame> guis = new HashMap<>();
        final Map<RegisteredPlayer, LobbySlot> slots = new HashMap<>();
        for (final Map.Entry<RegisteredPlayer, Integer> e : seats.entrySet()) {
            final LobbySlot slot = getSlot(e.getValue());
            slots.put(e.getKey(), slot);
            if (slot.getType() != LobbySlotType.AI) {
                guis.put(e.getKey(), Objects.requireNonNull(getGui(e.getValue()), "The seat's player has left"));
            }
        }
        // hostMatch() replaces this machine's current match, so only a match played or watched here uses it
        final boolean playedHere = guis.isEmpty() || slots.values().stream().anyMatch(slot -> slot.getType() == LobbySlotType.LOCAL);
        final HostedMatch started = playedHere ? GuiBase.getInterface().hostMatch() : new HostedMatch();
        beforeStart.accept(started);
        startAdopted(started, slots, () -> started.startMatch(match.rules(), match.variants(), match.players(), guis, null));
        return started;
    }

    protected void onMatchOver(final HostedMatch match) {
        updateView(true);
    }

    public final static class GameLobbyData implements Serializable {
        private static final long serialVersionUID = 9184758307999646864L;

        private final Set<GameType> appliedVariants = EnumSet.noneOf(GameType.class);
        private final List<LobbySlot> slots = Lists.newArrayList();
        private NetworkEventView eventView;
        /** The game type a Limited match starts with, or null in Constructed mode. */
        private GameType limitedType;
        private String activeEventId;
        private boolean activeConformance;
        private int maximumCommanderBracket = 5; // mirrors DECKGEN_MAXIMUM_COMMANDER_BRACKET default (off)
        private String formatName;

        @Override
        public String toString() {
            final long ready = slots.stream().filter(LobbySlot::isReady).count();
            return slots.size() + " slots, " + ready + " ready" + (appliedVariants.isEmpty() ? "" : ", " + appliedVariants);
        }

        public GameLobbyData() {
        }

        public NetworkEventView getEventView() {
            return eventView;
        }
        public void setEventView(final NetworkEventView view) {
            this.eventView = view;
        }
        public boolean isLimitedMode() {
            return limitedType != null;
        }
        public GameType getLimitedType() {
            return limitedType;
        }
        public void setLimitedType(final GameType type) {
            this.limitedType = type;
        }
        public String getActiveEventId() {
            return activeEventId;
        }
        public void setActiveEventId(final String id) {
            this.activeEventId = id;
        }
        public boolean isActiveConformance() {
            return activeConformance;
        }
        public void setActiveConformance(final boolean conformance) {
            this.activeConformance = conformance;
        }
        public int getMaximumCommanderBracket() {
            return maximumCommanderBracket;
        }
        public void setMaximumCommanderBracket(final int bracket) {
            this.maximumCommanderBracket = bracket;
        }
        public String getFormatName() {
            return formatName;
        }
        public void setFormatName(final String name) {
            this.formatName = name;
        }
    }
}
