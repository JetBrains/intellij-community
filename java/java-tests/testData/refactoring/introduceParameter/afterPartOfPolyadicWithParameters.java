class Test {
  void foo(int a, int b, int c, int anObject) {
    System.out.println(anObject + c);
  }

  void bar() {
    foo(1, 2, 3, 1 + 2);
  }
}
