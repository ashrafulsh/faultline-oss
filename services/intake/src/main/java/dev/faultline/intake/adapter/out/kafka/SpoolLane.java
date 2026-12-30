package dev.faultline.intake.adapter.out.kafka;

import dev.faultline.intake.application.SpoolPosition;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32C;
import org.jspecify.annotations.Nullable;

class SpoolLane implements AutoCloseable {

  static final int HEAD = 8;
  static final int LONGEST = 2 * 1024 * 1024;

  private static final int USUAL_READ = 1024 * 1024;
  private static final String ENDING = ".spool";

  record Batch(List<byte[]> records, List<byte[]> damaged, SpoolPosition next) {}

  private record Part(List<byte[]> records, List<byte[]> damaged, int read, int wholeEnd) {}

  private final Path folder;
  private final long fileBytes;
  private final SpoolRoom room;
  private final TreeMap<Long, Long> files = new TreeMap<>();
  private FileChannel tail;
  private long written;
  private long bytes;

  SpoolLane(Path folder, long fileBytes, SpoolRoom room, SpoolPosition stored) throws IOException {
    this.folder = Files.createDirectories(folder);
    this.fileBytes = fileBytes;
    this.room = room;
    try (DirectoryStream<Path> found = Files.newDirectoryStream(folder, "*" + ENDING)) {
      for (Path one : found) {
        String name = one.getFileName().toString();
        files.put(
            Long.parseLong(name.substring(0, name.length() - ENDING.length())), Files.size(one));
      }
    }
    boolean isBehind = files.isEmpty() || files.lastKey() < stored.file();
    long last = isBehind ? stored.file() + (stored.offset() == 0 ? 0 : 1) : files.lastKey();
    files.putIfAbsent(last, 0L);
    written = wholeEnd(last);
    files.put(last, written);
    tail = open(last);
    bytes = files.values().stream().mapToLong(Long::longValue).sum();
    room.holdsAlready(bytes);
  }

  static String name(long file) {
    return "%020d%s".formatted(file, ENDING);
  }

  synchronized boolean append(byte[] event) throws IOException {
    int size = HEAD + event.length;
    if (event.length == 0 || event.length > LONGEST) {
      return false;
    }
    if (written >= fileBytes && written == files.lastEntry().getValue()) {
      beginFile();
    }
    if (!room.take(size)) {
      return false;
    }
    ByteBuffer record = ByteBuffer.allocate(size);
    record.putInt(event.length).putInt(sum(event, 0, event.length)).put(event).flip();
    try {
      write(tail, record);
    } catch (IOException noRoom) {
      room.giveBack(size);
      cutTo(written);
      throw noRoom;
    }
    written += size;
    bytes += size;
    return true;
  }

  synchronized void sync() throws IOException {
    long synced = files.lastEntry().getValue();
    if (written == synced) {
      return;
    }
    try {
      force(tail);
    } catch (IOException broken) {
      forget(written - synced);
      written = synced;
      cutTo(synced);
      throw broken;
    }
    files.put(files.lastKey(), written);
  }

  private void cutTo(long end) throws IOException {
    tail.truncate(end).position(end);
  }

  void write(FileChannel file, ByteBuffer record) throws IOException {
    while (record.hasRemaining()) {
      file.write(record);
    }
  }

  void force(FileChannel file) throws IOException {
    file.force(false);
  }

  Batch read(SpoolPosition from, int most) throws IOException {
    SpoolPosition start;
    long end;
    synchronized (this) {
      start = unread(from);
      if (start == null) {
        return new Batch(List.of(), List.of(), from);
      }
      end = files.get(start.file());
    }
    long left = end - start.offset();
    Part part = part(start, (int) Math.min(left, USUAL_READ), left, most);
    if (part.read() == 0) {
      part = part(start, (int) Math.min(left, HEAD + LONGEST), left, most);
    }
    return new Batch(
        part.records(),
        part.damaged(),
        new SpoolPosition(start.file(), start.offset() + part.read()));
  }

  synchronized long left(SpoolPosition position) {
    long all =
        files.tailMap(position.file(), true).values().stream().mapToLong(Long::longValue).sum();
    return files.containsKey(position.file()) ? all - position.offset() : all;
  }

  synchronized boolean isReadTo(SpoolPosition position) {
    return left(position) == 0 && written == files.lastEntry().getValue();
  }

  synchronized void removeBefore(SpoolPosition position) throws IOException {
    if (unread(position) == null && written > 0 && written == files.lastEntry().getValue()) {
      beginFile();
    }
    SpoolPosition next = unread(position);
    long oldest = next == null ? files.lastKey() : next.file();
    for (Map.Entry<Long, Long> old : new TreeMap<>(files.headMap(oldest)).entrySet()) {
      Files.deleteIfExists(folder.resolve(name(old.getKey())));
      files.remove(old.getKey());
      forget(old.getValue());
    }
  }

  private void forget(long gone) {
    bytes -= gone;
    room.giveBack(gone);
  }

  synchronized long bytes() {
    return bytes;
  }

  @Override
  public synchronized void close() throws IOException {
    if (!tail.isOpen()) {
      return;
    }
    try {
      sync();
    } finally {
      tail.close();
      forget(bytes);
    }
  }

  synchronized void delete() throws IOException {
    close();
    for (long file : files.keySet()) {
      Files.deleteIfExists(folder.resolve(name(file)));
    }
    files.clear();
    Files.deleteIfExists(folder);
  }

  private @Nullable SpoolPosition unread(SpoolPosition position) {
    Long size = files.get(position.file());
    if (size != null && position.offset() < size) {
      return position;
    }
    return files.tailMap(position.file(), false).entrySet().stream()
        .filter(one -> one.getValue() > 0)
        .findFirst()
        .map(one -> new SpoolPosition(one.getKey(), 0))
        .orElse(null);
  }

  private void beginFile() throws IOException {
    long next = files.lastKey() + 1;
    FileChannel opened = open(next);
    tail.close();
    tail = opened;
    written = 0;
    files.put(next, 0L);
  }

  private FileChannel open(long file) throws IOException {
    FileChannel opened =
        FileChannel.open(
            folder.resolve(name(file)), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    long end = files.getOrDefault(file, 0L);
    opened.truncate(end).position(end);
    try (FileChannel names = FileChannel.open(folder, StandardOpenOption.READ)) {
      names.force(true);
    }
    return opened;
  }

  private long wholeEnd(long file) throws IOException {
    long size = files.get(file);
    long whole = 0;
    long at = 0;
    while (at < size) {
      long left = size - at;
      Part part =
          part(
              new SpoolPosition(file, at),
              (int) Math.min(left, HEAD + LONGEST),
              left,
              Integer.MAX_VALUE);
      whole = part.wholeEnd() == 0 ? whole : at + part.wholeEnd();
      at += part.read();
    }
    return whole;
  }

  private Part part(SpoolPosition start, int length, long left, int most) throws IOException {
    ByteBuffer content = ByteBuffer.allocate(length);
    try (FileChannel file =
        FileChannel.open(folder.resolve(name(start.file())), StandardOpenOption.READ)) {
      boolean isMore = true;
      while (isMore && content.hasRemaining()) {
        isMore = file.read(content, start.offset() + content.position()) >= 0;
      }
    }
    return split(content.array(), content.position(), content.position() == left, most);
  }

  private static Part split(byte[] content, int end, boolean isLast, int most) {
    ByteBuffer numbers = ByteBuffer.wrap(content, 0, end);
    List<byte[]> records = new ArrayList<>();
    List<byte[]> damaged = new ArrayList<>();
    int at = 0;
    int wholeEnd = 0;
    int bad = -1;
    int boundary = 0;
    while (at < end && records.size() < most) {
      int length = end - at < HEAD ? 0 : numbers.getInt(at);
      boolean isPlausible = length > 0 && length <= LONGEST;
      boolean isWhole = isPlausible && length <= end - at - HEAD;
      if (isWhole && numbers.getInt(at + Integer.BYTES) == sum(content, at + HEAD, length)) {
        if (bad >= 0) {
          damaged.add(Arrays.copyOfRange(content, bad, at));
          bad = -1;
        }
        records.add(Arrays.copyOfRange(content, at + HEAD, at + HEAD + length));
        at += HEAD + length;
        wholeEnd = at;
        boundary = at;
        continue;
      }
      boolean isCut = end - at < HEAD || isPlausible && !isWhole;
      if (isCut && !isLast) {
        break;
      }
      if (isWhole && at == boundary) {
        if (bad >= 0) {
          damaged.add(Arrays.copyOfRange(content, bad, at));
        }
        bad = at;
        boundary = at + HEAD + length;
        wholeEnd = boundary;
      }
      bad = bad < 0 ? at : bad;
      at++;
    }
    if (bad > 0 && !isLast) {
      return new Part(records, damaged, bad, wholeEnd);
    }
    if (bad >= 0) {
      damaged.add(Arrays.copyOfRange(content, bad, at));
    }
    return new Part(records, damaged, at, wholeEnd);
  }

  private static int sum(byte[] content, int from, int length) {
    CRC32C sum = new CRC32C();
    sum.update(length >>> 24);
    sum.update(length >>> 16);
    sum.update(length >>> 8);
    sum.update(length);
    sum.update(content, from, length);
    return (int) sum.getValue();
  }
}
