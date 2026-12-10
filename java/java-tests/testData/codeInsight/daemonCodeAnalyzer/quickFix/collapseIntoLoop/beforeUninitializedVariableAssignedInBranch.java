// "Collapse into loop" "true-preview"
class X {
  String f(int i) {
    return String.valueOf(i);
  }

  void test(boolean b) {
    String s;
    if (b) s = f(0);
    <selection>s = f(12);
    s = f(17);</selection>
    System.out.println(s);
  }
}