package dev.regionforge.runtime;

import dev.regionforge.core.TrackingFrame;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

/** Common interfaces for private vanilla classes. All map operations belong to the owner. */
public final class TrackingWindow {
    private TrackingWindow() {}
    public static ObjectIterator<Object> iterate(Engine engine, TrackingFrame.Cursor cursor) {
        return new ObjectIterator<>() {
            private boolean counted;
            public boolean hasNext() {
                if (cursor.hasNext()) return true;
                if (!counted) { counted=true; engine.trackingVisit(cursor.skipped()); }
                return false;
            }
            public Object next() { return cursor.next(); }
        };
    }
    public interface Row {
        void regionforge$append(TrackingFrame frame);
    }
    public interface Owner {
        void regionforge$pair(int slot, Object tracker, Object connection);
    }
    public interface Positioned {
        void regionforge$watch(TrackingFrame.Validity valid, double x, double z);
    }
}
