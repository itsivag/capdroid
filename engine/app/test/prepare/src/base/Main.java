package base;

/** Uses a class of the other part, which extends one of this part. */
public class Main extends android.app.Activity {
    public static class Word {
        public String say() { return "base"; }
    }

    @Override protected void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        String said;
        try {
            said = ((Word) Class.forName("more.More").getDeclaredConstructor().newInstance()).say();
        } catch (ReflectiveOperationException e) {
            said = e.toString();
        }
        android.util.Log.i("PREPARE", "said " + said);
    }
}
