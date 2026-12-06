package forge.gamemodes.net;

import forge.deck.CardPool;
import forge.game.GameEntityView;
import forge.game.GameView;

import forge.game.card.CardView;
import forge.game.player.DelayedReveal;
import forge.game.player.PlayerView;
import forge.game.spellability.SpellAbilityView;
import forge.gamemodes.match.Answer;
import forge.game.spellability.StackItemView;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.DrawOfferMessage;
import forge.gamemodes.match.NextGameDecision;
import forge.gamemodes.match.Question;
import forge.gamemodes.match.Selection;
import forge.gamemodes.match.YieldUpdate;
import forge.gui.interfaces.IGuiGame;
import forge.gui.interfaces.IGuiGame.OrderResult;
import forge.interfaces.IGameController;
import forge.interfaces.IMacroSystem;
import forge.localinstance.skin.FSkinProp;
import forge.trackable.TrackableCollection;
import forge.util.FSerializableFunction;
import forge.util.IHasForgeLog;
import forge.util.ITriggerEvent;
import forge.util.ReflectionUtil;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * The methods that can be sent through this protocol.
 */
public enum ProtocolMethod implements IHasForgeLog {
    // Server -> Client
    setGameView         (Mode.SERVER, Void.TYPE, GameView.class, Long.TYPE),
    openView            (Mode.SERVER, Void.TYPE, TrackableCollection/*PlayerView*/.class),
    afterGameEnd        (Mode.SERVER, Void.TYPE),
    showCombat          (Mode.SERVER, Void.TYPE),
    showPromptMessage   (Mode.SERVER, Void.TYPE, PlayerView.class, String.class, CardView.class),
    updateDrawOffer     (Mode.SERVER, Void.TYPE, DrawOfferMessage.Status.class),
    updateButtons       (Mode.SERVER, Void.TYPE, PlayerView.class, String.class, String.class, Boolean.TYPE, Boolean.TYPE, Boolean.TYPE),
    flashIncorrectAction(Mode.SERVER, Void.TYPE),
    alertUser           (Mode.SERVER, Void.TYPE),
    enableOverlay       (Mode.SERVER, Void.TYPE),
    disableOverlay      (Mode.SERVER, Void.TYPE),
    finishGame          (Mode.SERVER, Void.TYPE),
    showManaPool        (Mode.SERVER, Void.TYPE, PlayerView.class),
    hideManaPool        (Mode.SERVER, Void.TYPE, PlayerView.class),
    setPanelSelection   (Mode.SERVER, Void.TYPE, CardView.class),
    getAbilityToPlay    (Mode.SERVER, SpellAbilityView.class, CardView.class, List/*SpellAbilityView*/.class, ITriggerEvent.class),
    assignCombatDamage  (Mode.SERVER, Map.class, CardView.class, List/*CardView*/.class, Integer.TYPE, GameEntityView.class, Boolean.TYPE, Boolean.TYPE),
    assignGenericAmount (Mode.SERVER, Map.class, CardView.class, Map.class, Integer.TYPE, Boolean.TYPE, String.class),
    message             (Mode.SERVER, Void.TYPE, String.class, String.class),
    showErrorDialog     (Mode.SERVER, Void.TYPE, String.class, String.class),
    showConfirmDialog   (Mode.SERVER, Boolean.TYPE, String.class, String.class, String.class, String.class, Boolean.TYPE),
    showOptionDialog    (Mode.SERVER, Integer.TYPE, String.class, String.class, FSkinProp.class, List/*String*/.class, Integer.TYPE),
    showInputDialog     (Mode.SERVER, String.class, String.class, String.class, FSkinProp.class, String.class, List/*String*/.class, Boolean.TYPE),
    confirm             (Mode.SERVER, Boolean.TYPE, CardView.class, String.class, Boolean.TYPE, List/*String*/.class),
    confirmWithCards    (Mode.SERVER, Boolean.TYPE, CardView.class, List/*CardView*/.class, String.class, Boolean.TYPE, List/*String*/.class),
    showAffectedCards   (Mode.SERVER, Void.TYPE, PlayerView.class, CardView.class, List/*CardView*/.class, String.class),
    hideAffectedCards   (Mode.SERVER, Void.TYPE),
    getChoices          (Mode.SERVER, List.class, String.class, Integer.TYPE, Integer.TYPE, List.class, List.class, FSerializableFunction.class),
    order               (Mode.SERVER, OrderResult.class, String.class, String.class, Integer.TYPE, Integer.TYPE, List.class, List.class, CardView.class, Boolean.TYPE, Boolean.TYPE),
    sideboard           (Mode.SERVER, List.class, CardPool.class, CardPool.class, String.class),
    chooseSingleEntityForEffect(Mode.SERVER, GameEntityView.class, String.class, List.class, DelayedReveal.class, Boolean.TYPE),
    chooseEntitiesForEffect(Mode.SERVER, List.class, String.class, List.class, Integer.TYPE, Integer.TYPE, DelayedReveal.class),
    manipulateCardList   (Mode.SERVER, List.class, String.class, Iterable.class, Iterable.class, ZoneType.class),
    setCard             (Mode.SERVER, Void.TYPE, CardView.class),
    setSelection        (Mode.SERVER, Void.TYPE, Selection.class),
    showRevealedCards   (Mode.SERVER, Void.TYPE, Iterable/*CardView*/.class),
    hideRevealedCards   (Mode.SERVER, Void.TYPE),
    setQuestion         (Mode.SERVER, Void.TYPE, PlayerView.class, Question.class),
    // TODO case "setPlayerAvatar":
    awaitNextInput      (Mode.SERVER, Void.TYPE),
    applyDelta          (Mode.SERVER, Void.TYPE, DeltaPacket.class),
    /** Server→client push of authoritative yield-state changes. */
    applyYieldUpdate    (Mode.SERVER, Void.TYPE, YieldUpdate.class),
    applyMacroState     (Mode.SERVER, Void.TYPE, IMacroSystem.State.class),

    // Client -> Server
    // Note: these should all return void, to avoid awkward situations in
    // which client and server wait for one another's response and block
    // the threads that're supposed to give that response
    useMana                   (Mode.CLIENT, Void.TYPE, Byte.TYPE),
    undoLastAction            (Mode.CLIENT, Void.TYPE),
    selectPlayer              (Mode.CLIENT, Void.TYPE, PlayerView.class, ITriggerEvent.class),
    selectCard                (Mode.CLIENT, Void.TYPE, CardView.class, List.class, ITriggerEvent.class),
    selectButtonOk            (Mode.CLIENT, Void.TYPE),
    selectButtonCancel        (Mode.CLIENT, Void.TYPE),
    selectAbility             (Mode.CLIENT, Void.TYPE, SpellAbilityView.class),
    answer                    (Mode.CLIENT, Void.TYPE, Answer.class),
    selectStackItem           (Mode.CLIENT, Void.TYPE, StackItemView.class),
    nextGameDecision          (Mode.CLIENT, Void.TYPE, NextGameDecision.class),
    getActivateDescription    (Mode.CLIENT, String.class, CardView.class),
    concede                   (Mode.CLIENT, Void.TYPE),
    drawOfferAction           (Mode.CLIENT, Void.TYPE, DrawOfferMessage.Action.class),
    alphaStrike               (Mode.CLIENT, Void.TYPE),
    reorderHand               (Mode.CLIENT, Void.TYPE, CardView.class, Integer.TYPE),
    requestResync             (Mode.CLIENT, Void.TYPE),
    sendYieldUpdate           (Mode.CLIENT, Void.TYPE, YieldUpdate.class),
    setRememberedActions      (Mode.MACRO, Void.TYPE),
    nextRememberedAction      (Mode.MACRO, Void.TYPE),
    repeatRememberedActions   (Mode.MACRO, Void.TYPE);

    private enum Mode {
        SERVER(IGuiGame.class),
        CLIENT(IGameController.class),
        /** A client's call on its controller's macro system. */
        MACRO(IMacroSystem.class);

        private final Class<?> toInvoke;
        Mode(final Class<?> toInvoke) {
            this.toInvoke = toInvoke;
        }
    }

    private final ProtocolMethod.Mode mode;
    private final Class<?> returnType;
    private final Class<?>[] args;

    ProtocolMethod(final ProtocolMethod.Mode mode) {
        this(mode, Void.TYPE);
    }
    ProtocolMethod(final ProtocolMethod.Mode mode, final Class<?> returnType) {
        this(mode, returnType, (Class<?>[]) null);
    }
    @SafeVarargs
    ProtocolMethod(final ProtocolMethod.Mode mode, final Class<?> returnType, final Class<?>... args) {
        this.mode = mode;
        this.returnType = returnType;
        this.args = args == null ? new Class<?>[] {} : args;
    }

    public Method getMethod() {
        try {
            final Class<?> toCall = mode.toInvoke;
            final Method candidate = toCall.getMethod(name(), args);
            // Don't check Client return values for now as some use void
            // and a default return value, to improve performance
            if (mode == Mode.SERVER && !candidate.getReturnType().equals(returnType)) {
                throw new NoSuchMethodException(String.format("Wrong return type for method %s", name()));
            }
            return candidate;
        } catch (final NoSuchMethodException | SecurityException e) {
            netLog.warn("Class contains no accessible method named {}", name());
            return getMethodNoArgs();
        }
    }

    private Method getMethodNoArgs() {
        try {
            return mode.toInvoke.getMethod(name(), (Class<?>[]) null);
        } catch (final NoSuchMethodException | SecurityException e) {
            netLog.warn("Class contains no accessible arg-less method named {}", name());
            return null;
        }
    }
    /** What a call received from a client is made on: the controller, or for a macro its macro system. */
    public Object receiver(final Object toInvoke) {
        return mode == Mode.MACRO ? ((IGameController) toInvoke).macros() : toInvoke;
    }

    public Class<?> getReturnType() {
        return returnType;
    }
    public Class<?>[] getArgTypes() {
        return args;
    }

    public void checkArgs(final Object[] args) {
        try {
            for (int iArg = 0; iArg < args.length; iArg++) {
                final Object arg = args[iArg];
                final Class<?> type = this.args[iArg];
                if (!ReflectionUtil.isInstance(arg, type)) {
                    //throw new InternalError(String.format("Protocol method %s: illegal argument (%d) of type %s, %s expected", name(), iArg, arg.getClass().getName(), type.getName()));
                    netLog.error("Protocol method {}: illegal argument ({}) of type {}, {} expected", name(), iArg, arg.getClass().getName(), type.getName());
                }
            }
        } catch (Exception e) {
            netLog.error(e, "Error checking args for protocol method {}", name());
        }
    }

    public void checkReturnValue(final Object value) {
        if (returnType.equals(Void.TYPE)) {
            // If void is expected, any return value is fine
            return;
        }
        // TODO only fine on disconnect
        if (value == null) {
            return;
        }
        if (!ReflectionUtil.isInstance(value, returnType)) {
            //throw new IllegalStateException(String.format("Protocol method %s: illegal return object type %s returned by client, expected %s", name(), value.getClass().getName(), getReturnType().getName()));
            netLog.error("Protocol method {}: illegal return type {}, expected {}", name(), value.getClass().getName(), getReturnType().getName());
        }
    }
}
