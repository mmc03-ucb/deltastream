package io.deltastream.engine;

import io.deltastream.engine.journal.JournalCodec;
import io.deltastream.engine.journal.JournalReader;
import io.deltastream.engine.journal.MappedJournal;
import io.deltastream.engine.model.Event;
import io.deltastream.engine.model.ProductType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JournalTest {

    @TempDir
    Path dir;

    private static Event sample(long seq) {
        Event e = Event.bookTrade(seq * 10, 7, (int) seq % 13, ProductType.CFD, -seq, 1_000_000 + seq, 42, 20_000);
        e.seq = seq;
        return e;
    }

    @Test
    void roundTripsAcrossSegmentBoundaries() {
        Path p = dir.resolve("a.journal");
        // tiny segments force several remaps
        try (MappedJournal j = new MappedJournal(p, JournalCodec.RECORD_SIZE * 16L)) {
            for (long s = 1; s <= 1_000; s++) {
                j.append(sample(s));
            }
        }
        List<Event> read = new ArrayList<>();
        long n = JournalReader.forEach(p, e -> read.add(e.copy()));
        assertThat(n).isEqualTo(1_000);
        for (int i = 0; i < read.size(); i++) {
            Event expected = sample(i + 1);
            assertThat(read.get(i).toString()).isEqualTo(expected.toString());
        }
    }

    @Test
    void reopensAndContinuesAppending() throws Exception {
        Path p = dir.resolve("b.journal");
        try (MappedJournal j = MappedJournal.open(p)) {
            for (long s = 1; s <= 10; s++) {
                j.append(sample(s));
            }
        }
        assertThat(Files.size(p)).isEqualTo(64 + 10 * 64);
        try (MappedJournal j = MappedJournal.open(p)) {
            assertThat(j.lastSequence()).isEqualTo(10);
            j.append(sample(11));
            assertThatThrownBy(() -> j.append(sample(13))).hasMessageContaining("sequence gap");
        }
        assertThat(JournalReader.scan(p).records()).isEqualTo(11);
    }

    @Test
    void tornTrailingRecordIsIgnoredOnRecovery() throws Exception {
        Path p = dir.resolve("c.journal");
        try (MappedJournal j = MappedJournal.open(p)) {
            for (long s = 1; s <= 5; s++) {
                j.append(sample(s));
            }
        }
        // simulate a crash mid-write of record 6: payload written, sequence (commit marker) not
        try (RandomAccessFile raf = new RandomAccessFile(p.toFile(), "rw")) {
            raf.setLength(64 + 6 * 64);
            raf.seek(64 + 5 * 64 + 16);
            raf.writeLong(123456789L);
        }
        assertThat(JournalReader.scan(p).lastSequence()).isEqualTo(5);
        try (MappedJournal j = MappedJournal.open(p)) {
            j.append(sample(6));
        }
        assertThat(JournalReader.scan(p).records()).isEqualTo(6);
    }

    @Test
    void rejectsForeignFiles() throws Exception {
        Path p = dir.resolve("d.journal");
        Files.write(p, new byte[128]);
        assertThatThrownBy(() -> JournalReader.scan(p)).hasMessageContaining("not a deltastream journal");
    }
}
