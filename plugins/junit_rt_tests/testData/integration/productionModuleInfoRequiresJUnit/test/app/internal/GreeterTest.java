package app.internal;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

class GreeterTest {
  @Test
  void greets() {
    Assertions.assertEquals("Hello, World", new Greeter().greet("World"));
  }

  @ParameterizedTest
  @MethodSource("names")
  void greetsEach(String name) {
    Assertions.assertEquals("Hello, " + name, new Greeter().greet(name));
  }

  private static Stream<String> names() {
    return Stream.of("World", "JPMS");
  }
}
