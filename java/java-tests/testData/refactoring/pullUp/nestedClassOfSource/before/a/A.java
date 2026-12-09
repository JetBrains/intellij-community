package a;

import b.B;

public class A extends B {
  public static class Nested {
  }

  public Nested create() {
    return new Nested();
  }
}
