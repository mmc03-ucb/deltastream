package io.deltastream.engine.journal;

import io.deltastream.engine.model.Event;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Memory-mapped, append-only journal of fixed-size records. Appends are plain stores into the page cache (no system
 * call per event); {@link #flush()} forces the mapped region to disk. The file is mapped in fixed segments, so it
 * grows without a pre-declared capacity, and truncated to its logical length on close.
 *
 * <p>Opening an existing journal recovers the append position by scanning for the first record whose sequence is not
 * {@code previous + 1} (an unwritten or torn record).
 */
public final class MappedJournal implements EventLog {
    static final int MAGIC = 0x44534A31; // "DSJ1"
    static final int VERSION = 1;
    static final int HEADER_SIZE = 64;
    static final long DEFAULT_SEGMENT = 64L << 20; // 64 MiB = 1,048,576 records

    private final Path path;
    private final FileChannel channel;
    private final long segmentSize;
    private MappedByteBuffer segment;
    private long segmentStart;
    private int positionInSegment;
    private long lastSeq;
    private long records;

    public static MappedJournal open(Path path) {
        return new MappedJournal(path, DEFAULT_SEGMENT);
    }

    public MappedJournal(Path path, long segmentSize) {
        if (segmentSize % JournalCodec.RECORD_SIZE != 0) {
            throw new IllegalArgumentException("segment size must be a multiple of the record size");
        }
        this.path = path;
        this.segmentSize = segmentSize;
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            boolean existed = Files.exists(path) && Files.size(path) >= HEADER_SIZE;
            this.channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            if (existed) {
                recover();
            } else {
                writeHeader();
                mapSegment(HEADER_SIZE);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void writeHeader() throws IOException {
        var header = java.nio.ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(MAGIC).putInt(VERSION).putInt(JournalCodec.RECORD_SIZE);
        header.rewind();
        channel.write(header, 0);
    }

    private void recover() throws IOException {
        JournalReader.Summary s = JournalReader.scan(path);
        this.lastSeq = s.lastSequence();
        this.records = s.records();
        long end = HEADER_SIZE + records * JournalCodec.RECORD_SIZE;
        mapSegment(end);
    }

    private void mapSegment(long start) throws IOException {
        if (segment != null) {
            segment.force();
        }
        segment = channel.map(FileChannel.MapMode.READ_WRITE, start, segmentSize);
        segment.order(ByteOrder.LITTLE_ENDIAN);
        segmentStart = start;
        positionInSegment = 0;
    }

    @Override
    public void append(Event e) {
        if (e.seq != lastSeq + 1) {
            throw new IllegalStateException("sequence gap: expected " + (lastSeq + 1) + " got " + e.seq);
        }
        if (positionInSegment + JournalCodec.RECORD_SIZE > segmentSize) {
            try {
                mapSegment(segmentStart + positionInSegment);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        JournalCodec.encode(segment, positionInSegment, e);
        positionInSegment += JournalCodec.RECORD_SIZE;
        lastSeq = e.seq;
        records++;
    }

    @Override
    public long lastSequence() {
        return lastSeq;
    }

    public long records() {
        return records;
    }

    public Path path() {
        return path;
    }

    @Override
    public void flush() {
        segment.force();
    }

    @Override
    public void close() {
        try {
            segment.force();
            segment = null;
            channel.truncate(HEADER_SIZE + records * JournalCodec.RECORD_SIZE);
            channel.close();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
