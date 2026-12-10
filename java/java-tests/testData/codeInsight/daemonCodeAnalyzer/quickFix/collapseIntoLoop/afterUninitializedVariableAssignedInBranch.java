// "Collapse into loop" "true-preview"
class X {
  String f(int i) {
    return String.valueOf(i);
  }

  void test(boolean b) {
    String s = null;
    if (b) s = f(0);
      for (int i : new int[]{12, 17}) {
          s = f(i);
      }
      System.out.println(s);
  }
}