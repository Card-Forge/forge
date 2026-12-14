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
package forge.gamemodes.match.input;

import com.google.common.collect.ImmutableList;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.spellability.SpellAbility;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.player.PlayerControllerHuman;
import forge.util.Localizer;

import java.util.Collections;
import java.util.List;

 /**
  * <p>
  * InputConfirm class.
  * </p>
  * 
  * @author Forge
  * @version $Id: InputConfirm.java 21647 2013-05-24 22:31:11Z Max mtg $
  */
public class InputConfirm extends InputSyncronizedBase {
    private static final long serialVersionUID = -3591794991788531626L;

    private final String message;
    private final String yesButtonText;
    private final String noButtonText;
    private final boolean defaultYes;
    private boolean result;
    private SpellAbility sa;
    private CardView card;
    private List<CardView> affectedCards = Collections.emptyList();

    // simple interface to hide ugliness deciding how to confirm
    public static ImmutableList<String> defaultOptions = ImmutableList.of(Localizer.getInstance().getMessage("lblYes"), Localizer.getInstance().getMessage("lblNo"));

    public static boolean confirm(final PlayerControllerHuman controller, final CardView card, final String message) {
        return confirm(controller, card, message, true, defaultOptions);
    }
    public static boolean confirm(final PlayerControllerHuman controller, final CardView card, final String message, final boolean defaultIsYes, final List<String> options) {
        return confirm(controller, card, null, message, defaultIsYes, options);
    }
    public static boolean confirm(final PlayerControllerHuman controller, final SpellAbility sa, final String message) {
        return confirm(controller, sa, message, true, defaultOptions);
    }
    public static boolean confirm(final PlayerControllerHuman controller, final SpellAbility sa, final String message, final boolean defaultIsYes, final List<String> options) {
        return confirm(controller, null, sa, message, defaultIsYes, options);
    }
     public static boolean confirm(final PlayerControllerHuman controller, final CardView card, final SpellAbility sa, final String message) {
         return confirm(controller, card, sa, message, true, defaultOptions);
     }
     public static boolean confirm(final PlayerControllerHuman controller, final CardView card, final SpellAbility sa, final String message, final boolean defaultIsYes, final List<String> options) {
         return confirm(controller, card, sa, message, defaultIsYes, options, Collections.emptyList());
     }
     /** Confirmation about one or more cards. They are shown alongside the SA's host card. */
     public static boolean confirm(final PlayerControllerHuman controller, final SpellAbility sa, final String message, final boolean defaultIsYes, final List<String> options, final List<CardView> affectedCards) {
         return confirm(controller, null, sa, message, defaultIsYes, options, affectedCards);
     }
     private static boolean confirm(final PlayerControllerHuman controller, final CardView card, final SpellAbility sa, final String message, final boolean defaultIsYes, final List<String> options, final List<CardView> affectedCards) {
         if (controller.getGui().isLibgdxPort()) {
             // macro playback can only answer an InputConfirm, not this dialog
             final Boolean remembered = controller.macros().consumeRememberedConfirm(card != null ? card : sa == null ? null : sa.getCardView());
             if (remembered != null) {
                 return remembered;
             }
             if (!affectedCards.isEmpty()) {
                 return controller.getGui().confirmWithCards(CardView.get(sa.getHostCard()), affectedCards, message, defaultIsYes, options);
             }
             CardView dialogCard = card;
             if (dialogCard == null && sa != null) {
                 if (sa.getTargets() != null && sa.getTargets().isTargetingAnyCard() && sa.getTargets().size() == 1) {
                     dialogCard = CardView.get(sa.getTargetCard());
                 } else {
                     dialogCard = CardView.get(sa.getHostCard());
                 }
             }
             return controller.getGui().confirm(dialogCard, message, defaultIsYes, options);
         }
         InputConfirm inp;
         if (options.size() == 2) {
             inp = new InputConfirm(controller, message, options.get(0), options.get(1), defaultIsYes, card, sa);
         } else {
             inp = new InputConfirm(controller, message, defaultOptions.get(0), defaultOptions.get(1), defaultIsYes, card, sa);
         }
         inp.affectedCards = affectedCards;
         inp.showAndWait();
         return inp.getResult();
     }

    public InputConfirm(final PlayerControllerHuman controller, String message0, String yesButtonText0, String noButtonText0, boolean defaultYes0) {
        this(controller, message0, yesButtonText0, noButtonText0, defaultYes0, null, null);
    }
    public InputConfirm(final PlayerControllerHuman controller, String message0, String yesButtonText0,
                         String noButtonText0, boolean defaultYes0, CardView card0, SpellAbility sa0) {
         super(controller);
         message = message0;
         yesButtonText = yesButtonText0;
         noButtonText = noButtonText0;
         defaultYes = defaultYes0;
         result = defaultYes0;
         this.sa = sa0;
         this.card = card0;
     }

     /** {@inheritDoc} */
    @Override
    protected final void showMessage() {
        getController().getGui().updateButtons(getOwner(), yesButtonText, noButtonText, true, true, defaultYes);
        // every confirmation about an ability keeps its host at hand, also when it names no other card
        final CardView host = sa == null ? null : CardView.get(sa.getHostCard());
        final CardView promptCard = card != null ? card : host;
        if (card != null && FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.UI_DETAILED_SPELLDESC_IN_PROMPT)) {
            final StringBuilder sb = new StringBuilder();
            sb.append(sa != null ? sa.getHostCard().toString() : card.toString());
            if (sa != null && sa.toString().length() > 1) { // some spell abilities have no useful string value
                sb.append(" - ").append(sa.toString());
            }
            sb.append("\n\n").append(message);
            showMessage(sb.toString(), promptCard);
        } else {
            showMessage(message, promptCard);
        }
        if (host != null && host.equals(promptCard)) {
            getController().getGui().setCard(host); //show the host right away, not only on mouse over
        }
        if (!affectedCards.isEmpty()) {
            getController().getGui().showAffectedCards(getOwner(), host, affectedCards, message);
        }
    }

    @Override
    protected void onStop() {
        if (!affectedCards.isEmpty()) {
            getController().getGui().hideAffectedCards();
        }
    }
    
    @Override
    protected final boolean allowAwaitNextInput() {
        return true;
    }

    /** {@inheritDoc} */
    @Override
    protected final void onOk() {
        result = true;
        done();
    }

    /** {@inheritDoc} */
    @Override
    protected final void onCancel() {
        result = false;
        done();
    }

    private void done() {
        stop();
    }

    public final boolean getResult() {
        return result;
    }

    @Override
    public String getActivateAction(Card card) {
        return null;
    }
}
