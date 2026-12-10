// "Collapse into loop" "true-preview"
class X {
  int f(int i) {
    return i * 2;
  }

  void test() {
    int n = 0;
      for (int i : new int[]{12, 17}) {
          n = f(i);
      }
      System.out.println(n);
  }
}