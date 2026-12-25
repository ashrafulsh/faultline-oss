package dev.faultline.platform.web;

import java.math.BigDecimal;
import java.util.function.Function;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;
import tools.jackson.databind.module.SimpleModule;

final class WholeNumbers extends SimpleModule {

  private static final long serialVersionUID = 1L;

  WholeNumbers() {
    super("whole-numbers");
    addDeserializer(Integer.class, new Whole<>(Integer.class, BigDecimal::intValueExact));
    addDeserializer(Long.class, new Whole<>(Long.class, BigDecimal::longValueExact));
  }

  private static final class Whole<T> extends StdScalarDeserializer<T> {

    private final Class<T> type;
    private final Function<BigDecimal, T> exact;

    Whole(Class<T> type, Function<BigDecimal, T> exact) {
      super(type);
      this.type = type;
      this.exact = exact;
    }

    @Override
    public T deserialize(JsonParser parser, DeserializationContext context) {
      if (!parser.currentToken().isNumeric()) {
        return type.cast(context.handleUnexpectedToken(getValueType(context), parser));
      }
      BigDecimal value = parser.getDecimalValue();
      try {
        return exact.apply(value);
      } catch (ArithmeticException notWhole) {
        return type.cast(context.handleWeirdNumberValue(type, value, "not a whole number"));
      }
    }
  }
}
