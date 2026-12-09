package a;

import b.B;

public class A {
  void test() {
    class Local extends B {
      void foo() {}
    }
  }
}
