package a;

import b.B;

public class A extends B {
  final String f;

  A() {
    f = "";
  }

  A(int x) {
    super(x);
    f = "";
  }
}
