import test.Threading;

public class Test {
    private boolean process() {
        return true;
    }

    public void run() {
        if (Threading.compute(() -> process())) {
            System.out.println();
        }
    }
}
