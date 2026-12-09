package a;

import b.B;
import c.C;

public class A extends B {
  final Object f;

  A() {
    f = new C();
  }
}
