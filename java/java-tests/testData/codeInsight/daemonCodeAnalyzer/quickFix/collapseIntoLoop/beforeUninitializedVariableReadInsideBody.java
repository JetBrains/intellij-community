// "Collapse into loop" "true-preview"
class X {
  String f(int i) {
    return String.valueOf(i);
  }

  void test() {
    String s;
    <selection>s = f(12);
    System.out.println(s);
    s = f(17);
    System.out.println(s);</selection>
  }
}