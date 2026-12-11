public class Test {
    private Runnable myResetRunnable;

    void schedule() {
        if (myResetRunnable == null) {
            myResetRunnable = () -> reset();
        }
        myResetRunnable.run();
    }

    private void reset() {
    }
}
