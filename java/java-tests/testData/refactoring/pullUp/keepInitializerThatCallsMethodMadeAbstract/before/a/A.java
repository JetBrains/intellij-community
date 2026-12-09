package a;

import b.B;

public class A extends B {
  final String f;

  protected String make() {
    return "";
  }

  A() {
    f = make();
  }
}
