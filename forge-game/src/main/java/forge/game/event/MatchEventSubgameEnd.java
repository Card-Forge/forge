package forge.game.event;

import forge.game.Game;

public record MatchEventSubgameEnd(Game maingame, String message) implements Event {
}
