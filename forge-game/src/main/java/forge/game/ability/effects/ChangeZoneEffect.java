package forge.game.ability.effects;

import java.util.Collections;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import forge.card.CardStateName;
import forge.game.*;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.event.GameEventAddLog;
import forge.game.event.GameEventCombatChanged;
import forge.game.keyword.Keyword;
import forge.game.player.*;
import forge.game.player.PlayerController.FullControlFlag;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.trigger.TriggerType;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.*;
import forge.util.collect.FCollectionView;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class ChangeZoneEffect extends SpellAbilityEffect {

    @Override
    public boolean movesCardToOrFromLibrary(final SpellAbility sa) {
        return zoneParamIsLibrary(sa, "Origin") || zoneParamIsLibrary(sa, "Destination");
    }

    @Override
    public void buildSpellAbility(SpellAbility sa) {
        super.buildSpellAbility(sa);
        AbilityFactory.adjustChangeZoneTarget(sa.getMapParams(), sa);
    }

    @Override
    protected String getStackDescription(SpellAbility sa) {
        if (sa.isHidden()) {
            return changeHiddenOriginStackDescription(sa);
        }
        return changeKnownOriginStackDescription(sa);
    }

    /**
     * <p>
     * changeHiddenOriginStackDescription.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a {@link java.lang.String} object.
     */
    private static String changeHiddenOriginStackDescription(final SpellAbility sa) {
        // TODO build Stack Description will need expansion as more cards are added

        final StringBuilder sb = new StringBuilder();
        final Card host = sa.getHostCard();

        final boolean optional = sa.hasParam("Optional");

        // Player whose cards will change zones
        List<Player> fetchers = null;
        if (sa.hasParam("DefinedPlayer")) {
            fetchers = AbilityUtils.getDefinedPlayers(host, sa.getParam("DefinedPlayer"), sa);
        }
        if (fetchers == null && sa.usesTargeting()) {
            fetchers = Lists.newArrayList(sa.getTargets().getTargetPlayers());
        }
        if (fetchers == null) {
            fetchers = Lists.newArrayList(host.getController());
        }

        final String fetcherNames = fetchers.isEmpty() ? "that player" : Lang.joinHomogenous(fetchers, GameEntity::getName);

        // Player who chooses the cards to move
        List<Player> choosers = Lists.newArrayList();
        if (sa.hasParam("Chooser")) {
            choosers = AbilityUtils.getDefinedPlayers(host, sa.getParam("Chooser"), sa);
        }
        if (choosers.isEmpty()) {
            // without a Chooser the player whose library is searched decides (see changeHiddenOriginResolve), not the activator
            choosers.addAll(fetchers);
        }

        final boolean oneChooser = choosers.size() == 1;
        final String chooserNames = Lang.joinHomogenous(choosers);

        String fetchPlayer = fetcherNames;
        if (chooserNames.equals(fetcherNames)) {
            fetchPlayer = "their";
        }

        String origin = "";
        if (sa.hasParam("Origin")) {
            origin = sa.getParam("Origin");
        }
        final String destination = sa.getParam("Destination");
        // "may search ... put it": a may takes the base form of the verbs after it
        final boolean thirdPerson = oneChooser && !optional;
        final String may = optional ? " may" : "";

        final int num = sa.hasParam("ChangeNum") ? AbilityUtils.calculateAmount(host, sa.getParam("ChangeNum"), sa) : 1;
        String type = "card";
        boolean defined = false;
        if (sa.hasParam("ChangeTypeDesc")) {
            type = sa.getParam("ChangeTypeDesc");
            if (type.contains("{")) {
                final StringBuilder typesb = new StringBuilder();
                SpellAbilityEffect.tokenizeString(sa, typesb, type);
                type = typesb.toString();
            }
        } else if (sa.usesTargeting() || sa.hasParam("Defined")) {
            List<Card> tgts = getDefinedCardsOrTargeted(sa, "Defined");
            type = Lang.joinHomogenous(tgts);
            defined = true;
        } else if (sa.hasParam("ChangeType") && !sa.getParam("ChangeType").equals("Card")) {
            type = Lang.getInstance().buildValidCardDesc(Arrays.asList(sa.getParam("ChangeType").split(",")), num != 1);
        }
        final String cardTag = type.contains("card") ? "" : " card";

        boolean tapped = sa.hasParam("Tapped");
        boolean attacking = sa.hasParam("Attacking");
        if (sa.isNinjutsu()) {
            tapped = true;
            attacking = true;
        }

        if (origin.equals("Library") && sa.hasParam("Defined")) {
            // for now, just handle the Exile from top of library case, but
            // this can be expanded...
            if (destination.equals("Exile")) {
                sb.append("Exile the top card of your library");
                if (sa.hasParam("ExileFaceDown")) {
                    sb.append(" face down");
                }
                sb.append(".");
            } else if (destination.equals("Ante")) {
                sb.append("Add the top card of your library to the ante.");
            }
        } else if (origin.equals("Library")) {
            final boolean originAlt = sa.hasParam("OriginAlternative");
            sb.append(chooserNames).append(optional ? " may search " : " search" + (thirdPerson ? "es " : " "));
            sb.append(fetchPlayer).append(fetchPlayer.equals(chooserNames) ? "'s " : " ").append("library");
            if (originAlt) {
                sb.append(sa.getParam("OriginAlternative").contains("Hand") ? ", hand, and/or graveyard for " :
                                " and/or graveyard for ");
            } else {
                sb.append(" for ");
            }
            if (num != 1) {
                sb.append(" up to ");
            }
            sb.append(Lang.nounWithNumeralExceptOne(num, type + cardTag)).append(", ");
            if (!sa.hasParam("NoReveal") && ZoneType.smartValueOf(destination) != null && ZoneType.smartValueOf(destination).isHidden()) {
                if (thirdPerson) {
                    sb.append(num > 1 ? "reveals them, " : "reveals it, ");
                } else {
                    sb.append(num > 1 ? "reveal them, " : "reveal it, ");
                }
            }

            if (destination.equals("Exile")) {
                if (num == 1) {
                    sb.append(thirdPerson ? "exiles it" : "exile it");
                } else {
                    sb.append(thirdPerson ? "exiles them" : "exile them");
                }
            } else {
                final String put = thirdPerson ? "puts " : "put ";
                sb.append(num == 1 ? put + "it " : put + "them ");

                if (destination.equals("Battlefield")) {
                    sb.append("onto the battlefield");
                    if (tapped) {
                        sb.append(" tapped").append(attacking ? " and" : "");
                    }
                    sb.append(attacking ? " attacking" : "");
                    if (sa.hasParam("GainControl")) {
                        sb.append(" under ").append(chooserNames).append("'s control");
                    }
                }
                if (destination.equals("Hand")) {
                    if (num == 1) {
                        sb.append("into their hand");
                    } else {
                        sb.append("into their owner's hand");
                    }
                }
                if (destination.equals("Graveyard")) {
                    if (num == 1) {
                        sb.append("into its owner's graveyard");
                    } else {
                        sb.append("into their owner's graveyard");
                    }
                }
            }
            sb.append(thirdPerson ? ", then shuffles" : ", then shuffle").append(originAlt ? " if they searched their library." : ".");
        } else if (origin.equals("Sideboard")) {
            sb.append(chooserNames);
            //currently Reveal is always True in ChangeZone
            if (sa.hasParam("Reveal")) {
                sb.append(" may reveal ").append(num).append(" ").append(type).append(" from outside the game and put ");
                if (num == 1) {
                    sb.append("it ");
                } else {
                    sb.append("them ");
                }
                sb.append("into their ").append(destination.toLowerCase()).append(".");
            } else {
                if (sa.hasParam("Mandatory")) {
                    sb.append(" put").append(!oneChooser ? " " : "s ");
                } else {
                    sb.append(" may put ");
                }
                sb.append(num).append(" ").append(type).append(" from outside the game into their ");
                sb.append(destination.toLowerCase()).append(".");
            }
        } else if (origin.equals("Hand")) {
            sb.append(chooserNames);
            if (!chooserNames.equals(fetcherNames)) {
                sb.append(optional ? " looks at " : thirdPerson ? " looks at " : " look at ").append(fetcherNames).append("'s hand and ");
                sb.append(optional ? "may " : "").append(destination.equals("Exile") ? (thirdPerson ? "exiles " : "exile ") : (thirdPerson ? "puts " : "put "));
                sb.append(num == 1 ? "one" : Lang.getNumeral(num)).append(" of those ");
                final String ofThose = type.replaceFirst("(?i)\\s*cards?$", "");
                sb.append(ofThose.isEmpty() ? "" : ofThose + " ").append(num == 1 ? "card" : "cards");
            } else {
                String verb = destination.equals("Exile") ? " exiles " : " puts ";
                if (!oneChooser) verb = verb.replace("s", "");
                if (optional) verb = " may " + verb.trim().replaceFirst("s$", "") + " ";
                sb.append(verb);
                if (defined) {
                    sb.append(type);
                } else if (StringUtils.containsIgnoreCase(type, "Card")) {
                    sb.append(Lang.nounWithNumeralExceptOne(num, type));
                } else {
                    sb.append(Lang.nounWithNumeralExceptOne(num, type + " card"));
                }
                sb.append(" from ").append(fetchPlayer).append(" hand");
            }

            if (destination.equals("Battlefield")) {
                sb.append(" onto the battlefield");
                if (tapped) {
                    sb.append(" tapped").append(attacking ? " and" : "");
                }
                sb.append(attacking ? " attacking" : "");
                if (sa.hasParam("GainControl")) {
                    sb.append(" under ").append(chooserNames).append("'s control");
                }
            }
            if (destination.equals("Library")) {
                final int libraryPos = sa.hasParam("LibraryPosition") ? AbilityUtils.calculateAmount(host, sa.getParam("LibraryPosition"), sa) : 0;

                if (libraryPos == 0) {
                    sb.append(" on top");
                }
                if (libraryPos == -1) {
                    sb.append(" on the bottom");
                }

                sb.append(" of ").append(fetchPlayer);
                if (!fetchPlayer.equals("their")) {
                    sb.append("'s");
                }
                sb.append(" library");
            }

            sb.append(".");
        } else if (origin.equals("Battlefield")) {
            // for the non-targeted SAs when you choose what is returned on resolution
            String what = type;
            if (!defined && sa.hasParam("ChangeType") && !sa.hasParam("ChangeTypeDesc") && !sa.getParam("ChangeType").equals("Card")) {
                what = Lang.getInstance().buildValidDesc(Arrays.asList(sa.getParam("ChangeType").split(",")), num != 1);
            } else if (type.equals("card")) {
                what = "permanent";
            }
            final boolean exile = destination.equals("Exile");
            final String verb = exile ? "exile" : "return";
            sb.append(chooserNames).append(optional ? " may " + verb + " " : thirdPerson ? " " + verb + "s " : " " + verb + " ");
            sb.append(defined ? what : Lang.nounWithNumeralExceptOne(num, what));
            if (!exile) {
                sb.append(destination.equals("Hand") ? " to their hand" : " to the " + destination.toLowerCase());
            }
            sb.append(".");
        } else if (origin.equals("Graveyard")) {
            // for non-targeted SAs when you choose what is moved on resolution
            // this will need expansion as more cards use it
            final boolean changeNumDesc = sa.hasParam("ChangeNumDesc");
            final boolean mandatory = sa.hasParam("Mandatory");
            String changed;
            if (changeNumDesc) {
                changed = sa.getParam("ChangeNumDesc") + " " + type + cardTag;
            } else if (!mandatory) {
                changed = Lang.nounWithNumeral(num, type + cardTag);
            } else {
                changed = Lang.nounWithNumeralExceptOne(num, type + cardTag);
            }
            final boolean toField = destination.equals("Battlefield");
            final boolean toHand = destination.equals("Hand");
            String verb = destination.equals("Exile") ? " exiles " : " returns ";
            if (!oneChooser) verb = verb.replace("s", "");
            if (optional) verb = " may " + verb.trim().replaceFirst("s$", "") + " ";
            sb.append(chooserNames).append(verb).append(mandatory || changeNumDesc ? "" : "up to ");
            sb.append(changed);
            // so far, it seems non-targeted only lets you return from your own graveyard
            sb.append(" from their graveyard").append(choosers.size() > 1 ? "s" : "");
            if (!destination.equals("Exile")) {
                sb.append(toField ? " to the " : toHand ? " to their " : " into their ");
                sb.append(destination.toLowerCase());
            }
            if (sa.hasParam("WithCountersType")) {
                final CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                if (cType != null) {
                    sb.append(" with an additional ").append(cType.getName()).append(" counter on it");
                } else {
                    sb.append(" [ChangeZoneEffect WithCountersType error]");
                }
            }
            sb.append(".");
        } else if (origin.equals("Exile")) {
            // for non-targeted, moved cards are chosen on resolution – will need expansion as more cards use it
            sb.append(chooserNames).append(optional ? " may put " : thirdPerson ? " puts " : " put ")
                    .append(Lang.nounWithNumeralExceptOne(num, type + cardTag));
            sb.append(" into their ").append(destination.toLowerCase()).append(".");
        } else if (!origin.isEmpty() && destination != null) {
            // several origins ("Hand,Graveyard") or one without a wording of its own ("Command")
            final List<String> from = Lists.newArrayList();
            for (final String o : origin.split(",")) {
                from.add("Command".equals(o) ? "the command zone" : "their " + o.toLowerCase());
            }
            sb.append(chooserNames).append(optional ? " may put " : thirdPerson ? " puts " : " put ")
                    .append(defined ? type : Lang.nounWithNumeralExceptOne(num, type + cardTag))
                    .append(" from ").append(Lang.joinHomogenous(from, null, "or"))
                    .append("Battlefield".equals(destination) ? " onto the battlefield" : " into their " + destination.toLowerCase())
                    .append(".");
        }

        return sb.toString();
    }

    /**
     * <p>
     * changeKnownOriginStackDescription.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a {@link java.lang.String} object.
     */
    private static String changeKnownOriginStackDescription(final SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();
        final Card host = sa.getHostCard();
        final ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));
        ZoneType origin = null;
        if (sa.hasParam("Origin")) {
            origin = ZoneType.listValueOf(sa.getParam("Origin")).get(0);
        }

        final StringBuilder sbTargets = new StringBuilder();
        Iterable<Card> tgts;
        if (sa.usesTargeting()) {
            tgts = getCardsfromTargets(sa);
        } else { // otherwise add self to list and go from there
            tgts = sa.knownDetermineDefined(sa.getParam("Defined"));
        }

        if (!sa.hasParam("DefinedDesc") && sa.usesTargeting() && Iterables.isEmpty(tgts)) {
            return ""; // no target chosen (a kicker-only or "up to" part): nothing to say about it yet
        }
        sbTargets.append(" ").append(sa.getParamOrDefault("DefinedDesc", Lang.joinHomogenous(tgts)));

        final String targetname = sbTargets.toString();

        final String pronoun = Iterables.size(tgts) > 1 ? " their " : " its ";

        final String fromGraveyard = " from the graveyard";

        if (destination.equals(ZoneType.Battlefield)) {
            final boolean attacking = sa.hasParam("Attacking");
            if (ZoneType.Graveyard.equals(origin)) {
                sb.append("Return").append(targetname).append(fromGraveyard).append(" to the battlefield");
            } else {
                sb.append("Put").append(targetname).append(" onto the battlefield");
            }
            if (sa.hasParam("Tapped")) {
                sb.append(" tapped").append(attacking ? " and" : "");
            }
            sb.append(attacking ? " attacking" : "");
            if (sa.hasParam("GainControl")) {
                sb.append(" under your control");
            }
            sb.append(".");
        }

        if (destination.equals(ZoneType.Hand)) {
            if (ZoneType.Graveyard.equals(origin)) {
                sb.append("Return").append(targetname).append(fromGraveyard).append(" to");
            } else if (ZoneType.Battlefield.equals(origin)) {
                sb.append("Return").append(targetname).append(" to");
            } else {
                sb.append("Put").append(targetname).append(" in");
            }
            sb.append(pronoun).append("owner's hand.");
        }

        if (destination.equals(ZoneType.Library)) {
            if (sa.hasParam("Shuffle")) { // for things like Gaea's Blessing
                sb.append("Shuffle").append(targetname);

                sb.append(" into").append(pronoun).append("owner's library.");
            } else {
                sb.append("Put").append(targetname);
                if (ZoneType.Graveyard.equals(origin)) {
                    sb.append(fromGraveyard);
                }

                // this needs to be zero indexed. Top = 0, Third = 2, -1 = Bottom
                final int libraryPosition = sa.hasParam("LibraryPosition") ? AbilityUtils.calculateAmount(host, sa.getParam("LibraryPosition"), sa) : 0;

                if (libraryPosition == -1) {
                    sb.append(" on the bottom of").append(pronoun).append("owner's library.");
                } else if (libraryPosition == 0) {
                    sb.append(" on top of").append(pronoun).append("owner's library.");
                } else {
                    sb.append(" ").append(libraryPosition + 1).append(" from the top of");
                    sb.append(pronoun).append("owner's library.");
                }
            }
        }

        if (destination.equals(ZoneType.Exile)) {
            sb.append("Exile").append(targetname);
            if (ZoneType.Graveyard.equals(origin)) {
                sb.append(fromGraveyard);
            }
            sb.append(".");
        }

        if (destination.equals(ZoneType.Ante)) {
            sb.append("Ante").append(targetname);
            sb.append(".");
        }

        if (destination.equals(ZoneType.Graveyard)) {
            sb.append("Put").append(targetname);
            if (origin != null) {
                sb.append(" from ").append(origin);
            }
            sb.append(" into").append(pronoun).append("owner's graveyard.");
        }

        return sb.toString();
    }

    /**
     * <p>
     * changeZoneResolve.
     * </p>
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     */

    @Override
    public void resolve(SpellAbility sa) {
        if (!checkValidDuration(sa.getParam("Duration"), sa)) {
            return;
        }

        if (sa.isHidden() && !sa.isNinjutsu()) {
            changeHiddenOriginResolve(sa);
        } else {
            //else if (isKnown(origin) || sa.containsKey("Ninjutsu")) {
            // Why is this an elseif and not just an else?
            changeKnownOriginResolve(sa);
        }
    }

    /**
     * <p>
     * changeKnownOriginResolve.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     */
    private void changeKnownOriginResolve(final SpellAbility sa) {
        CardCollectionView tgtCards = getTargetCards(sa);
        final Player activator = sa.getActivatingPlayer();
        final Card hostCard = sa.getHostCard();
        final Game game = activator.getGame();
        final CardCollection commandCards = new CardCollection();

        ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));
        final List<ZoneType> origin = Lists.newArrayList();
        if (sa.hasParam("Origin")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
        }

        int libPos = sa.hasParam("LibraryPosition") ? AbilityUtils.calculateAmount(hostCard, sa.getParam("LibraryPosition"), sa) : 0;
        if (sa.hasParam("DestinationAlternative")) {
            Pair<ZoneType, Integer> pair = handleAltDest(sa, hostCard, destination, libPos, activator, tgtCards);
            destination = pair.getKey();
            libPos = pair.getValue();
        }

        final GameEntityCounterTable counterTable = new GameEntityCounterTable();
        final CardZoneTable triggerList = CardZoneTable.getSimultaneousInstance(sa);
        final CardCollectionView lastStateBattlefield = triggerList.getLastStateBattlefield();

        // changing zones for spells on the stack
        for (final SpellAbility tgtSA : getTargetSpells(sa)) {
            if (!tgtSA.isSpell()) { // Catch any abilities or triggers that slip through somehow
                continue;
            }

            final SpellAbilityStackInstance si = game.getStack().getInstanceMatchingSpellAbilityID(tgtSA);
            if (si == null) {
                continue;
            }

            removeFromStack(tgtSA, sa, si, destination, libPos, game, triggerList, counterTable);
        } // End of change from stack

        final String remember = sa.getParam("RememberChanged");
        final String forget = sa.getParam("ForgetChanged");
        final String imprint = sa.getParam("Imprint");

        if (sa.hasParam("Unimprint")) {
            hostCard.clearImprintedCards();
        }

        if (sa.hasParam("ForgetOtherRemembered")) {
            hostCard.clearRemembered();
        }

        final boolean optional = sa.hasParam("Optional");
        final boolean shuffle = sa.hasParam("Shuffle") && "True".equals(sa.getParam("Shuffle"));
        boolean combatChanged = false;

        if (sa.hasParam("ShuffleNonMandatory") &&
                !activator.getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblDoyouWantShuffleTheLibrary"), null)) {
            return;
        }

        Player chooser = activator;
        if (sa.hasParam("Chooser")) {
            chooser = AbilityUtils.getDefinedPlayers(hostCard, sa.getParam("Chooser"), sa).get(0);
        }

        // CR 401.4
        if (((destination.isDeck() && tgtCards.size() > 1) || chooser.getController().isFullControl(FullControlFlag.LayerTimestampOrder)) && !shuffle) {
            if (sa.hasParam("RandomOrder")) {
                final CardCollection random = new CardCollection(tgtCards);
                CardLists.shuffle(random);
                tgtCards = random;
            } else if (sa.hasParam("Chooser")) {
                tgtCards = chooser.getController().orderMoveToZoneList(tgtCards, destination, sa);
            } else {
                tgtCards = GameActionUtil.orderCardsByTheirOwners(game, tgtCards, destination, sa);
            }
        }

        if (destination.equals(ZoneType.Battlefield)) {
            combineReturningAugments(sa, tgtCards);
        }

        for (final Card tgtC : tgtCards) {
            if (sa.hasSVar("StaticEffectUntilCardID") && sa.getSVarInt("StaticEffectUntilCardID") == tgtC.getId()) {
                sa.removeSVar("StaticEffectTimestamp");
            }

            final Card gameCard = game.getCardState(tgtC, null);
            // gameCard is LKI in that case, the card is not in game anymore
            // or the timestamp did change
            // this should check Self too
            if (gameCard == null || !tgtC.equalsWithGameTimestamp(gameCard) || gameCard.isPhasedOut()) {
                continue;
            }

            final Card lkiCopy = sa.hasParam("RememberLKI") ? CardCopyService.getLKICopy(gameCard) : null;

            final String prompt = TextUtil.concatWithSpace(Localizer.getInstance().getMessage("lblDoYouWantMoveTargetFromOriToDest", gameCard.getTranslatedName(), Lang.joinHomogenous(origin, ZoneType::getTranslatedName), destination.getTranslatedName()));
            if (optional && !chooser.getController().confirmAction(sa, null, prompt, gameCard,
                    PlayerController.affectedCardsParams(Collections.singletonList(gameCard)))) {
                continue;
            }

            final Zone originZone = game.getZoneOf(gameCard);

            // if Target isn't in the expected Zone, continue
            if (originZone == null || (!origin.isEmpty() && !origin.contains(originZone.getZoneType()))) {
                continue;
            }

            if (originZone.is(ZoneType.Stack)) {
                game.getStack().remove(gameCard);
            }

            Card movedCard;
            Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
            AbilityKey.addCardZoneTableParams(moveParams, triggerList);

            if (destination.equals(ZoneType.Battlefield)) {
                moveParams.put(AbilityKey.SimultaneousETB, tgtCards);
                if (sa.isReplacementAbility()) {
                    ReplacementEffect re = sa.getReplacementEffect();
                    moveParams.put(AbilityKey.ReplacementEffect, re);
                    if (ReplacementType.Moved.equals(re.getMode()) && sa.getReplacingObject(AbilityKey.CardLKI) != null) {
                        moveParams.put(AbilityKey.CardLKI, sa.getReplacingObject(AbilityKey.CardLKI));
                    }
                }

                if (sa.hasParam("Tapped") || sa.isNinjutsu()) {
                    gameCard.setTapped(true);
                }
                if (sa.hasParam("Transformed")) {
                    if (gameCard.isTransformable()) {
                        // need LKI before Animate does apply
                        if (!moveParams.containsKey(AbilityKey.CardLKI)) {
                            moveParams.put(AbilityKey.CardLKI, CardCopyService.getLKICopy(gameCard));
                        }
                        gameCard.changeCardState("Transform", null, sa);
                    } else {
                        // If it can't Transform, don't change zones.
                        continue;
                    }
                }
                if (sa.hasParam("WithCountersType")) {
                    int cAmount = AbilityUtils.calculateAmount(hostCard, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                    GameEntityCounterTable table = new GameEntityCounterTable();
                    moveParams.put(AbilityKey.CounterTable, table);
                    for (String type : sa.getParam("WithCountersType").split(",")) {
                        CounterType cType = CounterType.getType(type);
                        table.put(activator, gameCard, cType, cAmount);
                    }
                } else if (sa.hasParam("WithNotedCounters")) {
                    CountersNoteEffect.loadCounters(gameCard, hostCard, chooser, sa, moveParams);
                }
                if (sa.hasParam("GainControl")) {
                    final String g = sa.getParam("GainControl");
                    Player newController = g.equals("True") ? activator :
                        AbilityUtils.getDefinedPlayers(hostCard, g, sa).get(0);
                    if (newController != null) {
                        if (newController != gameCard.getController()) {
                            gameCard.runChangeControllerCommands();
                        }
                        gameCard.setController(newController, game.getNextTimestamp());
                    }
                }
                if (sa.hasParam("AttachedTo")) {
                    CardCollection list = AbilityUtils.getDefinedCards(hostCard, sa.getParam("AttachedTo"), sa);
                    if (list.isEmpty()) {
                        list = CardLists.getValidCards(lastStateBattlefield, sa.getParam("AttachedTo"), hostCard.getController(), hostCard, sa);
                    }

                    // only valid choices are when they could be attached
                    // TODO for multiple Auras entering attached this way, need to use LKI info
                    if (!list.isEmpty()) {
                        list = CardLists.filter(list, CardPredicates.canBeAttached(gameCard, sa));
                    }
                    if (!list.isEmpty()) {
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Attach", gameCard);
                        Card attachedTo = activator.getController().chooseSingleEntityForEffect(list, sa, Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", gameCard.toString()), params);

                        // TODO can't attach later or moveToPlay would attach indirectly
                        // bypass canBeAttached to skip Protection checks when trying to attach multiple auras that would grant protection
                        gameCard.attachToEntity(game.getCardState(attachedTo), sa, true);
                    } else if (gameCard.isAura()) { // When it should enter the battlefield attached to an illegal permanent it fails
                        continue;
                    }
                }

                if (sa.hasParam("AttachedToPlayer")) {
                    FCollectionView<Player> list = AbilityUtils.getDefinedPlayers(hostCard, sa.getParam("AttachedToPlayer"), sa);
                    if (!list.isEmpty()) {
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Attach", gameCard);
                        Player attachedTo = activator.getController().chooseSingleEntityForEffect(list, sa, Localizer.getInstance().getMessage("lblSelectAPlayerAttachSourceTo", gameCard.toString()), params);
                        gameCard.attachToEntity(attachedTo, sa);
                    }
                    else { // When it should enter the battlefield attached to an illegal player it fails
                        continue;
                    }
                }

                if (sa.hasParam("CombinedWith")) {
                    CardCollection list = AbilityUtils.getDefinedCards(hostCard, sa.getParam("CombinedWith"), sa);
                    if (list.isEmpty()) {
                        list = CardLists.getValidCards(lastStateBattlefield, sa.getParam("CombinedWith"), hostCard.getController(), hostCard, sa);
                    }

                    if (!list.isEmpty()) {
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Attach", gameCard);
                        Card hostCreature = activator.getController().chooseSingleEntityForEffect(list, sa, Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", gameCard.toString()), params);
                        if (hostCreature != null) {
                            AugmentEffect.augment(sa, hostCreature, gameCard);
                        }
                    }
                    //no need for the rest
                    continue;
                }

                // need to be facedown before it hits the battlefield in case of Replacement Effects or Trigger
                if (sa.hasParam("FaceDown")) {
                    gameCard.turnFaceDown(true);
                    CardFactoryUtil.setFaceDownState(gameCard, sa);
                }

                movedCard = game.getAction().moveTo(gameCard.getController().getZone(destination), gameCard, sa, moveParams);
                // below stuff only if it changed zones
                if (movedCard.getZone().equals(originZone)) {
                    continue;
                }
                if (sa.isKeyword(Keyword.UNEARTH) && movedCard.isInPlay()) {
                    movedCard.setUnearthed(true);

                    final Card eff = createEffect(sa, sa.getActivatingPlayer(), "Unearth Effect", hostCard.getImageKey());
                    eff.setRenderForUI(false);
                    eff.addRemembered(movedCard);

                    // It gains haste.
                    String s = "Mode$ Continuous | Affected$ Card.IsRemembered | EffectZone$ Command | AddKeyword$ Haste";
                    eff.addStaticAbility(s);

                    // If it would leave the battlefield, exile it instead of putting it anywhere else.
                    addLeaveBattlefieldReplacement(eff, "Exile");
                    movedCard.addLeavesPlayCommand(() -> game.getAction().exileEffect(eff));

                    game.getAction().moveToCommand(eff, sa);

                    // Exile it at the beginning of the next end step.
                    registerDelayedTrigger(sa, "Exile", Lists.newArrayList(movedCard));
                }
                if (sa.hasParam("LeaveBattlefield")) {
                    addLeaveBattlefieldReplacement(movedCard, sa, sa.getParam("LeaveBattlefield"));
                }
                if (addToCombat(movedCard, sa, "Attacking", "Blocking")) {
                    combatChanged = true;
                }
                if (sa.isNinjutsu()) {
                    // Ninjutsu need to get the Defender of the Returned Creature
                    final Card returned = sa.getPaidList("Returned", true).getFirst();
                    final GameEntity defender = game.getCombat().getDefenderByAttacker(returned);
                    game.getCombat().addAttacker(movedCard, defender);
                    game.getCombat().getBandOfAttacker(movedCard).setBlocked(false);
                    combatChanged = true;
                }

                if (sa.hasParam("AttachAfter") && movedCard.isAttachment()) {
                    CardCollection list = AbilityUtils.getDefinedCards(hostCard, sa.getParam("AttachAfter"), sa);
                    if (list.isEmpty()) {
                        list = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), sa.getParam("AttachAfter"), hostCard.getController(), hostCard, sa);
                    }
                    if (!list.isEmpty()) {
                        String title = Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", gameCard.getTranslatedName());
                        Map<String, Object> params = Maps.newHashMap();
                        params.put("Attach", gameCard);
                        Card attachedTo = chooser.getController().chooseSingleEntityForEffect(list, sa, title, params);
                        movedCard.attachToEntity(attachedTo, sa);
                    }
                }
            } else {
                // might set before card is moved only for nontoken
                if (destination.equals(ZoneType.Exile)) {
                    if (!gameCard.canExiledBy(sa, true)) {
                        continue;
                    }
                    handleExiledWith(gameCard, sa);
                }

                movedCard = game.getAction().moveTo(destination, gameCard, libPos, sa, moveParams);

                if (destination.equals(ZoneType.Exile) && lastStateBattlefield.contains(gameCard) && hostCard.equals(gameCard)) {
                    // support Parallax Wave returning itself
                    handleExiledWith(movedCard, sa, lastStateBattlefield.get(gameCard));
                }

                if (ZoneType.Hand.equals(destination) && ZoneType.Command.equals(originZone.getZoneType())) {
                    StringBuilder sb = new StringBuilder();
                    sb.append(movedCard.getDisplayName()).append(" has moved from Command Zone to ").append(activator).append("'s hand.");
                    game.fireEvent(new GameEventAddLog(GameLogEntryType.ZONE_CHANGE, sb.toString()));
                    commandCards.add(movedCard); //add to list to reveal the commandzone cards
                }

                if (sa.hasParam("WithCountersType")) {
                    CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                    int cAmount = AbilityUtils.calculateAmount(hostCard, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                    movedCard.addCounter(cType, cAmount, activator, counterTable);
                }

                if (sa.hasParam("ExileFaceDown") || sa.hasParam("FaceDown")) {
                    movedCard.turnFaceDown(true);
                }
                if (sa.hasParam("Foretold")) {
                    movedCard.setForetold(true);
                    if (sa.hasParam("ForetoldCost")) {
                        movedCard.setForetoldCostByEffect(true);
                    }
                }
                // look at the exiled card
                if (sa.hasParam("WithMayLook") || sa.hasParam("Foretold")) {
                    movedCard.addMayLookFaceDownExile(activator);
                }

                if (sa.isTrigger() && sa.getTrigger().isKeyword(Keyword.WARP)) {
                    Card eff = createEffect(sa, sa.getHostCard().getOwner(), "Warped " + sa.getHostCard(), sa.getHostCard().getImageKey());
                    StringBuilder sbPlay = new StringBuilder();
                    sbPlay.append("Mode$ Continuous | MayPlay$ True | EffectZone$ Command | Affected$ Card.IsRemembered+nonLand+!ThisTurnEntered");
                    sbPlay.append(" | AffectedZone$ Exile | Description$ You may cast the card.");
                    eff.addStaticAbility(sbPlay.toString());
                    eff.addRemembered(movedCard);
                    addForgetOnMovedTrigger(eff, "Exile");
                    addForgetOnCastTrigger(eff, "Card.IsRemembered");
                    game.getAction().moveToCommand(eff, sa);
                }

                // CR 400.7k
                if (sa.hasParam("TrackDiscarded")) {
                    movedCard.setDiscarded(true);
                }
            }
            if (lkiCopy != null && movedCard.getZone().is(destination)) {
                hostCard.addRemembered(lkiCopy);
            }

            if (!movedCard.getZone().equals(originZone)) {
                Card meld = null;
                if (gameCard.getMeldedWith() != null) {
                    meld = game.getCardState(gameCard.getMeldedWith(), null);
                    if (sa.hasParam("WithCountersType")) {
                        CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                        int cAmount = AbilityUtils.calculateAmount(hostCard, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                        meld.addCounter(cType, cAmount, activator, counterTable);
                    }
                }
                if (gameCard.hasMergedCard()) {
                    for (final Card c : gameCard.getMergedCards()) {
                        if (c == gameCard) continue;
                        if (sa.hasParam("WithCountersType")) {
                            CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                            int cAmount = AbilityUtils.calculateAmount(hostCard, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                            c.addCounter(cType, cAmount, activator, counterTable);
                        }
                    }
                }

                if (remember != null) {
                    hostCard.addRemembered(movedCard);
                    // addRememberedFromCardState ?
                    if (meld != null) {
                        hostCard.addRemembered(meld);
                    }
                    if (gameCard.hasMergedCard()) {
                        for (final Card c : gameCard.getMergedCards()) {
                            if (c == gameCard) continue;
                            hostCard.addRemembered(c);
                        }
                    }
                    if (gameCard.getAugmentedWith() != null) {
                        hostCard.addRemembered(gameCard.getAugmentedWith());
                    }
                }
                if (forget != null) {
                    hostCard.removeRemembered(movedCard);
                }
                if (imprint != null) {
                    hostCard.addImprintedCard(movedCard);
                    if (gameCard.hasMergedCard()) {
                        for (final Card c : gameCard.getMergedCards()) {
                            if (c == gameCard) continue;
                            hostCard.addImprintedCard(c);
                        }
                        if (gameCard.getAugmentedWith() != null) {
                            hostCard.addImprintedCard(gameCard.getAugmentedWith());
                        }
                        // For Duplicant
                        if (sa.hasParam("ImprintLast")) {
                            Card lastCard = null;
                            for (final Card c : movedCard.getOwner().getCardsIn(destination)) {
                                if (hostCard.hasImprintedCard(c)) {
                                    hostCard.removeImprintedCard(c);
                                    lastCard = c;
                                }
                            }
                            hostCard.addImprintedCard(lastCard);
                        }
                    }
                }
            }
        }

        if (combatChanged) {
            game.updateCombatForView();
            game.fireEvent(new GameEventCombatChanged());
        }

        //reveal command cards that changes zone from command zone to player's hand
        if (!commandCards.isEmpty()) {
            game.getAction().reveal(commandCards, activator, true, "Revealed cards in ");
        }

        triggerList.triggerChangesZoneAll(game, sa);
        counterTable.replaceCounterEffect(game, sa);

        if (sa.hasParam("AtEOT") && !triggerList.isEmpty()) {
            registerDelayedTrigger(sa, sa.getParam("AtEOT"), triggerList.allCards());
        }

        changeZoneUntilCommand(triggerList, sa);

        // might set after card is moved again if something has changed
        if (destination.equals(ZoneType.Exile)) {
            handleExiledWith(triggerList.allCards(), sa);
        }

        // for things like Gaea's Blessing
        if (destination.equals(ZoneType.Library) && shuffle) {
            PlayerCollection pl = new PlayerCollection();
            // use defined controller. it does need to work even without Targets.
            if (sa.hasParam("TargetsWithDefinedController")) {
                pl.addAll(AbilityUtils.getDefinedPlayers(hostCard, sa.getParam("TargetsWithDefinedController"), sa));
            } else {
                for (final Card tgtC : tgtCards) {
                    // FCollection already does use set.
                    pl.add(tgtC.getOwner());
                }
                if (pl.isEmpty() && !sa.usesTargeting()) {
                    pl.add(activator);
                }
            }
            for (final Player p : pl) {
                p.shuffle(sa);
            }
        }
    }

    /**
     * <p>
     * changeHiddenOriginResolve.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     */
    private void changeHiddenOriginResolve(final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        final boolean chooseFromDef = sa.hasParam("ChooseFromDefined");
        final boolean defined = sa.hasParam("Defined") || chooseFromDef;
        final String changeType = sa.getParamOrDefault("ChangeType", "");
        boolean mandatory = sa.hasParam("Mandatory");
        Map<Player, HiddenOriginChoices> hiddenChoices = Maps.newLinkedHashMap();

        List<Player> fetchers = AbilityUtils.getDefinedPlayers(source, sa.getParam("DefinedPlayer"), sa);
        sortAPNAP(sa, fetchers);
        Player chooser = null;
        if (sa.hasParam("Chooser")) {
            final FCollectionView<Player> choosers = AbilityUtils.getDefinedPlayers(source, sa.getParam("Chooser"), sa);
            if (!choosers.isEmpty()) {
                chooser = sa.getActivatingPlayer().getController().chooseSingleEntityForEffect(choosers, null, sa, Localizer.getInstance().getMessage("lblChooser") + ":", false, null, null);
            }
        }

        for (Player player : fetchers) {
            Player decider = chooser;
            if (decider == null) {
                decider = player;
            }

            if (sa.usesTargeting() && !sa.hasParam("DefinedPlayer")) {
                player = sa.getTargets().getFirstTargetedPlayer();
            }

            if (!player.isInGame()) {
                continue;
            }

            List<ZoneType> origin = Lists.newArrayList();
            if (sa.hasParam("Origin")) {
                origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
            }
            ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));

            if (sa.hasParam("OriginAlternative")) {
                // Currently only used for Mishra, but may be used by other things
                // Improve how this message reacts for other cards
                final List<ZoneType> alt = ZoneType.listValueOf(sa.getParam("OriginAlternative"));
                CardCollectionView altFetchList = AbilityUtils.filterListByType(player.getCardsIn(alt), sa.getParam("ChangeType"), sa);

                final StringBuilder sb = new StringBuilder();
                sb.append(Localizer.getInstance().getMessage("lblSearchLibrary")).append(" ");
                sb.append(altFetchList.size()).append(" ").append(Localizer.getInstance().getMessage("lblCardMatchSearchingTypeInAlternateZones"));

                if (!decider.getController().confirmAction(sa, PlayerActionConfirmMode.ChangeZoneFromAltSource, sb.toString(), null)) {
                    origin.clear();
                }
                while (!alt.isEmpty() && origin.size() + alt.size() != 1) {
                    ZoneType z = alt.get(0);
                    String prompt = Localizer.getInstance().getMessage("lblSearchPlayerZoneConfirm", "{player's}", z.getTranslatedName().toLowerCase());
                    prompt = MessageUtil.formatMessage(prompt , decider, player);
                    if (decider.getController().confirmAction(sa, PlayerActionConfirmMode.ChangeZoneFromAltSource, prompt, null)) {
                        origin.add(z);
                    }
                    alt.remove(0);
                }
                if (origin.isEmpty()) {
                    origin = alt;
                }
                for (ZoneType z : origin) {
                    // all cards that use this currently only search 1 card, no extra logic needed
                    if (z.isKnown() && altFetchList.anyMatch(CardPredicates.inZone(z))) {
                        mandatory = true;
                    }
                }
            }

            if (sa.hasParam("Optional")) {
                String prompt;
                if (sa.hasParam("OptionalPrompt")) {
                    prompt = sa.getParam("OptionalPrompt");
                } else if (defined) {
                    prompt = Localizer.getInstance().getMessage("lblPutThatCardFromPlayerOriginToDestination", "{player's}", Lang.joinHomogenous(origin, ZoneType::getTranslatedName).toLowerCase(), destination.getTranslatedName().toLowerCase());
                } else {
                    prompt = Localizer.getInstance().getMessage("lblSearchPlayerZoneConfirm", "{player's}", Lang.joinHomogenous(origin, ZoneType::getTranslatedName).toLowerCase());
                }
                String message = MessageUtil.formatMessage(prompt , decider, player);
                if (!decider.getController().confirmAction(sa, PlayerActionConfirmMode.ChangeZoneGeneral, message, null)) {
                    continue;
                }
            }

            // for Wish cards, if the player is controlled by someone else
            // they can't fetch from the outside the game/sideboard
            if (player.isControlled()) {
                origin.remove(ZoneType.Sideboard);
            }

            // this needs to be zero indexed. Top = 0, Third = 2
            int libraryPos = sa.hasParam("LibraryPosition") ? AbilityUtils.calculateAmount(source, sa.getParam("LibraryPosition"), sa) : 0;

            int changeNum = sa.hasParam("ChangeNum") ? AbilityUtils.calculateAmount(source, sa.getParam("ChangeNum"), sa) : 1;

            CardCollection fetchList;
            boolean shuffleMandatory = true;
            boolean searchedLibrary = false;
            if (defined) {
                shuffleMandatory = false;
                fetchList = new CardCollection();
                String param = chooseFromDef ? "ChooseFromDefined" : "Defined";
                for (Card c : AbilityUtils.getDefinedCards(source, sa.getParam(param), sa)) {
                    Card gameCard = game.getCardState(c, null);
                    if (gameCard != null && c.equalsWithGameTimestamp(gameCard) && !gameCard.isPhasedOut()) {
                        fetchList.add(gameCard);
                    }
                }
                if (!sa.hasParam("ChangeNum")) {
                    changeNum = fetchList.size();
                }
            }
            else if (!origin.contains(ZoneType.Library) && !origin.contains(ZoneType.Hand)
                    && !sa.hasParam("DefinedPlayer")) {
                fetchList = new CardCollection(game.getCardsIn(origin));
            }
            else {
                fetchList = new CardCollection(player.getCardsIn(origin));
                if (origin.contains(ZoneType.Library) && !sa.hasParam("NoLooking")) {
                    searchedLibrary = true;

                    final CardCollectionView searchable = decider.getSearchableLibrary(sa, player);
                    fetchList.removeIf(c -> c.isInZone(ZoneType.Library) && (searchable == null || !searchable.contains(c)));

                    if (searchable == null) {
                        // "if you do/sb does, shuffle" is not mandatory (usually a triggered ability), should has this param.
                        // "then shuffle" is mandatory
                        shuffleMandatory = !sa.hasParam("ShuffleNonMandatory");
                        searchedLibrary = false;
                    }
                }
            }

            //determine list of all cards to reveal to player in addition to those that can be chosen
            DelayedReveal delayedReveal = null;
            if (!defined && !sa.hasParam("AlreadyRevealed")) {
                Set<ZoneType> revealZones = Sets.newHashSet();
                Iterable<Card> toReveal = null;
                if (origin.contains(ZoneType.Library) && searchedLibrary) {
                    // Look at whole library before moving onto choosing a card
                    toReveal = decider.getSearchableLibrary(sa, player);
                    revealZones.add(ZoneType.Library);
                }
                if (origin.contains(ZoneType.Hand) && player.isOpponentOf(decider)) {
                    if (toReveal != null) {
                        toReveal = Iterables.concat(toReveal, player.getCardsIn(ZoneType.Hand));
                    } else {
                        toReveal = player.getCardsIn(ZoneType.Hand);
                    }
                    revealZones.add(ZoneType.Hand);
                }
                if (!revealZones.isEmpty()) {
                    delayedReveal = new DelayedReveal(toReveal, revealZones, PlayerView.get(player), source.getTranslatedName() + " - " + Localizer.getInstance().getMessage("lblLookingCardIn") + " ");
                }
            }

            Long controlTimestamp = null;
            if (searchedLibrary) {
                if (decider.equals(player)) {
                    Map.Entry<Long, Player> searchControlPlayer = player.getControlledWhileSearching();
                    if (searchControlPlayer != null) {
                        controlTimestamp = searchControlPlayer.getKey();
                        player.addController(controlTimestamp, searchControlPlayer.getValue());
                    }

                    // should only count the number of searching player's own library
                    decider.incLibrarySearched();

                    handleCastWhileSearching(fetchList, decider);
                }
                if (sa.hasParam("RememberSearcher")) {
                    source.addRemembered(player);
                }
                final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(decider);
                runParams.put(AbilityKey.Target, player);
                game.getTriggerHandler().runTrigger(TriggerType.SearchedLibrary, runParams, false);
            }

            if (!defined && !changeType.isEmpty() && !changeType.startsWith("EACH")) {
                fetchList = (CardCollection)AbilityUtils.filterListByType(fetchList, sa.getParam("ChangeType"), sa);
            }
            fetchList.sort();

            if (sa.hasParam("NoShuffle") || "False".equals(sa.getParam("Shuffle"))) {
                shuffleMandatory = false;
            }

            if (sa.hasParam("Unimprint")) {
                source.clearImprintedCards();
            }
            if (sa.hasParam("ForgetOtherRemembered")) {
                source.clearRemembered();
            }

            String selectPrompt = sa.hasParam("SelectPrompt") ? sa.getParam("SelectPrompt") : MessageUtil.formatMessage(Localizer.getInstance().getMessage("lblSelectCardFromPlayerZone", "{player's}", Lang.joinHomogenous(origin, ZoneType::getTranslatedName).toLowerCase()), decider, player);
            final String totalcmc = sa.getParam("WithTotalCMC");
            final String totalpower = sa.getParam("WithTotalPower");
            final String totalCardTypes = sa.getParam("WithTotalCardTypes");
            int totcmc = AbilityUtils.calculateAmount(source, totalcmc, sa);
            int totpower = AbilityUtils.calculateAmount(source, totalpower, sa);
            int totCardTypes = AbilityUtils.calculateAmount(source, totalCardTypes, sa);

            CardCollection chosenCards = new CardCollection();
            if (sa.hasParam("SameNameAsEach")) {
                // one search, one card per named card: "for each ..., search for a card with the same name"
                boolean shouldReveal = true; // the reveal dialog only the first time through, as below
                for (final Card named : AbilityUtils.getDefinedCards(source, sa.getParam("SameNameAsEach"), sa)) {
                    CardCollection thisList = CardLists.filter(fetchList, CardPredicates.sharesNameWith(named));
                    thisList.removeAll(chosenCards);
                    if (thisList.isEmpty() && !shouldReveal) {
                        continue;
                    }
                    Card c = decider.getController().chooseSingleCardForZoneChange(destination, origin, sa,
                            thisList, shouldReveal ? delayedReveal : null, selectPrompt + " (" + named.getName() + ")", !mandatory, decider);
                    shouldReveal = false;
                    if (c != null) {
                        chosenCards.add(c);
                        if (delayedReveal != null) {
                            delayedReveal.remove(CardView.get(c));
                        }
                    }
                }
            } else if (changeType.startsWith("EACH")) {
                String[] eachTypes = changeType.substring(5).split(" & ");
                for (String thisType : eachTypes) {
                    for (int i = 0; i < changeNum; i++) {
                        CardCollection thisList = (CardCollection) AbilityUtils.filterListByType(fetchList, thisType, sa);
                        if (!chosenCards.isEmpty()) {
                            thisList.removeAll(chosenCards);
                        }
                        Card c = decider.getController().chooseSingleCardForZoneChange(destination, origin, sa,
                                thisList, delayedReveal, selectPrompt, !mandatory, decider);
                        if (c == null) {
                            continue;
                        }
                        chosenCards.add(c);
                    }
                }
            } else if (changeNum > 1 && allowMultiSelect(decider, sa)) {
                // only multi-select if player can select more than one
                List<Card> selectedCards;
                if (!sa.hasParam("SelectPrompt")) {
                    // new default messaging for multi select
                    if (fetchList.size() > changeNum) {
                        //Select (up to) %changeNum cards from %players %origin
                        final String promptKey = sa.hasParam("Mandatory") ? "lblSelectNumCardFromPlayerZone" : "lblSelectUpToNumCardFromPlayerZone";
                        selectPrompt = MessageUtil.formatMessage(Localizer.getInstance().getMessage(promptKey, String.valueOf(changeNum), "{player's}", Lang.joinHomogenous(origin, ZoneType::getTranslatedName).toLowerCase()), decider, player);
                    } else {
                        selectPrompt = MessageUtil.formatMessage(Localizer.getInstance().getMessage("lblSelectCardsFromPlayerZone", "{player's}", Lang.joinHomogenous(origin, ZoneType::getTranslatedName).toLowerCase()), decider, player);
                    }
                }
                // ensure that selection is within maximum allowed changeNum
                final int multiMin = sa.hasParam("Mandatory") ? Math.min(changeNum, fetchList.size()) : 0;
                do {
                    selectedCards = decider.getController().chooseCardsForZoneChange(destination, origin, sa, fetchList, multiMin, changeNum, delayedReveal, selectPrompt, decider);
                } while (selectedCards != null && selectedCards.size() > changeNum);
                if (selectedCards != null) {
                    chosenCards.addAll(selectedCards);
                }
                // maybe prompt the user if they selected fewer than the maximum possible?
            } else {
                // one at a time
                for (int i = 0; i < changeNum; i++) {
                    if (sa.hasParam("DifferentNames")) {
                        for (Card c : chosenCards) {
                            fetchList = CardLists.filter(fetchList, CardPredicates.sharesNameWith(c).negate());
                        }
                    }
                    if (sa.hasParam("DifferentCMC")) {
                        for (Card c : chosenCards) {
                            fetchList = CardLists.filter(fetchList, CardPredicates.sharesCMCWith(c).negate());
                        }
                    }
                    if (sa.hasParam("DifferentPower")) {
                        for (Card c : chosenCards) {
                            int chosenPower = c.getNetPower();
                            fetchList = CardLists.filter(fetchList, x -> x.getNetPower() != chosenPower);
                        }
                    }
                    if (sa.hasParam("ShareLandType")) {
                        // After the first card is chosen, check if the land type is shared
                        for (final Card c : chosenCards) {
                            fetchList = CardLists.filter(fetchList, CardPredicates.sharesLandTypeWith(c));
                        }
                    }
                    if (totalcmc != null) {
                        if (totcmc >= 0) {
                            fetchList = CardLists.getValidCards(fetchList, "Card.cmcLE" + totcmc, source.getController(), source, sa);
                        }
                    }
                    if (totalpower != null) {
                        if (totpower >= 0) {
                            fetchList = CardLists.getValidCards(fetchList, "Card.powerLE" + totpower, source.getController(), source, sa);
                        }
                    }

                    // If we're choosing multiple cards, only need to show the reveal dialog the first time through.
                    boolean shouldReveal = (i == 0);
                    Card c = null;
                    if (sa.hasParam("AtRandom")) {
                        if (shouldReveal && delayedReveal != null) {
                            decider.getController().reveal(delayedReveal);
                        }
                        c = Aggregates.random(fetchList);
                    } else if (defined && !chooseFromDef) {
                        c = Iterables.getFirst(fetchList, null);
                    } else if (totalCardTypes != null) {
                      String title = selectPrompt;
                      title += "\nCard types left: " + Math.max(totCardTypes, 0);
                      c = decider.getController().chooseSingleCardForZoneChange(destination, origin, sa, fetchList, shouldReveal ? delayedReveal : null, title, !mandatory, decider);
                    } else {
                        String title = selectPrompt;
                        if (changeNum > 1) { //indicate progress if multiple cards being chosen
                            title += " (" + (i + 1) + " / " + changeNum + ")";
                        }
                        c = decider.getController().chooseSingleCardForZoneChange(destination, origin, sa, fetchList, shouldReveal ? delayedReveal : null, title, !mandatory, decider);
                    }

                    if (c == null) {
                        final int num = Math.min(fetchList.size(), changeNum - i);
                        String message = Localizer.getInstance().getMessage("lblCancelSearchUpToSelectNumCards", String.valueOf(num));

                        if (fetchList.isEmpty() || sa.hasParam("SkipCancelPrompt") ||
                                decider.getController().confirmAction(sa, PlayerActionConfirmMode.ChangeZoneGeneral, message, null)) {
                            break;
                        }
                        i--;
                        continue;
                    }

                    fetchList.remove(c);
                    if (delayedReveal != null) {
                        delayedReveal.remove(CardView.get(c));
                    }
                    chosenCards.add(c);

                    if (totalcmc != null) {
                        totcmc -= c.getCMC();
                    }
                    if (totalpower != null) {
                        totpower -= c.getCurrentPower();
                    }
                    if (totalCardTypes != null) {
                        totCardTypes -= Iterables.size(c.getType().getCoreTypes());
                    }
                }

                if (totalCardTypes != null && totCardTypes > 0) {
                    chosenCards.clear();
                }
            }

            if (sa.hasParam("ShuffleChangedPile")) {
                CardLists.shuffle(chosenCards);
            }

            if (sa.hasParam("DestinationAlternative")) {
                Pair<ZoneType, Integer> pair = handleAltDest(sa, source, destination, libraryPos, decider, chosenCards);
                destination = pair.getKey();
                libraryPos = pair.getValue();
            }

            // do not shuffle the library once we have placed a fetched card on top.
            if (origin.contains(ZoneType.Library) && destination == ZoneType.Library && shuffleMandatory) {
                player.shuffle(sa);
            }

            if (sa.hasParam("Reorder")) {
                chosenCards = new CardCollection(decider.getController().orderMoveToZoneList(chosenCards, destination, sa));
            }

            // remove Controlled While Searching
            if (controlTimestamp != null) {
                player.removeController(controlTimestamp);
            }

            if (sa.hasParam("Exactly") && chosenCards.size() < changeNum) {
                continue;
            }

            HiddenOriginChoices choices = new HiddenOriginChoices();
            choices.searchedLibrary = searchedLibrary;
            choices.shuffleMandatory = shuffleMandatory;
            choices.chosenCards = chosenCards;
            choices.libraryPos = libraryPos;
            choices.origin = origin;
            choices.destination = destination;
            hiddenChoices.put(player, choices);
        }

        final boolean remember = sa.hasParam("RememberChanged");
        final boolean forget = sa.hasParam("ForgetChanged");
        final boolean champion = sa.hasParam("Champion");
        final boolean imprint = sa.hasParam("Imprint");

        boolean combatChanged = false;
        final CardZoneTable triggerList = CardZoneTable.getSimultaneousInstance(sa);

        for (Player player : hiddenChoices.keySet()) {
            boolean searchedLibrary = hiddenChoices.get(player).searchedLibrary;
            boolean shuffleMandatory = hiddenChoices.get(player).shuffleMandatory;
            CardCollection chosenCards = hiddenChoices.get(player).chosenCards;
            int libraryPos = hiddenChoices.get(player).libraryPos;
            List<ZoneType> origin = hiddenChoices.get(player).origin;
            ZoneType destination = hiddenChoices.get(player).destination;
            if (destination.equals(ZoneType.Battlefield)) {
                combineReturningAugments(sa, chosenCards);
            }
            CardCollection movedCards = new CardCollection();
            Player decider = Objects.requireNonNullElse(chooser, player);

            for (final Card c : chosenCards) {
                Card movedCard;
                final Zone originZone = game.getZoneOf(c);
                final Card lkiCopy = sa.hasParam("RememberLKI") ? CardCopyService.getLKICopy(c) : null;
                Map<AbilityKey, Object> moveParams = AbilityKey.newMap();
                moveParams.put(AbilityKey.FoundSearchingLibrary, searchedLibrary);
                AbilityKey.addCardZoneTableParams(moveParams, triggerList);

                if (destination == null) {
                    movedCard = c;
                }
                else if (destination.equals(ZoneType.Library)) {
                    movedCard = game.getAction().moveToLibrary(c, libraryPos, sa, moveParams);
                }
                else if (destination.equals(ZoneType.Battlefield)) {
                    moveParams.put(AbilityKey.SimultaneousETB, chosenCards);
                    if (sa.hasParam("Tapped")) {
                        c.setTapped(true);
                    }
                    if (sa.hasParam("GainControl")) {
                        final String g = sa.getParam("GainControl");
                        Player newController = g.equals("True") ? sa.getActivatingPlayer() :
                                AbilityUtils.getDefinedPlayers(source, g, sa).get(0);
                        if (newController != c.getController()) {
                            c.runChangeControllerCommands();
                        }
                        c.setController(newController, game.getNextTimestamp());
                    }

                    if (sa.hasParam("WithCountersType")) {
                        CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                        int cAmount = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                        GameEntityCounterTable table = new GameEntityCounterTable();
                        table.put(player, c, cType, cAmount);
                        moveParams.put(AbilityKey.CounterTable, table);
                    }
                    if (sa.hasParam("Transformed")) {
                        if (c.isTransformable()) {
                            // need LKI before Animate does apply
                            if (!moveParams.containsKey(AbilityKey.CardLKI)) {
                                moveParams.put(AbilityKey.CardLKI, CardCopyService.getLKICopy(c));
                            }
                            c.changeCardState("Transform", null, sa);
                        } else {
                            // If it can't Transform, don't change zones.
                            continue;
                        }
                    }

                    if (sa.hasParam("AttachedTo") && c.isAttachment()) {
                        CardCollection list = AbilityUtils.getDefinedCards(source, sa.getParam("AttachedTo"), sa);
                        if (list.isEmpty()) {
                            list = CardLists.getValidCards(triggerList.getLastStateBattlefield(), sa.getParam("AttachedTo"), source.getController(), source, sa);
                        }
                        // only valid choices are when they could be attached
                        // TODO for multiple Auras entering attached this way, need to use LKI info
                        if (!list.isEmpty()) {
                            list = CardLists.filter(list, CardPredicates.canBeAttached(c, sa));
                        }
                        if (!list.isEmpty()) {
                            String title = Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", c.getTranslatedName());
                            Map<String, Object> params = Maps.newHashMap();
                            params.put("Attach", c);
                            Card attachedTo = decider.getController().chooseSingleEntityForEffect(list, sa, title, params);

                            // TODO can't attach later or moveToPlay would attach indirectly
                            // bypass canBeAttached to skip Protection checks when trying to attach multiple auras that would grant protection
                            c.attachToEntity(game.getCardState(attachedTo), sa, true);
                        }
                        else if (c.isAura()) { // When it should enter the battlefield attached to an illegal permanent it fails
                            continue;
                        }
                    }

                    if (sa.hasParam("AttachedToPlayer")) {
                        FCollectionView<Player> list = AbilityUtils.getDefinedPlayers(source, sa.getParam("AttachedToPlayer"), sa);
                        if (!list.isEmpty()) {
                            String title =  Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", c.getTranslatedName());
                            Map<String, Object> params = Maps.newHashMap();
                            params.put("Attach", c);
                            Player attachedTo = player.getController().chooseSingleEntityForEffect(list, sa, title, params);
                            c.attachToEntity(attachedTo, sa);
                        }
                        else { // When it should enter the battlefield attached to an illegal permanent it fails
                            continue;
                        }
                    }

                    if (sa.hasParam("CombinedWith")) {
                        CardCollection list = AbilityUtils.getDefinedCards(source, sa.getParam("CombinedWith"), sa);
                        if (list.isEmpty()) {
                            list = CardLists.getValidCards(triggerList.getLastStateBattlefield(), sa.getParam("CombinedWith"), source.getController(), source, sa);
                        }

                        if (!list.isEmpty()) {
                            Map<String, Object> params = Maps.newHashMap();
                            params.put("Attach", c);
                            Card hostCreature = player.getController().chooseSingleEntityForEffect(list, sa, Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", source.toString()), params);
                            if (hostCreature != null) {
                                AugmentEffect.augment(sa, hostCreature, c);
                            }
                        }
                        //no need for the rest
                        continue;
                    }

                    if (addToCombat(c, sa, "Attacking", "Blocking")) {
                        combatChanged = true;
                    }

                    // need to be facedown before it hits the battlefield in case of Replacement Effects or Trigger
                    if (sa.hasParam("FaceDown")) {
                        c.turnFaceDown(true);
                        CardFactoryUtil.setFaceDownState(c, sa);
                    }
                    movedCard = game.getAction().moveToPlay(c, c.getController(), sa, moveParams);

                    if (sa.hasParam("AttachAfter") && movedCard.isAttachment() && movedCard.isInPlay()) {
                        CardCollection list = AbilityUtils.getDefinedCards(source, sa.getParam("AttachAfter"), sa);
                        if (list.isEmpty()) {
                            list = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), sa.getParam("AttachAfter"), c.getController(), c, sa);
                        }
                        if (!list.isEmpty()) {
                            String title = Localizer.getInstance().getMessage("lblSelectACardAttachSourceTo", c.getTranslatedName());
                            Map<String, Object> params = Maps.newHashMap();
                            params.put("Attach", movedCard);
                            Card attachedTo = decider.getController().chooseSingleEntityForEffect(list, sa, title, params);
                            movedCard.attachToEntity(attachedTo, sa);
                        }
                    }
                }
                else if (destination.equals(ZoneType.Exile)) {
                    if (!c.canExiledBy(sa, true)) {
                        continue;
                    }
                    movedCard = game.getAction().exile(c, sa, moveParams);

                    handleExiledWith(movedCard, sa);
                    final CardCollectionView lastStateBattlefield = triggerList.getLastStateBattlefield();
                    if (destination.equals(ZoneType.Exile) && lastStateBattlefield.contains(c) && source.equals(c)) {
                        // support Wormfang Newt returning itself
                        handleExiledWith(movedCard, sa, lastStateBattlefield.get(c));
                    }

                    if (sa.hasParam("ExileFaceDown")) {
                        movedCard.turnFaceDown(true);
                    }

                    if (sa.hasParam("Foretold")) {
                        movedCard.setForetold(true);
                        if (sa.hasParam("ForetoldCost")) {
                            movedCard.setForetoldCostByEffect(true);
                        }
                    }

                    // look at the exiled card
                    if (sa.hasParam("WithMayLook") || sa.hasParam("Foretold")) {
                        movedCard.addMayLookFaceDownExile(sa.getActivatingPlayer());
                    }
                }
                else {
                    movedCard = game.getAction().moveTo(destination, c, 0, sa, moveParams);
                }

                movedCards.add(movedCard);

                if (originZone != null) {
                    if (c.getMeldedWith() != null) {
                        Card meld = game.getCardState(c.getMeldedWith(), null);
                        if (meld != null) {
                            if (destination.equals(ZoneType.Exile)) {
                                handleExiledWith(meld, sa);
                            }
                        }
                    }
                    if (c.hasMergedCard()) {
                        for (final Card card : c.getMergedCards()) {
                            if (card == c) continue;
                            if (destination.equals(ZoneType.Exile)) {
                                handleExiledWith(c, sa);
                            }
                        }
                    }
                }

                if (champion) {
                    final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(source);
                    runParams.put(AbilityKey.Championed, c);
                    game.getTriggerHandler().runTrigger(TriggerType.Championed, runParams, false);
                }

                if (remember) {
                    source.addRemembered(movedCard);
                    // addRememberedFromCardState ?
                    if (c.getMeldedWith() != null) {
                        Card meld = game.getCardState(c.getMeldedWith(), null);
                        if (meld != null) {
                            source.addRemembered(meld);
                        }
                    }
                    if (c.hasMergedCard()) {
                        for (final Card card : c.getMergedCards()) {
                            if (card == c) continue;
                            source.addRemembered(card);
                        }
                    }
                    if (c.getAugmentedWith() != null) {
                        source.addRemembered(c.getAugmentedWith());
                    }
                }
                if (lkiCopy != null && movedCard.getZone().is(destination)) {
                    source.addRemembered(lkiCopy);
                }
                if (forget) {
                    source.removeRemembered(movedCard);
                }
                // for imprinted since this doesn't use Target
                if (imprint) {
                    source.addImprintedCard(movedCard);
                    if (c.hasMergedCard()) {
                        for (final Card card : c.getMergedCards()) {
                            if (card == c) continue;
                            source.addImprintedCard(card);
                        }
                    }
                    if (c.getAugmentedWith() != null) {
                        source.addImprintedCard(c.getAugmentedWith());
                    }
                }
                if (ZoneType.Exile.equals(destination) && sa.hasParam("WithCountersType")) {
                    CounterType cType = CounterType.getType(sa.getParam("WithCountersType"));
                    int cAmount = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("WithCountersAmount", "1"), sa);
                    GameEntityCounterTable table = new GameEntityCounterTable();
                    movedCard.addCounter(cType, cAmount, player, table);
                    table.replaceCounterEffect(game, sa);
                }
            }

            if (((!ZoneType.Battlefield.equals(destination) && !changeType.isEmpty() && !defined && !changeType.equals("Card"))
                    || (sa.hasParam("Reveal") && !movedCards.isEmpty())) && !sa.hasParam("NoReveal")) {
                game.getAction().reveal(movedCards, player);
            }

            if ((origin.contains(ZoneType.Library) && !ZoneType.Library.equals(destination) && shuffleMandatory)
                    || (sa.hasParam("Shuffle") && "True".equals(sa.getParam("Shuffle")))) {
                player.shuffle(sa);
            }

            if (sa.hasParam("AtEOT") && !movedCards.isEmpty()) {
                registerDelayedTrigger(sa, sa.getParam("AtEOT"), movedCards);
            }

            if (destination.equals(ZoneType.Battlefield)) {
                combineReturningAugments(sa, movedCards);
            }

        }
        if (combatChanged) {
            game.updateCombatForView();
            game.fireEvent(new GameEventCombatChanged());
        }
        triggerList.triggerChangesZoneAll(game, sa);

        changeZoneUntilCommand(triggerList, sa);
    }

    private void handleCastWhileSearching(final CardCollection fetchList, final Player decider) {
        // Panglacial Wurm
        CardCollection canCastWhileSearching = CardLists.getKeyword(fetchList,
                "While you're searching your library, you may cast CARDNAME from your library.");
        decider.getController().tempShowCards(canCastWhileSearching);
        for (final Card tgtCard : canCastWhileSearching) {
            List<SpellAbility> sas = AbilityUtils.getSpellsFromPlayEffect(tgtCard, decider, CardStateName.Original, true, null);
            if (sas.isEmpty()) {
                continue;
            }
            SpellAbility tgtSA = decider.getController().getAbilityToPlay(tgtCard, sas);
            if (!decider.getController().confirmAction(tgtSA, null, Localizer.getInstance().getMessage("lblDoYouWantPlayCard", tgtCard.getTranslatedName()), tgtCard, null)) {
                continue;
            }
            // if played, that card cannot be found
            if (decider.getController().playSaFromPlayEffect(tgtSA)) {
                fetchList.remove(tgtCard);
            }
            //some kind of reset here?
        }
        decider.getController().endTempShowCards();
    }

    private static class HiddenOriginChoices {
        boolean shuffleMandatory;
        boolean searchedLibrary;
        CardCollection chosenCards;
        int libraryPos;
        List<ZoneType> origin;
        ZoneType destination;
    }

    private static boolean allowMultiSelect(Player decider, SpellAbility sa) {
        return !decider.getController().isAI()
                && !sa.hasParam("ShareLandType")
                && !sa.hasParam("DifferentNames")
                && !sa.hasParam("DifferentPower")
                && !sa.hasParam("DifferentCMC")
                && !sa.hasParam("AtRandom")
                && (!sa.hasParam("Defined") || sa.hasParam("ChooseFromDefined"))
                && !sa.hasParam("WithTotalCMC")
                && !sa.hasParam("WithTotalPower")
                && !sa.hasParam("WithTotalCardTypes");
    }

    /**
     * <p>
     * removeFromStack.
     * </p>
     *
     * @param tgtSA
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param srcSA
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param si
     *            a {@link forge.game.spellability.SpellAbilityStackInstance}
     *            object.
     * @param game
     */
    private void removeFromStack(final SpellAbility tgtSA, final SpellAbility srcSA, final SpellAbilityStackInstance si, final ZoneType destination, final int libPos,
                                 final Game game, CardZoneTable triggerList, GameEntityCounterTable counterTable) {
        final Card tgtHost = tgtSA.getHostCard();
        game.getStack().remove(si);

        if (destination != null) {
            Map<AbilityKey,Object> params = AbilityKey.newMap();
            params.put(AbilityKey.StackSa, tgtSA);
            AbilityKey.addCardZoneTableParams(params, triggerList);

            Card movedCard = null;
            final boolean remember = srcSA.hasParam("RememberChanged");
            final boolean imprint = srcSA.hasParam("Imprint");
            if (tgtSA.isAbility()) {
                // Shouldn't be able to target Abilities but leaving this in for now
            } else if (destination == ZoneType.Graveyard) {
                movedCard = game.getAction().moveToGraveyard(tgtHost, srcSA, params);
            } else if (destination == ZoneType.Exile) {
                if (!tgtHost.canExiledBy(srcSA, true)) {
                    return;
                }
                movedCard = game.getAction().exile(tgtHost, srcSA, params);
                handleExiledWith(movedCard, srcSA);
            } else if (destination == ZoneType.Hand) {
                movedCard = game.getAction().moveToHand(tgtHost, srcSA, params);
            } else if (destination == ZoneType.Library) {
                movedCard = game.getAction().moveToLibrary(tgtHost, libPos, srcSA, params);
                if (srcSA.hasParam("Shuffle") && "True".equals(srcSA.getParam("Shuffle"))) {
                    tgtHost.getOwner().shuffle(srcSA);
                }
            } else {
                throw new IllegalArgumentException("AbilityFactory_ChangeZone: Invalid Destination argument for card "
                        + srcSA.getHostCard().getName());
            }

            if (srcSA.hasParam("WithCountersType")) {
                Player placer = srcSA.getActivatingPlayer();
                if (srcSA.hasParam("WithCountersPlacer")) {
                    placer = AbilityUtils.getDefinedPlayers(srcSA.getHostCard(), srcSA.getParam("WithCountersPlacer"), srcSA).get(0);
                }
                CounterType cType = CounterType.getType(srcSA.getParam("WithCountersType"));
                int cAmount = AbilityUtils.calculateAmount(srcSA.getHostCard(), srcSA.getParamOrDefault("WithCountersAmount", "1"), srcSA);
                movedCard.addCounter(cType, cAmount, placer, counterTable);
            }

            if (remember) {
                srcSA.getHostCard().addRemembered(tgtHost);
                // TODO or remember moved?
            }
            if (imprint) {
                srcSA.getHostCard().addImprintedCard(tgtHost);
            }

            if (!tgtSA.isAbility()) {
                System.out.println("Moving spell to " + srcSA.getParam("Destination"));
            }
        }
    }

    // Flicker it and the whole Host and Augment return connected as a singular creature.
    private void combineReturningAugments(final SpellAbility sa, CardCollectionView tgtCards) {
        final String defined = sa.getParamOrDefault("Defined", "");
        if (defined.contains("Remembered") || defined.contains("Triggered")) {
            for (Card c: tgtCards.threadSafeIterable()) {
                Card augment = c.getAugmentedWith();
                if (augment != null && tgtCards.contains(c) && tgtCards.contains(augment)) {
                    Card augmentedCard = AugmentEffect.augment(sa, c, augment);
                    if (augmentedCard != null) {
                        tgtCards.remove(c);
                        tgtCards.remove(augment);
                        tgtCards.add(augmentedCard);
                    }
                }
            }
        }
    }

    private Pair<ZoneType, Integer> handleAltDest(final SpellAbility sa, final Card host, final ZoneType dest1,
                                                  final int libPos1, final Player p, final CardCollectionView cardsToMove) {
        boolean allowAltDest = true;
        boolean altDestOpt = true;

        if (sa.hasParam("DestAltSVar")) {
            allowAltDest = false;
            String sVar = sa.getParam("DestAltSVar");
            if (sVar.startsWith("MANDATORY ")) {
                altDestOpt = false;
                sVar = sVar.replace("MANDATORY ", "");
            }
            final String comparator = sa.getParamOrDefault("DestAltSVarCompare", "GE1");
            final String compareTo = comparator.substring(2);
            final int x = AbilityUtils.calculateAmount(host, sVar, sa);
            if (Expressions.compare(x, comparator, AbilityUtils.calculateAmount(host, compareTo, sa))) {
                allowAltDest = true;
            }
        }

        final ZoneType dest2 = ZoneType.smartValueOf(sa.getParam("DestinationAlternative"));
        final Pair<ZoneType, Integer> alt = Pair.of(dest2,
                Integer.parseInt(sa.getParamOrDefault("LibraryPositionAlternative", "0")));

        if (allowAltDest && !altDestOpt) return alt;
        else if (allowAltDest) {
            final boolean topBot = dest1.equals(ZoneType.Library) && dest2.equals(ZoneType.Library);
            final String prompt = Localizer.getInstance().getMessage(topBot ? "lblChooseLibraryPosition" :
                    "lblChooseDestination");
            final List<String> options = topBot ? Arrays.asList(Localizer.getInstance().getMessage("lblTop") +
                            (libPos1 == 0 ? "" : " (" + Lang.getInstance().getOrdinal(libPos1 + 1) + ")"),
                    Localizer.getInstance().getMessage("lblBottom")) :
                    Arrays.asList(StringUtils.capitalize(dest1.getTranslatedName()),
                            StringUtils.capitalize(dest2.getTranslatedName()));
            Player decider = p;
            if (sa.hasParam("AlternativeDecider")) {
                PlayerCollection c = AbilityUtils.getDefinedPlayers(host, sa.getParam("AlternativeDecider"), sa);
                decider = c.isEmpty() ? null : c.get(0);
            }
            // Prefer showing the card being moved (e.g. Illuna's revealed permanent) over the SA host
            final Card cardToShow = cardsToMove != null && cardsToMove.size() == 1 ? cardsToMove.get(0) : null;
            if (decider != null && !decider.getController().confirmAction(sa,
                    PlayerActionConfirmMode.ChangeZoneToAltDestination, prompt, options, cardToShow,
                    cardsToMove == null ? null : PlayerController.affectedCardsParams(cardsToMove)))
                return alt;
        }
        return Pair.of(dest1, libPos1);
    }

}
