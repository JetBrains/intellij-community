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
class AImpl3 extends AImpl1 {
  Object foo() {
    return "y";
  }
}
