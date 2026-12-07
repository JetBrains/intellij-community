public class Test {
  static class A {
    public String m() {
      Runnable r = new Runnable() {
        public void run() {
          System.out.println(A.super.toString() != null);
        }
      };
      r.run();
      return "done";
    }
  }

  static class B {
    void run() {
      A a = new A();
      String s = a.<caret>m();
      System.out.println(s);
    }
  }
}
