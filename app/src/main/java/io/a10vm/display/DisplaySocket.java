package io.a10vm.display;

import android.net.LocalSocket;
import java.io.IOException;

public final class DisplaySocket {
    private DisplaySocket() {
        // Utility class; not intended to be instantiated.
    }

    /**
     * Best-effort close of a {@link LocalSocket}.
     *
     * <p>On Android, calling {@code close()} alone can leave an in-flight
     * {@code recvmsg} blocked in another thread. Shutting down both directions
     * first wakes that thread, so the order below must be preserved:
     * {@code shutdownInput -> shutdownOutput -> close}.
     *
     * <p>Each step is best-effort: an {@link IOException} is intentionally
     * swallowed because the caller cannot recover from it, and a failure must
     * not prevent the remaining steps — in particular, {@code close()} is
     * guaranteed to run via {@code finally}.
     */
    public static void close(LocalSocket socket) {
        if (socket == null) return;
        try {
            try {
                socket.shutdownInput();
            } catch (IOException ignored) {
                // Already shut down / peer gone: nothing actionable.
            }
            try {
                socket.shutdownOutput();
            } catch (IOException ignored) {
                // Already shut down / peer gone: nothing actionable.
            }
        } finally {
            // Guarantee the fd is released even if a shutdown step threw an
            // unchecked exception (e.g. NullPointerException on a socket whose
            // fd was already cleared by an external close()).
            try {
                socket.close();
            } catch (IOException ignored) {
                // Nothing more we can do at this point.
            }
        }
    }
}
