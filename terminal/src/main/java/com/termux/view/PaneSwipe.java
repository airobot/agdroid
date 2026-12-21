/* Added by the agdroid authors (2026) to the Termux terminal-emulator code; Apache License 2.0. */
package com.termux.view;

/**
 * A sideways swipe that switches split panes, as agterm's iPhone app does (#1324, TerminalHost.turn). Sizes are in
 * dp and speeds in dp per second, the iPhone's points.
 */
public final class PaneSwipe {
    /** How far past the edge a pull must go to switch with a flick onward. */
    public static final float MIN_PULL = 60f;
    /** How fast a flick onward must be to switch on a pull shorter than half the view. */
    public static final float MIN_FLICK = 800f;

    private PaneSwipe() {}

    /** A drag switches panes only when it sets off more than twice as fast sideways as up or down. */
    public static boolean turns(float dx, float dy) {
        return Math.abs(dx) > 2 * Math.abs(dy);
    }

    /**
     * The pane to move to on lift, in steps from the shown one: 1 for the right or bottom pane after a pull to the
     * left (negative), -1 for the left or top one, 0 to stay. A pull switches when it reaches half the view's width,
     * or MIN_PULL with a flick of MIN_FLICK or more in the same direction.
     */
    public static int step(float pull, float flick, float width) {
        boolean far = Math.abs(pull) * 2 >= width;
        boolean flung = Math.abs(pull) >= MIN_PULL && flick * pull > 0 && Math.abs(flick) >= MIN_FLICK;
        if (pull == 0 || !far && !flung) return 0;
        return pull < 0 ? 1 : -1;
    }
}
