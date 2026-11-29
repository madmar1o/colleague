package com.mad.edt.colleague.settings;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Watches one agent settings file by its stamp and notifies a listener only
 * when a new snapshot is loaded. The class is deliberately passive: a UI timer
 * or any other caller drives it by calling {@link #tick()}, so it owns no
 * threads and has no SWT dependency.
 */
public final class ConfigWatcher {

    private final Consumer<AgentConfig> ourListener;
    private AgentConfig ourCurrent;

    /**
     * Loads the current snapshot immediately and remembers the listener for
     * later reloads.
     *
     * @param theFile settings file to watch, may be absent
     * @param theListener called with the fresh snapshot when a reload happens
     */
    public ConfigWatcher(final Path theFile, final Consumer<AgentConfig> theListener) {
        ourListener = Objects.requireNonNull(theListener, "listener");
        ourCurrent = AgentConfig.load(theFile);
    }

    /**
     * Returns the snapshot the watcher currently holds.
     *
     * @return current immutable config snapshot
     */
    public AgentConfig current() {
        return ourCurrent;
    }

    /**
     * Checks the file stamp and reloads when it changed. A reload is detected
     * by identity: {@link AgentConfig#reloadIfChanged()} returns the same
     * object when nothing changed and a different object when it did.
     *
     * @return {@code true} when a new snapshot was loaded and the listener was
     *         notified, {@code false} otherwise
     */
    public boolean tick() {
        final AgentConfig next = ourCurrent.reloadIfChanged();
        if(next == ourCurrent) {
            return false;
        }
        ourCurrent = next;
        ourListener.accept(next);
        return true;
    }
}
