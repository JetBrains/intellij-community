package ppp;

public sealed interface Shape permits Kind, Dot {
  private void hidden() {
  }
}

enum Kind implements Shape {
  A {
    private int hidden;

    int code() {
      return 1;
    }
  },
  B {
    private int hidden;

    int code() {
      return new Nested().code;
    }

    class Nested {
      int code = 2;
    }
  };

  private int hidden;

  abstract int code();
}

record Dot() implements Shape {
  private static int hidden;
}
