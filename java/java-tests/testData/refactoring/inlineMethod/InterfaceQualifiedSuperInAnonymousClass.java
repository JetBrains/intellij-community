interface I {
  default String foo() { return "I"; }
}

class C {
  String m() {
    I i = new I() {
      @Override
      public String foo() {
        return I.super.foo();
      }
    };
    return i.foo();
  }
}

class D {
  void run(C c) {
    String s = c.<caret>m();
    System.out.println(s);
  }
}
