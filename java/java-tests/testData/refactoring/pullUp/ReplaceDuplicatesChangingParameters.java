class A {}
class AImpl1 extends A {
  void f<caret>oo(String... a) {
    System.out.println(a.length);
    System.out.println(a.length);
  }
}
class AImpl2 extends A {
  void bar(int[] x) {
    System.out.println(x.length);
    System.out.println(x.length);
  }
}
