import java.util.function.Consumer;
import java.lang.annotation.*;

class X {
    @Target(ElementType.PARAMETER)
    @interface AAA {}
  
    Consumer<Integer[]> c1 = X::<caret>accept;

    private static void accept(@AAA Integer[] i) {
        System.out.println(i);
    }
}