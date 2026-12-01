package io.deltastream.engine.journal;

import io.deltastream.engine.model.Event;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;

/** Sequential reader over a {@link MappedJournal} file. Re-uses one {@link Event} instance for every record. */
public final class JournalReader {
    private static final long WINDOW = 64L << 20;

    private JournalReader() {
    }

    public record Summary(long records, long lastSequence) {
    }

    /** Streams every committed record, in sequence order, into {@code consumer}. Returns the count. */
    public static long forEach(Path path, Consumer<Event> consumer) {
        Event e = new Event();
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            checkHeader(ch);
            long size = ch.size();
            long pos = MappedJournal.HEADER_SIZE;
            long expected = 1;
            long count = 0;
            while (pos + JournalCodec.RECORD_SIZE <= size) {
                long len = Math.min(WINDOW, size - pos);
                len -= len % JournalCodec.RECORD_SIZE;
                MappedByteBuffer buf = ch.map(FileChannel.MapMode.READ_ONLY, pos, len);
                buf.order(ByteOrder.LITTLE_ENDIAN);
                for (int off = 0; off < len; off += JournalCodec.RECORD_SIZE) {
                    long seq = JournalCodec.decode(buf, off, e);
                    if (seq != expected) {
                        return count; // end of log, or torn record
                    }
                    consumer.accept(e);
                    expected++;
                    count++;
                }
                pos += len;
            }
            return count;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    public static Summary scan(Path path) {
        long[] last = {0};
        long n = forEach(path, ev -> last[0] = ev.seq);
        return new Summary(n, last[0]);
    }

    private static void checkHeader(FileChannel ch) throws IOException {
        ByteBuffer h = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        ch.read(h, 0);
        h.flip();
        if (h.remaining() < 12 || h.getInt() != MappedJournal.MAGIC) {
            throw new IllegalStateException("not a deltastream journal");
        }
        int version = h.getInt();
        int recordSize = h.getInt();
        if (version != MappedJournal.VERSION || recordSize != JournalCodec.RECORD_SIZE) {
            throw new IllegalStateException("unsupported journal version " + version + "/" + recordSize);
        }
    }
}
