// "Collapse into loop" "true-preview"
class X {
  String f(int i) {
    return String.valueOf(i);
  }

  void test() {
    String s;
    s = f(0);
      for (int i : new int[]{12, 17}) {
          s = f(i);
      }
      System.out.println(s);
  }
}