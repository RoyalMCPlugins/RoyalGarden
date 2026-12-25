package com.mystipixel.royalgarden.storage;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** A connection to the database that a test can cut, and mend. */
public final class Wire implements AutoCloseable {

    private final ServerSocket door;
    private final int target;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private volatile boolean cut;
    private volatile String losing;

    public Wire(int target) throws IOException {
        this.target = target;
        this.door = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!door.isClosed()) {
                try {
                    Socket in = door.accept();
                    if (cut) {
                        in.close();
                        continue;
                    }
                    Socket out = new Socket(InetAddress.getLoopbackAddress(), this.target);
                    sockets.add(in);
                    sockets.add(out);
                    Socket[] both = {in, out};
                    ask(both);
                    copy(out, in);
                } catch (IOException closed) {
                    // the next one, or the end
                }
            }
        });
    }

    // Like copy, but the answer to the commit after losing was sent never arrives.
    private void ask(Socket[] both) {
        Thread.ofVirtual().start(() -> {
            try (Socket from = both[0]; Socket to = both[1]) {
                byte[] buffer = new byte[65536];
                boolean seen = false;
                for (int n; (n = from.getInputStream().read(buffer)) > 0; ) {
                    String text = new String(buffer, 0, n, StandardCharsets.ISO_8859_1);
                    String mark = losing;
                    seen |= mark != null && text.contains(mark);
                    if (seen && text.toLowerCase(Locale.ROOT).contains("commit")) {
                        losing = null;
                        from.close();
                        to.getOutputStream().write(buffer, 0, n);
                        to.getOutputStream().flush();
                        Thread.sleep(200);             // the database gets to do it
                        return;
                    }
                    to.getOutputStream().write(buffer, 0, n);
                }
            } catch (IOException | InterruptedException cut) {
                // that is what it is for
            }
        });
    }

    /** The next transaction that has this in it is committed, and whoever asked for it gets an error. */
    public void loseAnswerTo(String sql) {
        losing = sql;
    }

    private void copy(Socket from, Socket to) {
        Thread.ofVirtual().start(() -> {
            try (from; to) {
                from.getInputStream().transferTo(to.getOutputStream());
            } catch (IOException cut) {
                // that is what it is for
            }
        });
    }

    public int port() {
        return door.getLocalPort();
    }

    public void cut() throws IOException {
        cut = true;
        for (Socket socket : sockets) {
            socket.close();
        }
        sockets.clear();
    }

    public void mend() {
        cut = false;
    }

    @Override
    public void close() throws IOException {
        cut();
        door.close();
    }
}
