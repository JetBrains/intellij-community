interface I {
  default String foo() { return "I"; }
}

class C implements I {
  String m() {
    return I.super.foo();
  }

  class Inner {
    void run() {
      String s = <caret>m();
      System.out.println(s);
    }
  }
}
