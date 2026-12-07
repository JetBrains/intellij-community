public class Test {
  static class Base {
    int field;
  }

  static class A extends Base {
    public int m() {
      Runnable r = new Runnable() {
        public void run() {
          System.out.println(A.super.field);
        }
      };
      r.run();
      return 0;
    }
  }

  static class B {
    void run() {
      A a = new A();
      int s = a.<caret>m();
    }
  }
}
