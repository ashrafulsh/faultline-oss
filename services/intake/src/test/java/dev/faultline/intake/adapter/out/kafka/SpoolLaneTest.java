package dev.faultline.intake.adapter.out.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.faultline.intake.adapter.out.kafka.SpoolLane.Batch;
import dev.faultline.intake.application.SpoolPosition;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpoolLaneTest {

  private static final long MANY = 1L << 30;

  @TempDir private Path folder;

  @Test
  void whatWasAppendedIsReadInTheSameOrderAcrossFiles() throws IOException {
    List<String> events = events(1_000);
    try (SpoolLane lane = lane(4_096, MANY)) {
      append(lane, events);

      assertThat(all(lane, SpoolPosition.START)).isEqualTo(events);
      assertThat(files()).hasSizeGreaterThan(10);
    }
  }

  @Test
  void readingGoesOnAtThePositionAfterARestart() throws IOException {
    List<String> events = events(100);
    SpoolPosition half;
    try (SpoolLane lane = lane(1_000, MANY)) {
      append(lane, events);
      half = behind(lane, 40);
    }
    try (SpoolLane lane = new SpoolLane(folder, 1_000, room(MANY), half)) {
      append(lane, List.of("later"));

      List<String> rest = all(lane, half);

      assertThat(rest).hasSize(61).startsWith(events.get(40)).endsWith("later");
    }
  }

  @Test
  void readPartsAreRemovedAndTheRestStaysReadable() throws IOException {
    List<String> events = events(200);
    try (SpoolLane lane = lane(1_000, MANY)) {
      append(lane, events);
      long before = lane.bytes();
      SpoolPosition half = behind(lane, 100);

      lane.removeBefore(half);

      assertThat(lane.bytes()).isLessThan(before);
      long onTheDisk = 0;
      for (Path file : files()) {
        onTheDisk += Files.size(file);
      }
      assertThat(onTheDisk).isEqualTo(lane.bytes());
      assertThat(all(lane, half)).isEqualTo(events.subList(100, 200));
    }
  }

  @Test
  void aLaneThatWasReadToItsEndHoldsNothingAndGoesOn() throws IOException {
    try (SpoolLane lane = lane(MANY, MANY)) {
      append(lane, events(50));
      SpoolPosition end = lane.read(SpoolPosition.START, 50).next();
      assertThat(lane.left(end)).isZero();

      lane.removeBefore(end);

      assertThat(lane.bytes()).isZero();
      assertThat(lane.left(end)).isZero();
      append(lane, List.of("next"));
      assertThat(lane.left(end)).isPositive();
      assertThat(all(lane, end)).containsExactly("next");
    }
  }

  @Test
  void aFolderThatWasEmptiedStartsBehindTheStoredPosition() throws IOException {
    SpoolPosition stored = new SpoolPosition(7, 900);
    try (SpoolLane lane = new SpoolLane(folder, 1_000, room(MANY), stored)) {
      append(lane, List.of("new"));

      assertThat(all(lane, stored)).containsExactly("new");
    }
  }

  @Test
  void aFullLaneTakesNothingUntilRoomIsMade() throws IOException {
    try (SpoolLane lane = lane(200, 1_000)) {
      List<String> events = events(100);
      int taken = 0;
      while (lane.append(bytes(events.get(taken)))) {
        lane.sync();
        taken++;
      }

      assertThat(taken).isBetween(10, 99);
      assertThat(lane.bytes()).isLessThanOrEqualTo(1_000);
      assertThat(all(lane, SpoolPosition.START)).isEqualTo(events.subList(0, taken));
      lane.removeBefore(lane.read(SpoolPosition.START, taken).next());
      assertThat(lane.append(bytes("again"))).isTrue();
    }
  }

  @Test
  void anEventAboveTheLongestIsRefused() throws IOException {
    try (SpoolLane lane = lane(MANY, MANY)) {
      assertThat(lane.append(new byte[SpoolLane.LONGEST + 1])).isFalse();
      assertThat(lane.append(longest())).isTrue();
      assertThat(lane.append(bytes("behind"))).isTrue();
      lane.sync();

      Batch batch = lane.read(SpoolPosition.START, 10);
      assertThat(batch.records().getFirst()).hasSize(SpoolLane.LONGEST);
      assertThat(all(lane, batch.next()).size() + batch.records().size()).isEqualTo(2);
    }
  }

  @Test
  void f10T06_oneFlippedByteCostsOneEvent() throws IOException {
    List<String> events = events(60);
    Random dice = new Random(10);
    for (int round = 0; round < 300; round++) {
      Files.deleteIfExists(folder.resolve(SpoolLane.name(0)));
      try (SpoolLane lane = lane(MANY, MANY)) {
        appendAtOnce(lane, events);
      }
      byte[] file = Files.readAllBytes(folder.resolve(SpoolLane.name(0)));
      int broken = dice.nextInt(59);
      int start = IntStream.range(0, broken).map(i -> SpoolLane.HEAD + size(events.get(i))).sum();
      int at = start + dice.nextInt(SpoolLane.HEAD + size(events.get(broken)));
      file[at] ^= (byte) (1 << dice.nextInt(8));
      Files.write(folder.resolve(SpoolLane.name(0)), file);
      List<String> left = new ArrayList<>(events);
      left.remove(broken);

      try (SpoolLane lane = lane(MANY, MANY)) {
        Batch batch = lane.read(SpoolPosition.START, 100);

        assertThat(batch.damaged()).hasSize(1);
        assertThat(texts(batch)).isEqualTo(left);
        assertThat(lane.left(batch.next())).isZero();
      }
    }
  }

  @Test
  void f10T06_eachOfTheDamagedNeighboursIsCounted() throws IOException {
    List<String> events = events(20);
    int[] starts = new int[21];
    for (int i = 0; i < 20; i++) {
      starts[i + 1] = starts[i] + SpoolLane.HEAD + size(events.get(i));
    }
    for (int first : new int[] {0, 7, 17}) {
      Files.deleteIfExists(folder.resolve(SpoolLane.name(0)));
      try (SpoolLane lane = lane(MANY, MANY)) {
        appendAtOnce(lane, events);
      }
      byte[] file = Files.readAllBytes(folder.resolve(SpoolLane.name(0)));
      for (int broken = first; broken < first + 3; broken++) {
        file[starts[broken] + SpoolLane.HEAD + 4] ^= 1;
      }
      Files.write(folder.resolve(SpoolLane.name(0)), file);
      List<String> left = new ArrayList<>(events);
      left.subList(first, first + 3).clear();
      left.add("next");

      try (SpoolLane lane = lane(MANY, MANY)) {
        append(lane, List.of("next"));
        Batch batch = lane.read(SpoolPosition.START, 100);

        assertThat(batch.damaged()).hasSize(3);
        assertThat(texts(batch)).isEqualTo(left);
      }
    }
  }

  @Test
  void aTornEndIsCutAndTheLaneGoesOn() throws IOException {
    List<String> events = events(20);
    try (SpoolLane lane = lane(MANY, MANY)) {
      appendAtOnce(lane, events);
    }
    Path file = folder.resolve(SpoolLane.name(0));
    byte[] whole = Files.readAllBytes(file);
    int last = SpoolLane.HEAD + size(events.getLast());
    for (int lost = 1; lost < last; lost++) {
      Files.write(file, Arrays.copyOf(whole, whole.length - lost));

      try (SpoolLane lane = lane(MANY, MANY)) {
        append(lane, List.of("next"));
        Batch batch = lane.read(SpoolPosition.START, 100);

        assertThat(batch.damaged()).isEmpty();
        assertThat(texts(batch)).hasSize(20).endsWith("next");
      }
    }
  }

  @Test
  void f10T06_damageAtTheEdgeOfAReadCostsNoOtherEvent() throws IOException {
    List<String> events = IntStream.range(0, 60).mapToObj(i -> i + "b".repeat(70_000)).toList();
    int size = SpoolLane.HEAD + size(events.get(20));
    for (int broken = 10; broken < 40; broken++) {
      Files.deleteIfExists(folder.resolve(SpoolLane.name(0)));
      try (SpoolLane lane = lane(MANY, MANY)) {
        appendAtOnce(lane, events);
      }
      byte[] file = Files.readAllBytes(folder.resolve(SpoolLane.name(0)));
      file[10 * (size - 1) + (broken - 10) * size + broken] ^= 1;
      Files.write(folder.resolve(SpoolLane.name(0)), file);
      List<String> left = new ArrayList<>(events);
      left.remove(broken);
      List<String> found = new ArrayList<>();
      int damaged = 0;

      try (SpoolLane lane = lane(MANY, MANY)) {
        SpoolPosition next = SpoolPosition.START;
        while (lane.left(next) > 0) {
          Batch batch = lane.read(next, 100);
          found.addAll(texts(batch));
          damaged += batch.damaged().size();
          next = batch.next();
        }
      }

      assertThat(found).isEqualTo(left);
      assertThat(damaged).isEqualTo(1);
    }
  }

  @Test
  void onlySyncedEventsCanBeRead() throws IOException {
    try (SpoolLane lane = lane(MANY, MANY)) {
      append(lane, List.of("first"));
      lane.append(bytes("second"));

      assertThat(texts(lane.read(SpoolPosition.START, 10))).containsExactly("first");
      SpoolPosition next = lane.read(SpoolPosition.START, 10).next();
      assertThat(lane.left(next)).isZero();

      lane.sync();

      assertThat(texts(lane.read(next, 10))).containsExactly("second");
    }
  }

  @Test
  void aFailedSyncTakesItsEventsBackAndNoOthers() throws IOException {
    boolean[] isBroken = {false};
    try (SpoolLane lane =
        new SpoolLane(folder, MANY, room(MANY), SpoolPosition.START) {
          @Override
          void force(FileChannel file) throws IOException {
            if (isBroken[0]) {
              throw new IOException("no disk");
            }
            super.force(file);
          }
        }) {
      append(lane, List.of("first"));
      long before = lane.bytes();
      lane.append(bytes("never stored"));
      isBroken[0] = true;

      assertThatThrownBy(lane::sync).isInstanceOf(IOException.class);

      isBroken[0] = false;
      assertThat(lane.bytes()).isEqualTo(before);
      append(lane, List.of("later"));
      assertThat(all(lane, SpoolPosition.START)).containsExactly("first", "later");
    }
  }

  @Test
  void anEventThatWasWrittenInPartLeavesNothingBehind() throws IOException {
    boolean[] isFull = {false};
    SpoolRoom room = room(MANY);
    try (SpoolLane lane =
        new SpoolLane(folder, MANY, room, SpoolPosition.START) {
          @Override
          void write(FileChannel file, ByteBuffer record) throws IOException {
            if (isFull[0]) {
              super.write(file, record.limit(record.limit() / 2));
              throw new IOException("no space left");
            }
            super.write(file, record);
          }
        }) {
      append(lane, List.of("first"));
      isFull[0] = true;

      assertThatThrownBy(() -> lane.append(bytes("does not fit"))).isInstanceOf(IOException.class);

      isFull[0] = false;
      assertThat(room.used()).isEqualTo(lane.bytes());
      append(lane, List.of("later"));
      assertThat(all(lane, SpoolPosition.START)).containsExactly("first", "later");
    }
  }

  private static SpoolPosition behind(SpoolLane lane, int events) throws IOException {
    SpoolPosition next = SpoolPosition.START;
    int read = 0;
    while (read < events) {
      Batch batch = lane.read(next, events - read);
      read += batch.records().size();
      next = batch.next();
    }
    return next;
  }

  private SpoolLane lane(long fileBytes, long mostBytes) throws IOException {
    return new SpoolLane(folder, fileBytes, room(mostBytes), SpoolPosition.START);
  }

  private List<Path> files() throws IOException {
    try (var found = Files.list(folder)) {
      return found.toList();
    }
  }

  private static byte[] longest() {
    byte[] most = new byte[SpoolLane.LONGEST];
    Arrays.fill(most, (byte) 'x');
    return most;
  }

  private static void append(SpoolLane lane, List<String> events) throws IOException {
    for (String event : events) {
      assertThat(lane.append(bytes(event))).isTrue();
      lane.sync();
    }
  }

  private static void appendAtOnce(SpoolLane lane, List<String> events) throws IOException {
    for (String event : events) {
      assertThat(lane.append(bytes(event))).isTrue();
    }
    lane.sync();
  }

  private static List<String> all(SpoolLane lane, SpoolPosition from) throws IOException {
    List<String> found = new ArrayList<>();
    SpoolPosition next = from;
    while (lane.left(next) > 0) {
      Batch batch = lane.read(next, 37);
      assertThat(batch.damaged()).isEmpty();
      found.addAll(texts(batch));
      next = batch.next();
    }
    return found;
  }

  private static List<String> texts(Batch batch) {
    return batch.records().stream().map(one -> new String(one, StandardCharsets.UTF_8)).toList();
  }

  private static List<String> events(int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> "{\"number\":%d,\"text\":\"%s\"}".formatted(i, "a".repeat(i % 40)))
        .toList();
  }

  private static int size(String event) {
    return bytes(event).length;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static SpoolRoom room(long most) {
    return new SpoolRoom(most, null);
  }

  @Test
  void lanesShareTheirRoomAndLeaveTheRestToOthers() throws IOException {
    SpoolRoom all = new SpoolRoom(1_000, null);
    SpoolRoom some = new SpoolRoom(500, all);
    try (SpoolLane one = new SpoolLane(folder.resolve("one"), MANY, some, SpoolPosition.START);
        SpoolLane two = new SpoolLane(folder.resolve("two"), MANY, some, SpoolPosition.START);
        SpoolLane common = new SpoolLane(folder, MANY, all, SpoolPosition.START)) {
      byte[] event = new byte[300 - SpoolLane.HEAD];
      assertThat(one.append(event)).isTrue();
      assertThat(two.append(event)).isFalse();
      assertThat(common.append(event)).isTrue();
      assertThat(common.append(event)).isTrue();
      assertThat(common.append(event)).isFalse();
      one.delete();
      assertThat(all.used()).isEqualTo(600);
      assertThat(two.append(event)).isTrue();
    }
    assertThat(all.used()).isZero();
    assertThat(folder.resolve("one")).doesNotExist();
  }

  @Test
  void aDeletedLaneGoesOnBehindItsStoredPosition() throws IOException {
    SpoolPosition end;
    try (SpoolLane lane = lane(MANY, MANY)) {
      append(lane, events(3));
      end = lane.read(SpoolPosition.START, 3).next();
      lane.delete();
    }
    try (SpoolLane lane = new SpoolLane(folder, MANY, room(MANY), end)) {
      append(lane, List.of("later"));

      assertThat(all(lane, end)).containsExactly("later");
    }
  }
}
