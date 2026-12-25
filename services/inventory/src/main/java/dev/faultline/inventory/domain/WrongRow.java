package dev.faultline.inventory.domain;

final class WrongRow extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final transient RowFault fault;

  WrongRow(String code, String column, String detail) {
    super(code, null, false, false);
    this.fault = new RowFault(code, column, detail);
  }

  RowFault fault() {
    return fault;
  }
}
