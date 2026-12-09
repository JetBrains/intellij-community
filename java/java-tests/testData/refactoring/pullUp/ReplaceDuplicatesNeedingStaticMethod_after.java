class A {
    static void foo() {
      System.out.println("hello");
      System.out.println("hello");
      System.out.println("hello");
      System.out.println("hello");
    }
}
class AImpl1 extends A {
}
class AImpl2 extends A {
  static void bar() {
      foo();
  }
}
