package forge.game.event;

import forge.game.Game;

public record GameEventSubgameStart(Game subgame, String message) implements Event {
}
