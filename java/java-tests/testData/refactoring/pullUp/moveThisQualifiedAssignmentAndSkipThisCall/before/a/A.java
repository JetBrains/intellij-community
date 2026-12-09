package a;

import b.B;

public class A extends B {
  final String f;

  A() {
    this("");
  }

  A(String s) {
    this.f = s;
  }
}
