interface I<T> {
  void m(T t);
}
class B {
  <N> void n(){
    I<N> i = B::m
  }

    private static <N> void m(N i1) {
        //c1
        System.out.println(i1);//c2
        System.out.println(i1);
    }
}