abstract class Base {
  abstract int foo(int a, int b);
}
class A extends Base {
  int foo(int a, int b) {
    return <selection>a + b</selection>;
  }
}
class B extends Base {
  int foo(int a, int b) {
    return a * b;
  }
}
