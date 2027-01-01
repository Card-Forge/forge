package forge.gui.events;

import forge.game.event.Event;
import forge.gamemodes.match.NextGameDecision;
import forge.player.PlayerControllerHuman;

public record UiEventNextGameDecision(PlayerControllerHuman controller, NextGameDecision decision) implements Event {
}
