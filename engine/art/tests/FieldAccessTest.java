// Invoke through reflection so ART calls the compiled getter, even if a direct call would inline.
public class FieldAccessTest {
    static final class Box {
        int value;
        Box(int value) { this.value = value; }
        int read() { return value; }
        void write(int value) { this.value = value; }
    }
    static final class Ref {
        Object value;
        Ref(Object value) { this.value = value; }
        Object read() { return value; }
        void write(Object value) { this.value = value; }
    }
    public static void main(String[] args) throws Exception {
        java.lang.reflect.Method get = Box.class.getDeclaredMethod("read");
        java.lang.reflect.Method set = Box.class.getDeclaredMethod("write", int.class);
        java.lang.reflect.Method read = Ref.class.getDeclaredMethod("read");
        java.lang.reflect.Method write = Ref.class.getDeclaredMethod("write", Object.class);
        for (int i = 0; i < 50000; i++) {
            Box box = new Box(i);
            if ((int) get.invoke(box) != i) throw new AssertionError("getter");
            set.invoke(box, ~i);
            if (box.value != ~i) throw new AssertionError("setter");
            Ref ref = new Ref(box);
            if (read.invoke(ref) != box) throw new AssertionError("reference getter");
            Object next = i % 2 == 0 ? null : ref;
            write.invoke(ref, next);
            if (ref.value != next) throw new AssertionError("reference setter");
        }
        System.out.println("FieldAccessTest passed");
    }
}
