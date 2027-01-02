package dev.regionforge.api;

import java.util.concurrent.CompletionStage;

/** A handle to an accepted or rejected task. Never wait on the server thread. */
public interface RegionTask {
    enum Outcome {
        COMMITTED, UNLOADED, STALE, CANCELLED, OVERLOADED, STOPPED
    }

    /**
     * Prevent the commit if it has not begun. A snapshot or calculation that
     * has already started may finish. No worker thread is interrupted.
     */
    boolean cancel();

    /** A callback's non-Error throwable, AssertionError or LinkageError
     * completes this stage exceptionally. A failed commit is not retried. */
    CompletionStage<Outcome> result();
}
