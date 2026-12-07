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

    class Inner extends A {
      void run() {
        String s = <caret>m();
        System.out.println(s);
      }
    }
  }
}
