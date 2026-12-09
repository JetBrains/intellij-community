package a;

import b.B;

public class A extends B {
  void foo() {}

  void bar() {
    foo();
  }
}
