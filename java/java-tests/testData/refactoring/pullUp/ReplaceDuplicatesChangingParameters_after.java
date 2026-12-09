class A {
    void foo(String... a) {
      System.out.println(a.length);
      System.out.println(a.length);
    }
}
class AImpl1 extends A {
}
class AImpl2 extends A {
  void bar(int[] x) {
    System.out.println(x.length);
    System.out.println(x.length);
  }
}
