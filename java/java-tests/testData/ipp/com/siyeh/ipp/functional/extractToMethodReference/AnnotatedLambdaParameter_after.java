import java.util.function.Consumer;

class X {
    @interface AAA {}
  
    Consumer<Integer> c1 = X::<caret>accept;

    private static void accept(@AAA Integer i) {
        System.out.println(i);
    }
}