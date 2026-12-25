package dev.faultline.inventory.domain;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class CsvText {

  private static final int END = -1;
  private static final char BYTE_ORDER_MARK = '\uFEFF';

  private final String text;
  private int at;
  private int rows;

  private CsvText(String text) {
    this.text = text;
  }

  static List<List<String>> records(byte[] content) {
    CsvText file = new CsvText(decoded(content));
    List<List<String>> records = new ArrayList<>();
    while (file.at < file.text.length()) {
      records.add(file.record());
      file.rows++;
      if (records.size() > ImportFile.MOST_ROWS + 1) {
        throw new UnreadableFile("The file may have " + ImportFile.MOST_ROWS + " rows at most.");
      }
    }
    return records;
  }

  private static String decoded(byte[] content) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
      return !text.isEmpty() && text.charAt(0) == BYTE_ORDER_MARK ? text.substring(1) : text;
    } catch (CharacterCodingException other) {
      throw new UnreadableFile("The file must be text in UTF-8.");
    }
  }

  private List<String> record() {
    List<String> cells = new ArrayList<>();
    while (true) {
      String cell = cell();
      if (cells.size() <= ImportFile.COLUMNS.size()) {
        cells.add(cell);
      }
      int next = next();
      if (next == ',') {
        continue;
      }
      if (next == '\r' && at < text.length() && text.charAt(at) == '\n') {
        at++;
      }
      if (next != END && next != '\n' && next != '\r') {
        throw new UnreadableFile(
            "Row " + (rows + 1) + ": after a closing quote comes a comma or a new line.");
      }
      return cells;
    }
  }

  private String cell() {
    if (at < text.length() && text.charAt(at) == '"') {
      return quoted();
    }
    int start = at;
    while (at < text.length() && ",\r\n".indexOf(text.charAt(at)) < 0) {
      at++;
    }
    return text.substring(start, at);
  }

  private String quoted() {
    StringBuilder cell = new StringBuilder();
    at++;
    while (true) {
      int quote = text.indexOf('"', at);
      if (quote < 0) {
        throw new UnreadableFile("Row " + (rows + 1) + ": a quoted cell has no closing quote.");
      }
      cell.append(text, at, quote);
      at = quote + 1;
      if (at == text.length() || text.charAt(at) != '"') {
        return cell.toString();
      }
      cell.append('"');
      at++;
    }
  }

  private int next() {
    return at < text.length() ? text.charAt(at++) : END;
  }
}
