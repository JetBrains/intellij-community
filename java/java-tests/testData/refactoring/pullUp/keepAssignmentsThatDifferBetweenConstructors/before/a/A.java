package a;

import b.B;

public class A extends B {
  final String f;
  final String foo;

  A(String fi, String foo) {
    this.foo = foo;
    if (fi == this.foo) {
      f = foo;
    } else {
      f = "";
    }
  }

  A(String f) {
    this.f = f;
    foo = "";
  }
}
