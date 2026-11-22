package forge.gamemodes.match.input;

import com.google.common.collect.Lists;
import forge.ai.ComputerUtilMana;
import forge.ai.PlayerControllerAi;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.card.CardCollection;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.player.PlayerController.FullControlFlag;
import forge.game.player.PlayerView;
import forge.game.player.actions.PayManaFromPoolAction;
import forge.game.player.actions.PlayerAction;
import forge.game.player.actions.SelectCardAction;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityView;
import forge.gui.FThreads;
import forge.player.PlayerControllerHuman;
import forge.util.Evaluator;
import forge.util.ITriggerEvent;
import forge.util.Localizer;
import forge.util.TextUtil;

import java.util.*;

public abstract class InputPayMana extends InputSyncronizedBase {
    private static final long serialVersionUID = 718128600948280315L;

    protected int phyLifeToLose = 0;

    protected final Player player;
    protected final Game game;
    protected ManaCostBeingPaid manaCost;
    protected final SpellAbility saPaidFor;
    protected boolean effect;
    protected boolean mandatory = false;
    private final boolean wasFloatingMana;
    private final Queue<Card> delaySelectCards = new LinkedList<>();

    private boolean bPaid = false;
    /** null = not yet evaluated, or not payable; otherwise cards Auto would tap */
    private CardCollection autoPayManaSources = null;
    private boolean autoPayManaSourcesKnown = false;

    private boolean locked = false;

    protected InputPayMana(final PlayerControllerHuman controller, final SpellAbility saPaidFor0, final Player player0, final boolean effect) {
        super(controller);
        player = player0;
        game = player.getGame();
        saPaidFor = saPaidFor0;
        this.effect = effect;

        //if player is floating mana, show mana pool to make it easier to use that mana
        wasFloatingMana = !player.getManaPool().isEmpty();
        if (wasFloatingMana) {
            getController().getGui().showManaPool(PlayerView.get(player));
        }
    }

    @Override
    protected void onStop() {
        if (!isFinished()) {
            // Clear current Mana cost being paid for SA
            saPaidFor.setManaCostBeingPaid(null);
            player.popPaidForSA();

            if (wasFloatingMana) { //hide mana pool if it was shown due to floating mana
                getController().getGui().hideManaPool(PlayerView.get(player));
            }
        }
    }

    @Override
    protected boolean onCardSelected(final Card card, final List<Card> otherCardsToSelect, final ITriggerEvent triggerEvent) {
        if (getController().getGui().isLibgdxPort()) {
            // Mobile Forge allows to tap cards underneath the current card even if the current one is tapped
            if (otherCardsToSelect != null) {
                for (Card c : otherCardsToSelect) {
                    for (SpellAbility sa : getAllManaAbilities(c)) {
                        if (sa.canPlay()) {
                            delaySelectCards.add(c);
                            break;
                        }
                    }
                }
            }
            if (!getAllManaAbilities(card).isEmpty() && activateManaAbility(card)) {
                return true;
            }
            return activateDelayedCard();
        }

        List<SpellAbility> manaAbilities = getAllManaAbilities(card);
        // Skip the menu when only one of the card's abilities produces a color the cost still needs
        SpellAbility obvious = findObviousManaAbility(manaAbilities, manaCost, saPaidFor, player);
        if (obvious != null) {
            return activateManaAbility(card, obvious);
        }
        // Desktop Forge floating menu functionality
        if (manaAbilities.size() == 1) {
            return activateManaAbility(card, manaAbilities.get(0));
        }
        SpellAbility spellAbility = getController().macros().rememberedManaAbility(manaAbilities);
        if (spellAbility == null) {
            spellAbility = getController().getAbilityToPlay(card, manaAbilities, triggerEvent);
        }
        if (spellAbility != null) {
            return activateManaAbility(card, spellAbility);
        }
        return true;
    }

    protected List<SpellAbility> getAllManaAbilities(Card card) {
        return getAllManaAbilities(card, player);
    }

    /**
     * Returns the single ability among {@code abilities} that is the only sensible way to pay the
     * remaining cost (e.g. tapping Savannah when {G} is still owed), or null when the player should
     * be asked. Mirrors the express mana choice in {@link #activateManaAbility(Card, SpellAbility)}:
     * it never guesses when the spell tracks the mana spent, when only generic mana is left, or when
     * an ability isn't a plain, undoable tap-for-mana.
     */
    static SpellAbility findObviousManaAbility(final List<SpellAbility> abilities, final ManaCostBeingPaid manaCost,
            final SpellAbility saPaidFor, final Player player) {
        if (abilities.size() < 2 || saPaidFor.tracksManaSpent()) {
            return null;
        }

        byte colorCanUse = 0;
        byte colorNeeded = 0;
        for (final byte color : ManaAtom.MANATYPES) {
            if (manaCost.isAnyPartPayableWith(color, player.getManaPool())) { colorCanUse |= color; }
            if (manaCost.needsColor(color, player.getManaPool()))           { colorNeeded |= color; }
        }
        if (colorNeeded == 0) { // only generic left: any ability works, so the choice is the player's
            return null;
        }
        if (manaCost.isAnyPartPayableWith((byte) ManaAtom.GENERIC, player.getManaPool())) {
            colorCanUse |= ManaAtom.GENERIC;
        }

        SpellAbility match = null;
        int amountOfMana = -1;
        for (final SpellAbility ma : abilities) {
            if (!ma.isManaAbilityFor(saPaidFor, colorCanUse)) {
                continue;
            }
            if (!isExpressChoiceSafe(ma, saPaidFor)) {
                return null;
            }
            int maAmount = ma.totalAmountOfManaGenerated(saPaidFor, true);
            if (amountOfMana == -1) {
                amountOfMana = maAmount;
            } else if (amountOfMana != maAmount) {
                return null;
            }
            if (ma.isManaAbilityFor(saPaidFor, colorNeeded)) {
                if (match != null) {
                    return null; // more than one ability can produce a needed color
                }
                match = ma;
            }
        }
        return match;
    }

    /** Whether an ability is simple enough that picking it on the player's behalf can't hurt. */
    private static boolean isExpressChoiceSafe(final SpellAbility ma, final SpellAbility saPaidFor) {
        return ma.isUndoable() && ma.getPayCosts().isRenewableResource() && ma.getSubAbility() == null
                && !ma.isManaCannotCounter(saPaidFor);
    }

    /**
     * The playable mana abilities of {@code card} for {@code activator}. Only mana abilities (and
     * their alternative costs) are considered, never spells, so this does not reach the stack
     * look-ahead in {@link GameActionUtil#getAlternativeCosts} that rewrites layer state through
     * {@code checkStaticAbilities}. That makes it the right predicate for UI-thread callers
     * such as the payment highlights, which must not mutate the game while the game thread runs.
     */
    public static List<SpellAbility> getAllManaAbilities(Card card, Player activator) {
        List<SpellAbility> result = Lists.newArrayList();
        for (SpellAbility sa : card.getManaAbilities()) {
            result.add(sa);
            result.addAll(GameActionUtil.getAlternativeCosts(sa, activator, false));
        }
        final Collection<SpellAbility> toRemove = Lists.newArrayListWithCapacity(result.size());
        for (final SpellAbility sa : result) {
            sa.setActivatingPlayer(activator);
            if (sa.canPlay(true)) {
                continue;
            }
            toRemove.add(sa);
        }
        result.removeAll(toRemove);
        return result;
    }

    @Override
    public String getActivateAction(Card card) {
        for (SpellAbility sa : getAllManaAbilities(card)) {
            if (sa.canPlay()) {
                return Localizer.getInstance().getMessage("lblPayManaWithCard");
            }
        }
        return null;
    }

    private boolean activateDelayedCard() {
        if (delaySelectCards.isEmpty()) {
            return false;
        }
        if (manaCost.isPaid()) {
            delaySelectCards.clear(); //clear delayed cards if mana cost already paid
            return false;
        }
        if (activateManaAbility(delaySelectCards.poll())) {
            return true;
        }
        return activateDelayedCard();
    }

    @Override
    public boolean selectAbility(final SpellAbility ab) {
        if (ab != null && ab.isManaAbility()) {
            return activateManaAbility(ab.getHostCard(), ab);
        }
        return false;
    }

    @Deprecated
    public List<SpellAbility> getUsefulManaAbilities(Card card) {
        List<SpellAbility> abilities = new ArrayList<>();

        if (card.getController() != player) {
            return abilities;
        }

        byte colorCanUse = 0;
        for (final byte color : ManaAtom.MANATYPES) {
            if (manaCost.isAnyPartPayableWith(color, player.getManaPool())) {
                colorCanUse |= color;
            }
        }
        if (manaCost.isAnyPartPayableWith((byte) ManaAtom.GENERIC, player.getManaPool())) {
            colorCanUse |= ManaAtom.GENERIC;
        }
        if (colorCanUse == 0) { // no mana cost or something
            return abilities;
        }

        //        final String typeRes = manaCost.getSourceRestriction();
        //        if (StringUtils.isNotBlank(typeRes) && !card.getType().hasStringType(typeRes)) {
        //            return abilities;
        //        }

        for (SpellAbility ma : getAllManaAbilities(card)) {
            ma.setActivatingPlayer(player);
            if (ma.isManaAbilityFor(saPaidFor, colorCanUse))
                abilities.add(ma);
        }
        return abilities;
    }

    public void useManaFromPool(byte colorCode) {
        // find the matching mana in pool.
        if (player.getManaPool().tryPayCostWithColor(colorCode, saPaidFor, manaCost, saPaidFor.getPayingMana())) {
            // Record paying mana from pool here
            getController().macros().addRememberedAction(new PayManaFromPoolAction(colorCode));
            showMessage();
        }
    }

    protected boolean activateManaAbility(final Card card) {
        return activateManaAbility(card, null);
    }
    protected boolean activateManaAbility(final Card card, SpellAbility chosenAbility) {
        if (locked) {
            System.err.print("Should wait till previous call to playAbility finishes.");
            return false;
        }

        // make sure computer's lands aren't selected

        byte colorCanUse = 0;
        byte colorNeeded = 0;

        for (final byte color : ManaAtom.MANATYPES) {
            if (manaCost.isAnyPartPayableWith(color, player.getManaPool())) { colorCanUse |= color; }
            if (manaCost.needsColor(color, player.getManaPool()))           { colorNeeded |= color; }
        }
        if (manaCost.isAnyPartPayableWith((byte) ManaAtom.GENERIC, player.getManaPool())) {
            colorCanUse |= ManaAtom.GENERIC;
        }

        if (colorCanUse == 0) { // no mana cost or something
            return false;
        }

        final SpellAbility chosen;

        if (chosenAbility == null) {
            HashMap<SpellAbilityView, SpellAbility> abilitiesMap = new HashMap<>();
            // you can't remove unneeded abilities inside a for (am:abilities) loop :(

            boolean guessAbilityWithRequiredColors = true;
            int amountOfMana = -1;
            for (SpellAbility ma : getAllManaAbilities(card)) {
                ma.setActivatingPlayer(player);

                if (!ma.isManaAbilityFor(saPaidFor, colorCanUse)) { continue; }

                // If Mana Abilities produce differing amounts of mana, let the player choose
                int maAmount = ma.totalAmountOfManaGenerated(saPaidFor, true);
                if (amountOfMana == -1) {
                    amountOfMana = maAmount;
                } else if (amountOfMana != maAmount) {
                    guessAbilityWithRequiredColors = false;
                }

                abilitiesMap.put(ma.getView(), ma);

                // skip express mana if the ability is not undoable or reusable
                if (!isExpressChoiceSafe(ma, saPaidFor)) {
                    guessAbilityWithRequiredColors = false;
                }
            }

            if (abilitiesMap.isEmpty()) {
                return false;
            }

            // Store some information about color costs to help with any mana choices
            if (colorNeeded == 0) { // only colorless left
                if (saPaidFor.getHostCard() != null && saPaidFor.getHostCard().hasSVar("ManaNeededToAvoidNegativeEffect")) {
                    String[] negEffects = saPaidFor.getHostCard().getSVar("ManaNeededToAvoidNegativeEffect").split(",");
                    for (String negColor : negEffects) {
                        byte col = ManaAtom.fromName(negColor);
                        colorCanUse |= col;
                    }
                }
            }

            // If the card has any ability that tracks mana spent, skip express Mana choice
            if (saPaidFor.tracksManaSpent()) {
                colorCanUse = ColorSet.WUBRG.getColor();
                guessAbilityWithRequiredColors = false;
            }

            boolean choice = true;
            if (guessAbilityWithRequiredColors) {
                // express Mana Choice
                if (colorNeeded == 0) {
                    choice = false;
                    //avoid unnecessary prompt by pretending we need White
                    //for the sake of "Add one mana of any color" effects
                    colorNeeded = MagicColor.WHITE;
                } else {
                    final HashMap<SpellAbilityView, SpellAbility> colorMatches = new HashMap<>();
                    for (SpellAbility sa : abilitiesMap.values()) {
                        if (sa.isManaAbilityFor(saPaidFor, colorNeeded)) {
                            colorMatches.put(sa.getView(), sa);
                        }
                    }

                    if (colorMatches.isEmpty()) {
                        // can only match colorless just grab the first and move on.
                        // This is wrong. Sometimes all abilities aren't created equal
                        choice = false;
                    }
                    else if (colorMatches.size() < abilitiesMap.size()) {
                        // leave behind only color matches
                        abilitiesMap = colorMatches;
                    }
                }
            }

            ArrayList<SpellAbilityView> choices = new ArrayList<>(abilitiesMap.keySet());
            if (abilitiesMap.size() > 1 && choice) {
                final SpellAbility remembered = getController().macros().rememberedManaAbility(new ArrayList<>(abilitiesMap.values()));
                chosen = remembered != null ? remembered : abilitiesMap.get(getController().getGui().one(Localizer.getInstance().getMessage("lblChooseManaAbility"),  choices));
            } else {
                chosen = abilitiesMap.get(choices.get(0));
            }
        } else {
            chosen = chosenAbility;
        }

        ColorSet colors = ColorSet.fromMask(0 == colorNeeded ? colorCanUse : colorNeeded);

        // Filter the colors for the express choice so that only actually producible colors can be chosen
        int producedColorMask = 0;
        for (final byte color : ManaAtom.MANATYPES) {
            if (chosen.canProduce(MagicColor.toShortString(color)) && colors.hasAnyColor(color)) {
                producedColorMask |= color;
            }
        }

        chosen.setManaExpressChoice(ColorSet.fromMask(producedColorMask));

        // System.out.println("Chosen sa=" + chosen + " of " + chosen.getHostCard() + " to pay mana");

        getController().macros().addRememberedAction(
                new SelectCardAction(card.getView(), PlayerAction.Prompt.OTHER, chosen.toUnsuppressedString()));
        locked = true;
        game.getAction().invoke(() -> {
            try {
                if (PlaySpellAbility.playSpellAbility(getController(), chosen.getActivatingPlayer(), chosen)) {
                    final List<AbilityManaPart> manaAbilities = chosen.getAllManaParts();
                    boolean restrictionsMet = true;

                    for (AbilityManaPart sa : manaAbilities) {
                        if (!sa.meetsManaRestrictions(saPaidFor)) {
                            restrictionsMet = false;
                            break;
                        }
                    }

                    if (restrictionsMet && !player.getController().isFullControl(FullControlFlag.NoPaymentFromManaAbility)) {
                        player.getManaPool().payManaFromAbility(saPaidFor, manaCost, chosen);
                    }
                    if (!restrictionsMet || chosen.getPayCosts().hasManaCost()) {
                        // force refresh in case too much mana got spent
                        invalidateAutoPayManaSources();
                    }
                }
            } finally {
                // Need to call this to unlock, and to set the buttons if a render was skipped while busy
                showMessage();
            }
        });

        return true;
    }

    @Override
    protected boolean isBusy() {
        return locked;
    }

    protected boolean isAlreadyPaid() {
        if (manaCost.isPaid()) {
            bPaid = true;
        }
        return bPaid;
    }

    protected boolean supportAutoPay() {
        return true;
    }

    protected void runAsAi(Runnable proc) {
        player.runWithController(proc, new PlayerControllerAi(game, player, player.getOriginalLobbyPlayer()));
    }

    @Override
    protected void onOk() {
        if (supportAutoPay() && !locked) { //prevent AI taking over from double-clicking Auto
            locked = true;
            //use AI utility to automatically pay mana cost if possible
            final Runnable proc = () -> ComputerUtilMana.payManaCost(manaCost, saPaidFor, player, effect);
            //must run in game thread as certain payment actions can only be automated there
            game.getAction().invoke(() -> {
                runAsAi(proc);
                onStateChanged();
            });
        }
    }

    protected void updateButtons() {
        if (supportAutoPay()) {
            getController().getGui().updateButtons(getOwner(), Localizer.getInstance().getMessage("lblAuto"), Localizer.getInstance().getMessage("lblCancel"), false, !mandatory, false);
        } else {
            getController().getGui().updateButtons(getOwner(), "", Localizer.getInstance().getMessage("lblCancel"), false, !mandatory, false);
        }
    }

    protected final void updateMessage() {
        locked = false;
        if (activateDelayedCard()) {
            return;
        }
        if (supportAutoPay()) {
            ensureAutoPayManaSources();
            if (autoPayManaSources != null) { //enabled Auto button if mana cost can be paid
                getController().getGui().updateButtons(getOwner(), Localizer.getInstance().getMessage("lblAuto"), Localizer.getInstance().getMessage("lblCancel"), true, !mandatory, true);
            }
        }
        // Just-tapped sources leave the highlights, and the AI's auto-tap plan is emphasized
        showSelection();
        showMessage(getMessage(), saPaidFor.getView());
    }

    @Override
    public void showMessage() {
        if (isFinished()) { return; }
        updateButtons();
        onStateChanged();
    }

    protected void onStateChanged() {
        if (isAlreadyPaid()) {
            done();
            stop();
        } else {
            FThreads.invokeInEdtNowOrLater(this::updateMessage);
        }
    }

    protected abstract void done();
    protected abstract String getMessage();

    private void invalidateAutoPayManaSources() {
        autoPayManaSourcesKnown = false;
        autoPayManaSources = null;
    }

    private void ensureAutoPayManaSources() {
        if (autoPayManaSourcesKnown) {
            return;
        }
        final ManaCostBeingPaid costCopy = new ManaCostBeingPaid(manaCost);
        Evaluator<CardCollection> proc = new Evaluator<>() {
            @Override
            public CardCollection evaluate() {
                return ComputerUtilMana.getManaSourcesToPayCost(costCopy, saPaidFor, player, effect);
            }
        };
        runAsAi(proc);
        autoPayManaSources = proc.getResult();
        autoPayManaSourcesKnown = true;
    }

    @Override
    protected List<CardView> getActionable() {
        return getController().getActionableCards(true, getAutoTapPreviewViews());
    }

    /** Cards the Auto button would tap, for emphasized highlighting; null when unavailable. */
    private Iterable<CardView> getAutoTapPreviewViews() {
        if (!supportAutoPay() || manaCost == null || manaCost.isPaid()
                || !autoPayManaSourcesKnown || autoPayManaSources == null) {
            return null;
        }
        final Set<CardView> views = new HashSet<>();
        for (Card c : autoPayManaSources) {
            views.add(c.getView());
        }
        return views;
    }

    @Override
    public String toString() {
        return TextUtil.concatNoSpace("PayManaBase ", manaCost.toString(), " left");
    }

    public boolean isPaid() { return bPaid; }

    public boolean isActivatingManaAbility() { return locked; }

    protected String messagePrefix;
    public void setMessagePrefix(String prompt) {
        // TODO Auto-generated method stub
        messagePrefix = prompt;
    }
}
