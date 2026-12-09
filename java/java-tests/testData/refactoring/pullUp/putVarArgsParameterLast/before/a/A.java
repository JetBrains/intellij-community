package a;

import b.B;

public class A extends B {
  final String f;
  final String g;

  A(String a, String... rest) {
    f = rest[0];
    g = a;
  }
}
