package a;

import b.B;

public class A extends B {

    @Override
    protected String make() {
    return "";
  }

  A() {
    f = make();
  }
}
