// "Collapse into loop" "true-preview"
class X {
  String[] parse(String s) {
    return s.split(",");
  }

  void test() {
    String[] row;
    <caret>row = parse("a,b");
    row = parse("a,b");
    System.out.println(row[0]);
  }
}