/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.gamemodes.limited;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import com.google.common.collect.Iterables;

import forge.PlayerIdentity;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.DeckProxy;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.HostedMatch;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.storage.IStorage;

/** Starts single matches between a saved limited deck and the AI decks drafted or built alongside it. */
public class LimitedMatch {
    /**
     * @param mode Draft, Sealed or Winston
     * @return the AI decks saved with {@code humanDeck0}, or an empty list for an event deck that has none
     */
    public List<Deck> getAiDecks(final GameType mode, final Deck humanDeck0) {
        final DeckGroup group = getPools(mode).get(humanDeck0.getName());
        // An event deck can have the same name as a pool
        return group == null || DeckProxy.getEventTag(humanDeck0, "eventFormat") != null ? Collections.emptyList() : group.getAiDecks();
    }

    static IStorage<DeckGroup> getPools(final GameType mode) {
        return switch (mode) {
            case Draft -> FModel.getDecks().getDraft();
            case Sealed -> FModel.getDecks().getSealed();
            case Winston -> FModel.getDecks().getWinston();
            default -> throw new IllegalArgumentException("No saved AI decks for " + mode);
        };
    }

    /**
     * @return the reason {@code deck} cannot be played in {@code mode}, or null when it can or legality is not enforced
     */
    public String getDeckProblem(final GameType mode, final Deck deck) {
        if (!FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)) {
            return null;
        }
        return resolveGameType(mode, deck).getDeckFormat().getDeckConformanceProblem(deck);
    }

    /** opponents are decks from {@link #getAiDecks}. */
    public void startMatch(final GameType mode, final Deck humanDeck, final List<Deck> opponents) {
        final GameType gameType = resolveGameType(mode, humanDeck);
        final List<RegisteredPlayer> players = new ArrayList<>();
        final RegisteredPlayer human = register(gameType, humanDeck).setPlayer(GamePlayerUtil.getGuiPlayer());
        players.add(human);
        // An opponent's place among the saved decks decides who they are
        final List<Deck> aiDecks = getAiDecks(mode, humanDeck);
        final List<PlayerIdentity> identities = GamePlayerUtil.poolOpponents(humanDeck.getName(), aiDecks.size());
        for (final Deck aiDeck : opponents) {
            players.add(register(gameType, aiDeck).setPlayer(GamePlayerUtil.createAiPlayer(identities.get(Iterables.indexOf(aiDecks, d -> d == aiDeck)), null)));
        }

        final HostedMatch hostedMatch = GuiBase.getInterface().hostMatch();
        hostedMatch.startMatch(gameType, gameType == GameType.CommanderDraft ? EnumSet.of(GameType.Commander) : null,
                players, human, GuiBase.getInterface().getNewGuiGame());
    }

    private static RegisteredPlayer register(final GameType gameType, final Deck deck) {
        final RegisteredPlayer player = gameType == GameType.CommanderDraft
                ? RegisteredPlayer.forCommander(deck) : new RegisteredPlayer(deck);
        player.assignConspiracies();
        return player;
    }

    /** The game type a pool is played as. A draft pool is a Commander Draft when its deck is one. */
    public static GameType resolveGameType(final GameType mode, final Deck deck) {
        return mode == GameType.Draft && CommanderDraftUtil.isCommanderDraftDeck(deck) ? GameType.CommanderDraft : mode;
    }
}
