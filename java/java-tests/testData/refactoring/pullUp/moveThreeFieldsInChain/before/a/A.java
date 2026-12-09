package a;

import b.B;

public class A extends B {
  final String f1;
  final String f2;
  final String f3;

  A() {
    f1 = "";
    f2 = f1 + "x";
    f3 = f2 + "y";
  }
}
