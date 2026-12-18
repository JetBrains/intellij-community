package app.internal;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GreeterParamTest {
  @ParameterizedTest
  @ValueSource(strings = {"World", "JPMS"})
  void greets(String name) {
    Assertions.assertEquals("Hello, " + name, new Greeter().greet(name));
  }
}
