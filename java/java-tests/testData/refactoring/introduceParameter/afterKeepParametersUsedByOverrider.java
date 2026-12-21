abstract class Base {
  abstract int foo(int a, int b, int anObject);
}
class A extends Base {
  int foo(int a, int b, int anObject) {
    return anObject;
  }
}
class B extends Base {
  int foo(int a, int b, int anObject) {
    return a * b;
  }
}
