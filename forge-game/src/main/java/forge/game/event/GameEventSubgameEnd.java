package forge.game.event;

import forge.game.Game;

public record GameEventSubgameEnd(Game maingame, String message) implements Event {
}
