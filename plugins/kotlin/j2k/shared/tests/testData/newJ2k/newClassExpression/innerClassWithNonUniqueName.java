public class Outer {
    private final Listener myListener = new Listener();

    void start() {
        Listener listener = new Listener();
        listener.onEvent();
    }

    void handle() {
    }

    class Listener {
        void onEvent() {
            handle();
        }
    }
}
