package a;

import b.B;

public class A extends B {
  final String f;

  A(String p) {
    f = p;
  }

  A(String q, int i) {
    f = q;
  }
}
