class A {}
class AImpl1 extends A {
  Object f<caret>oo() {
    return "x";
  }
}
class AImpl2 extends A {
  String bar() {
    String s = "x";
    return s;
  }
}
class AImpl4 extends A {
  Object foo() {
    return "z";
  }
}
