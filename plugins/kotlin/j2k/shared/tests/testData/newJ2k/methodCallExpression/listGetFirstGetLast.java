import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

public class Test {
    String list(List<String> list) {
        return list.getFirst() + list.getLast();
    }

    String arrayList(ArrayList<String> list) {
        return list.getFirst() + list.getLast();
    }

    String deque(Deque<String> deque) {
        return deque.getFirst() + deque.getLast();
    }
}
