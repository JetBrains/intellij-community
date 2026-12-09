package a;

import b.B;

public class A extends B {
  final int g = 1;
  final int f;

  A() {
    f = g + 1;
  }
}
