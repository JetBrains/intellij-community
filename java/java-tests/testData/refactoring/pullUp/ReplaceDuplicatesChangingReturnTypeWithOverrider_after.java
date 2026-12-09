class A {
    String foo() {
      return "x";
    }
}
class AImpl1 extends A {
}
class AImpl2 extends A {
  String bar() {
    String s = foo();
    return s;
  }
}
class AImpl3 extends AImpl1 {
  String foo() {
    return "y";
  }
}
