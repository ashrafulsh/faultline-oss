package dev.faultline.simnet;

record Port(int number, long megabits, long firstOctets, long inPerSecond, long outPerSecond) {

  private static final long OCTETS_PER_MEGABIT = 125_000;
  private static final long FIRST_OCTETS = 1L << 40;

  static Port of(Role role, String serial, int number) {
    long megabits = role.megabits(number);
    Lot lot = new Lot(serial + '/' + number);
    long hundredth = megabits * OCTETS_PER_MEGABIT / 100;
    return new Port(
        number,
        megabits,
        lot.below("first", FIRST_OCTETS),
        hundredth * (5 + lot.below("in", 45)),
        hundredth * (5 + lot.below("out", 45)));
  }

  String name() {
    return "if" + number;
  }

  boolean is(Integer wanted) {
    return wanted != null && wanted == number;
  }

  Port withSpeed(long changed) {
    return new Port(number, changed, firstOctets, inPerSecond, outPerSecond);
  }

  long perSecond(int percent) {
    return megabits * OCTETS_PER_MEGABIT / 100 * percent;
  }
}
