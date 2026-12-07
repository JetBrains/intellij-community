interface I {
  void m(int i);
}
class B {
  void m(int i) {}
  {
    I i = B::m2;
  }

    private static void m2(int i1) {
        System.out.println(i1 + "");
    }
}