package forge.game.event;

import forge.game.Game;

public record MatchEventSubgameStart(Game subgame, String message) implements Event {
}
