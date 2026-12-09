class A {}
class AImpl1 extends A {
  void f<caret>oo() {
    System.out.println("hello");
    System.out.println("hello");
    System.out.println("hello");
    System.out.println("hello");
  }
}
class D {
  void bar() {
    System.out.println("hello");
    System.out.println("hello");
    System.out.println("hello");
    System.out.println("hello");
  }
}
