class A {
  int field;
}

class B extends A {
  int field;

  int foo() {
    int x = super.field;
    return x;
  }

  static void err(B b) {
    b.fo<caret>o();
  }
}
