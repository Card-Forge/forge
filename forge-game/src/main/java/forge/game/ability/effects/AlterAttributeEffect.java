package forge.game.ability.effects;

import java.util.Map;

import forge.game.player.PlayerController;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameLogEntryType;
import forge.game.GameType;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.event.GameEventAddLog;
import forge.game.event.GameEventCardPlotted;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerHandler;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.TextUtil;

public class AlterAttributeEffect extends SpellAbilityEffect {
    public static final String[] OPTIONAL_PARAMS = {
        "Activate", "Defined", "OptionQuestion", "Optional", "RememberAltered",
    };
    public static final String[][] REQUIRED_PARAMS = {{"Attributes"}};

    @Override
    public void resolve(SpellAbility sa) {
        Player activator = sa.getActivatingPlayer();
        Game game = activator.getGame();
        boolean activate = Boolean.parseBoolean(sa.getParamOrDefault("Activate", "true"));
        String[] attributes = sa.getParam("Attributes").split(",");
        CardCollection defined = getDefinedCardsOrTargeted(sa);

        if (sa.hasParam("Optional")) {
            final String targets = Lang.joinHomogenous(defined);
            final String message = sa.hasParam("OptionQuestion")
                    ? TextUtil.fastReplace(sa.getParam("OptionQuestion"), "TARGETS", targets)
                    : getStackDescription(sa);

            final Card cardToShow = defined.size() == 1 ? defined.get(0) : null;
            if (!activator.getController().confirmAction(sa, null, message, cardToShow, PlayerController.affectedCardsParams(defined))) {
                return;
            }
        }

        for (Card c : defined) {
            final Card gameCard = game.getCardState(c, null);
            // gameCard is LKI in that case, the card is not in game anymore
            // or the timestamp did change
            // this should check Self too
            if (gameCard == null || !c.equalsWithGameTimestamp(gameCard) || gameCard.isPhasedOut()) {
                continue;
            }

            for (String attr : attributes) {
                boolean altered = false;

                switch (attr.trim()) {
                    case "Dives":
                    case "Diving":
                        altered = gameCard.setDiving(activate);
                        break;
                    case "Harnessed":
                        altered = gameCard.setHarnessed(activate);
                        break;
                    case "Plotted":
                        altered = gameCard.setPlotted(activate);
                        game.fireEvent(new GameEventCardPlotted(c, activator));
                        break;
                    case "Prepared":
                        Card eff = null;
                        if (activate) {
                            if (gameCard.isPrepared() || !gameCard.hasState(CardStateName.PreparedSpell)) {
                                continue;
                            }
                            Card prepared = CopyPermanentEffect.getProtoType(sa, gameCard, activator);
                            prepared.setState(CardStateName.PreparedSpell, true);
                            prepared.getOwner().getZone(ZoneType.Exile).add(prepared);
                            eff = createEffect(null, gameCard, activator, gameCard + "'s Prepared Spell", prepared.getImageKey(), game.getNextTimestamp());
                            eff.addRemembered(prepared);
                            eff.setRenderForUI(false);
                            String castTrig = "Mode$ SpellCast | TriggerZones$ Command | Static$ True | ValidSA$ Spell.IsRemembered";
                            String unprepare = "DB$ AlterAttribute | Defined$ EffectSource | Attributes$ Prepared | Activate$ False";
                            final Trigger parsedTrigger = TriggerHandler.parseTrigger(castTrig, eff, true);
                            eff.addTrigger(parsedTrigger);
                            final SpellAbility unprepareSA = AbilityFactory.getAbility(unprepare, eff);
                            parsedTrigger.setOverridingAbility(unprepareSA);
                            String mayPlay = "Mode$ Continuous | MayPlay$ True | MayPlayPlayer$ EffectSourceController | EffectZone$ Command | " +
                                    "AffectedDefined$ Remembered | AffectedZone$ Exile";
                            eff.addStaticAbility(mayPlay);
                            game.getAction().moveToCommand(eff, sa);
                            gameCard.addLeavesPlayCommand(() -> gameCard.setPrepared(null));
                        }
                        gameCard.setPrepared(eff);
                        break;
                    case "Solve":
                    case "Solved":
                        altered = gameCard.setSolved(activate);
                        if (altered) {
                            Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(gameCard);
                            runParams.put(AbilityKey.Player, sa.getActivatingPlayer());
                            game.getTriggerHandler().runTrigger(TriggerType.CaseSolved, runParams, false);
                        }
                        break;
                    case "Suspect":
                    case "Suspected":
                        altered = gameCard.setSuspected(activate);
                        break;
                    case "Saddle":
                    case "Saddled":
                        // currently clean up in Card manually
                        altered = gameCard.setSaddled(activate);
                        if (altered) {
                            CardCollection saddlers = sa.getPaidList("TappedCards", true);
                            gameCard.addSaddledByThisTurn(saddlers);
                            Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(gameCard);
                            runParams.put(AbilityKey.Crew, saddlers);
                            game.getTriggerHandler().runTrigger(TriggerType.BecomesSaddled, runParams, false);
                        }
                        break;
                    case "Commander":
                        //This implementation doesn't let a card make someone else's creature your commander. But that's an edge case among edge cases.
                        Player p = gameCard.getOwner();
                        if (gameCard.isCommander() == activate || p.getCommanders().contains(gameCard) == activate)
                            break; //Isn't changing status.
                        if (activate) {
                            if (!game.getRules().hasCommander()) {
                                System.out.println("Commander status applied in non-commander format. Applying Commander variant.");
                                game.getRules().addAppliedVariant(GameType.Commander);
                            }
                            p.addCommander(gameCard);
                            //Seems important enough to mention in the game log.
                            game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, String.format("%s is now %s's commander.", gameCard.getPaperCard().getDisplayName(), p)));
                        } else {
                            p.removeCommander(gameCard);
                            game.fireEvent(new GameEventAddLog(GameLogEntryType.STACK_RESOLVE, String.format("%s is no longer %s's commander.", gameCard.getPaperCard().getDisplayName(), p)));
                        }
                        altered = true;
                        break;

                        // Other attributes: renown, monstrous, suspected, etc

                    default:
                        break;
                }

                if (altered && sa.hasParam("RememberAltered")) {
                    sa.getHostCard().addRemembered(gameCard);
                }
            }
            gameCard.updateAbilityTextForView();
        }
    }
}
