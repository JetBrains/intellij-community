class Test {
  void foo(int n, int anObject) {
    System.out.println(anObject);
    if (n > 0) foo(n - 1, anObject);
  }
}
