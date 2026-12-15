class Test {
  void foo(int n, int... xs) {
    System.out.println(<selection>xs.length</selection>);
    if (n > 0) foo(n - 1, new int[0]);
  }
}
