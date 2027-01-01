package forge.screens.match.controllers;

import java.util.Observable;
import java.util.Observer;
import java.util.concurrent.atomic.AtomicBoolean;

import forge.gui.FThreads;
import forge.gui.framework.ICDoc;
import forge.screens.match.CMatchUI;
import forge.screens.match.views.VLog;

/**
 * Controls the combat panel in the match UI.
 *
 * <br><br><i>(C at beginning of class name denotes a control class.)</i>
 *
 */
public class CLog implements ICDoc, Observer {

    private final CMatchUI matchUI;
    private final VLog view;
    private final AtomicBoolean updateQueued = new AtomicBoolean();
    public CLog(final CMatchUI matchUI) {
        this.matchUI = matchUI;
        this.view = new VLog(this);
    }

    public final CMatchUI getMatchUI() {
        return matchUI;
    }
    public final VLog getView() {
        return view;
    }

    @Override
    public void register() {
    }

    /* (non-Javadoc)
     * @see forge.gui.framework.ICDoc#initialize()
     */
    @Override
    public void initialize() {

    }

    private final Runnable r = new Runnable() {
        @Override
        public void run() {
            updateQueued.set(false);
            view.updateConsole();
        }
    };

    /* (non-Javadoc)
     * @see java.util.Observer#update(java.util.Observable, java.lang.Object)
     */
    @Override
    public void update(final Observable o, final Object arg) {
        update();
    }

    /* (non-Javadoc)
     * @see forge.gui.framework.ICDoc#update()
     */
    @Override
    public void update() {
        // One update shows every new entry, and the engine can add them faster than the panel redraws
        if (updateQueued.compareAndSet(false, true)) {
            FThreads.invokeInEdtNowOrLater(r);
        }
    }
}
