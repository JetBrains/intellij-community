// "Collapse into loop" "true-preview"
class X {
  String[] parse(String s) {
    return s.split(",");
  }

  void test() {
    String[] row = null;
      for (int i = 0; i < 2; i++) {
          row = parse("a,b");
      }
      System.out.println(row[0]);
  }
}