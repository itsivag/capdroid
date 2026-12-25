package life;

import android.os.Bundle;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;

/** The same as seen through androidx, which most apps use. */
public final class X extends FragmentActivity {
    public static final class Model extends ViewModel {
        int number;
        @Override protected void onCleared() { Trace.add("model.cleared"); }
    }
    private static final LifecycleEventObserver LOG = (owner, event) -> Trace.add((owner instanceof X ? "X." : "process.") + event.name().substring(3).toLowerCase());

    final ActivityResultLauncher<android.content.Intent> ask = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
            it -> Trace.add("X.result" + it.getResultCode() + it.getData().getStringExtra("r")));
    int kept;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        synchronized (Trace.alive) { Trace.alive.add(this); }
        Bundle mine = getSavedStateRegistry().consumeRestoredStateForKey("mine");
        if (mine != null) kept = mine.getInt("kept");
        getSavedStateRegistry().registerSavedStateProvider("mine", () -> { Bundle b = new Bundle(); b.putInt("kept", kept); return b; });
        getLifecycle().addObserver(LOG);
        setContentView(new android.view.View(this));
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        synchronized (Trace.alive) { Trace.alive.remove(this); }
    }

    private Model model() { return new ViewModelProvider(this).get(Model.class); }
    private static X x() { return (X) Trace.find("X"); }
    private static String others(String all) { return all.replaceAll("(A|R|App)\\.\\S+ ?", "").trim(); }

    private static void same(String name, String expected, Trace.Work work) throws Exception {
        Cases.settle();
        work.run();
        String got = others(Cases.settle());
        if (got.isEmpty()) { Thread.sleep(300); got = others(Cases.settle()); }
        Trace.same(name, expected, got);
    }

    /** The stack is A. */
    public static void cases() throws Exception {
        LifecycleOwner process = ProcessLifecycleOwner.get();
        Trace.same("androidx: the process", Lifecycle.State.RESUMED, process.getLifecycle().getCurrentState());
        Trace.onMain(() -> process.getLifecycle().addObserver(LOG));
        same("X starts", "X.create X.start X.resume", () -> Trace.onMain(() -> Trace.find("A").startActivity(new android.content.Intent(Trace.app, X.class))));
        same("Activity Result API", "X.pause X.stop X.start X.result-1hello X.resume", () -> { Trace.onMain(() -> x().ask.launch(new android.content.Intent(Trace.app, Acts.R.class))); Trace.until(() -> Trace.has("R") && Cases.act("R").focus, 3000); Cases.finish("R").run(); });
        Trace.onMain(() -> { x().kept = 9; x().model().number = 11; });
        same("rotation", "X.pause X.stop X.destroy X.create X.start X.resume", Cases.rotate("90"));
        Trace.same("  saved state and view model", "9 11", x().kept + " " + x().model().number);
        Cases.rotate("0").run();
        Cases.settle();
        if (Cases.bridge) {
            Cases.home().run();
            Thread.sleep(900); // the process waits for 700 ms, it may only be a rotation
            Trace.same("home", "X.pause X.stop process.pause process.stop", others(Cases.settle()));
            Trace.same("  states", "CREATED CREATED", x().getLifecycle().getCurrentState() + " " + process.getLifecycle().getCurrentState());
            same("in front again", "process.start X.start process.resume X.resume", Cases.show());
        }
        same("X ends", "X.pause X.stop X.destroy model.cleared", () -> Trace.onMain(() -> x().finish()));
        Trace.onMain(() -> process.getLifecycle().removeObserver(LOG));
        Cases.settle();
    }
}
