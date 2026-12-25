package com.mystipixel.royalgarden.storage;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

/**
 * {@code storage-run.txt}: an id for each start of the server. The process keeps the file locked, so whoever can open
 * it knows that the run it names is over, and may take back that run's Gardens at once instead of waiting.
 */
final class RunFile implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;
    private final String id = UUID.randomUUID().toString();
    private final String before;

    RunFile(File folder) throws IOException {
        File file = new File(folder, "storage-run.txt");
        this.channel = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.READ,
                StandardOpenOption.WRITE);
        try {
            FileLock taken;
            try {
                taken = channel.tryLock();
            } catch (OverlappingFileLockException ours) {
                taken = null;
            }
            if (taken == null) {
                throw new IOException(file + " is in use: another running server uses the same folder");
            }
            this.lock = taken;
            ByteBuffer read = ByteBuffer.allocate((int) Math.min(channel.size(), 4096));
            channel.read(read, 0);
            String[] lines = new String(read.array(), 0, read.position(), StandardCharsets.UTF_8).split("\n");
            // a copy of the folder names the original's run, which may well be alive
            String here = place(file);
            this.before = lines.length >= 2 && lines[1].trim().equals(here) ? lines[0].trim() : "";
            channel.truncate(0);
            channel.write(ByteBuffer.wrap((id + "\n" + here + "\n").getBytes(StandardCharsets.UTF_8)), 0);
            channel.force(true);
        } catch (IOException | RuntimeException failed) {
            channel.close();
            throw failed;
        }
    }

    private static String place(File file) {
        String machine;
        try {
            machine = java.net.InetAddress.getLocalHost().getHostName();
        } catch (IOException unknown) {
            machine = "?";
        }
        return machine + " " + file.getAbsolutePath();
    }

    String id() {
        return id;
    }

    /** The run before this one in the same folder; blank if there was none. */
    String before() {
        return before;
    }

    @Override
    public void close() {
        try {
            lock.release();
            channel.close();
        } catch (IOException ignored) {
            // the system lets go of it when the process ends
        }
    }
}
