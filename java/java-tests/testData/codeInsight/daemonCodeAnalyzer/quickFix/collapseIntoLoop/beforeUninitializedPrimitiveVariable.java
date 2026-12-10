// "Collapse into loop" "true-preview"
class X {
  int f(int i) {
    return i * 2;
  }

  void test() {
    int n;
    <selection>n = f(12);
    n = f(17);</selection>
    System.out.println(n);
  }
}