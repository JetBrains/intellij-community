package app.internal;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class GreeterTest {
  @Test
  void greets() {
    Assertions.assertEquals("Hello, World", new Greeter().greet("World"));
  }
}
