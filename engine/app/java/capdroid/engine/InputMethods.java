package capdroid.engine;

import android.app.IServiceConnection;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;
import android.view.View;
import android.view.ViewRootImpl;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ImeTracker;
import android.view.inputmethod.InputBinding;
import android.view.inputmethod.InputMethod;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodSubtype;
import com.android.internal.inputmethod.IInputMethod;
import com.android.internal.inputmethod.IInputMethodClient;
import com.android.internal.inputmethod.IInputMethodPrivilegedOperations;
import com.android.internal.inputmethod.IInputMethodSession;
import com.android.internal.inputmethod.IInputMethodSessionCallback;
import com.android.internal.inputmethod.IRemoteComputerControlInputConnection;
import com.android.internal.inputmethod.IRemoteInputConnection;
import com.android.internal.inputmethod.InputBindResult;
import com.android.internal.inputmethod.InputConnectionCommandHeader;
import com.android.internal.inputmethod.StartInputFlags;
import com.android.internal.inputmethod.StartInputReason;
import com.android.internal.infra.AndroidFuture;
import com.android.internal.inputmethod.InputMethodInfoSafeList;
import com.android.internal.inputmethod.InputMethodSubtypeSafeList;
import com.android.internal.view.IInputMethodManager;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** Gboard, when it is installed and Settings has not turned it off. */
class InputMethods {
    static final String PACKAGE = "com.google.android.inputmethod.latin";
    static final String SERVICE = "com.android.inputmethod.latin.LatinIME";
    static final String ID = PACKAGE + "/" + SERVICE;

    private static final InputMethods one = new InputMethods();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Binder token = new Binder();
    final Service service;
    private IInputMethodClient client;
    private IRemoteInputConnection connection;
    private IRemoteComputerControlInputConnection hostComputer;
    private IRemoteInputConnection hostRemote;
    private IInputMethod method;
    private IInputMethodSession session;
    private EditorInfo editor;
    private IBinder window;
    private View watched;
    private final ViewTreeObserver.OnGlobalFocusChangeListener focusListener = (before, after) -> {
        if ((editor != null || hostComputer != null) && before != null
                && (before.onCheckIsTextEditor() || associated(hostRemote, before))
                && (after == null || !after.onCheckIsTextEditor())) {
            discardEditor();
            if (watched != null && watched.getWindowInsetsController() != null) {
                watched.getWindowInsetsController().hide(WindowInsets.Type.ime());
            }
        }
    };
    private long generation;
    private int sequence;
    private boolean bound, shown, wantVisible, clientActive;

    private InputMethods() {
        service = new Service(IInputMethodManager.class)
                .on("addClient", a -> {
                    client = (IInputMethodClient) a[0];
                    connection = (IRemoteInputConnection) a[1];
                    return null;
                })
                .on("getCurrentInputMethodInfoAsUser", a -> on() ? info() : null)
                .on("getInputMethodList", a -> InputMethodInfoSafeList.create(on() ? List.of(info()) : List.of()))
                .on("getEnabledInputMethodList", a -> InputMethodInfoSafeList.create(on() ? List.of(info()) : List.of()))
                .on("getEnabledInputMethodSubtypeList", a -> InputMethodSubtypeSafeList.create(List.of()))
                .on("getCurrentInputMethodSubtype", a -> (InputMethodSubtype) null)
                .on("startInputOrWindowGainedFocus", a -> {
                    start((Integer) a[0], (IInputMethodClient) a[1], (IBinder) a[2], (Integer) a[3], (EditorInfo) a[6], (IRemoteInputConnection) a[7],
                            (IRemoteComputerControlInputConnection) a[9], (Boolean) a[13], (Integer) a[14]);
                    return null;
                });
    }

    static InputMethods get() {
        return one;
    }

    static boolean installed() {
        return InstalledPackages.current().get(PACKAGE) != null;
    }

    /** Settings and the environment can turn Gboard off. The Mac's keyboard still types. */
    static boolean on() {
        return installed() && !"off".equals(System.getenv("CAPDROID_GBOARD"));
    }

    private static InputMethodInfo info() {
        return new InputMethodInfo(PACKAGE, SERVICE, "Gboard", "");
    }

    private void start(int reason, IInputMethodClient who, IBinder target, int flags, EditorInfo editorInfo, IRemoteInputConnection input,
            IRemoteComputerControlInputConnection computer, boolean want, int seq) {
        main.post(() -> startOnMain(reason, who, target, flags, editorInfo, input, computer, want, seq));
    }

    private void startOnMain(int reason, IInputMethodClient who, IBinder target, int flags, EditorInfo editorInfo, IRemoteInputConnection input,
            IRemoteComputerControlInputConnection computer, boolean want, int seq) {
        WindowState focused = WindowManagerState.get().focused();
        if (target != null && (focused == null || focused.token() != target)) return;
        if (target == null && window == null) {
            target = focused == null ? null : focused.token();
        }
        if (target != null && target != window) {
            if (window != null) discardEditor();
            window = target;
        }
        WindowState currentWindow = window == null ? null : WindowManagerState.get().forClient(window);
        ViewRootImpl root = currentWindow == null ? null : WindowManagerState.root(currentWindow);
        watch(root == null ? null : root.getView());
        client = who != null ? who : client;
        // This notification deliberately carries no EditorInfo or connection.
        // It reports window focus, not the end of the existing editor.
        if (reason == StartInputReason.WINDOW_FOCUS_GAIN_REPORT_ONLY) {
            tell(new InputBindResult(InputBindResult.ResultCode.SUCCESS_REPORT_WINDOW_FOCUS_ONLY,
                    null, null, null, null, sequence, false), seq);
            return;
        }
        // A start-input request can outlive the view that issued it. Do not
        // resurrect that editor after a rapid focus change on the main thread.
        View focusedView = watched == null ? null : watched.findFocus();
        if (input != null && focusedView != null && !associated(input, focusedView)) return;
        if (input == null || editorInfo == null || editorInfo.inputType == android.text.InputType.TYPE_NULL) editorInfo = null;
        boolean restarting = editor != null && (flags & StartInputFlags.INITIAL_CONNECTION) == 0;
        editor = editorInfo;
        if (want) {
            wantVisible = true;
        }
        if (!on() || editorInfo == null) {
            discardEditor();
            rememberHost(editorInfo, input, computer);
            tell(new InputBindResult(editorInfo == null ? InputBindResult.ResultCode.SUCCESS_REPORT_WINDOW_FOCUS_ONLY
                    : InputBindResult.ResultCode.ERROR_NO_IME, null, null, null, null, sequence, false), seq);
            return;
        }
        rememberHost(editorInfo, input, computer);
        connection = input != null ? forIme(input) : connection;
        bind(seq, ++generation, restarting);
    }

    /** The framework connection identifies its served view even for virtual WebView editors. */
    private static boolean associated(IRemoteInputConnection remote, View view) {
        if (remote == null || view == null) return false;
        try {
            var check = remote.getClass().getMethod("isAssociatedWith", View.class);
            check.setAccessible(true);
            return (Boolean) check.invoke(remote, view);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot identify the served input view", e);
        }
    }

    /**
     * Unlike a real Android device, the IME service and the application's UI
     * share one main looper. A WebView InputConnection has its own looper and
     * may synchronously request state from the UI thread. Waiting for that
     * state from the IME on the UI thread creates a circular wait.
     *
     * The InputConnection contract allows unavailable text results. Return
     * those immediately for synchronous main-thread reads of threaded
     * connections; preserve actual edits and all off-main queries. Do not
     * return fabricated or stale surrounding text, especially for passwords.
     */
    private static IRemoteInputConnection forIme(IRemoteInputConnection remote) {
        try {
            java.lang.reflect.Field field = remote.getClass().getDeclaredField("mLooper");
            field.setAccessible(true);
            if (field.get(remote) == Looper.getMainLooper()) return remote;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot identify the editor's input looper", e);
        }
        Set<String> textQueries = Set.of("getTextBeforeCursor", "getTextAfterCursor", "getSelectedText", "getSurroundingText", "getExtractedText");
        return (IRemoteInputConnection) java.lang.reflect.Proxy.newProxyInstance(
                InputMethods.class.getClassLoader(), new Class<?>[] {IRemoteInputConnection.class},
                (proxy, called, args) -> {
                    String name = called.getName();
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        if (textQueries.contains(name)) return done(args, null);
                        if (name.equals("getCursorCapsMode")) return done(args, 0);
                        if (name.equals("requestCursorUpdates") || name.equals("requestCursorUpdatesWithFilter")) return done(args, false);
                    }
                    try { return called.invoke(remote, args); }
                    catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                });
    }

    /** A removed or unfocused window must not keep a keyboard session alive. */
    void windowLostFocus(IBinder target) {
        main.post(() -> {
            WindowState focused = WindowManagerState.get().focused();
            if (target == window && (focused == null || focused.token() != target)) {
                discardEditor();
                window = null;
                watch(null);
            }
        });
    }

    private void watch(View view) {
        if (watched == view) return;
        if (watched != null && watched.getViewTreeObserver().isAlive())
            watched.getViewTreeObserver().removeOnGlobalFocusChangeListener(focusListener);
        watched = view;
        if (view != null) view.getViewTreeObserver().addOnGlobalFocusChangeListener(focusListener);
    }

    private void discardEditor() {
        ++generation;
        wantVisible = false;
        editor = null;
        hostRemote = null;
        hostComputer = null;
        hide();
        if (session != null) {
            try { session.finishInput(); session.finishSession(); }
            catch (RemoteException ignored) { }
            session = null;
        }
        connection = null;
    }

    private void rememberHost(EditorInfo info, IRemoteInputConnection remote, IRemoteComputerControlInputConnection computer) {
        boolean textEditor = info != null && info.inputType != android.text.InputType.TYPE_NULL && remote != null && computer != null;
        hostRemote = textEditor ? remote : null;
        hostComputer = textEditor ? computer : null;
    }

    /**
     * macOS text insertion is not a series of synthetic Android hardware keys.
     * Android 17 provides the served editor's computer-control connection for
     * this exact purpose, including WebView's separate input-connection thread.
     * Never create a second InputConnection or deliver to an unfocused editor.
     */
    boolean commitHostText(String text) {
        WindowState focused = WindowManagerState.get().focused();
        if (hostComputer == null || hostRemote == null || focused == null || focused.token() != window) return false;
        try {
            // The local framework owns this generation; invalidateInput can
            // increment it without replacing the connection. Use the actual
            // current session rather than silently dropping commits after that.
            java.lang.reflect.Field id = hostRemote.getClass().getDeclaredField("mCurrentSessionId");
            id.setAccessible(true);
            int activeSession = ((AtomicInteger) id.get(hostRemote)).get();
            hostComputer.commitText(new InputConnectionCommandHeader(activeSession), text, 1);
            return true;
        } catch (ReflectiveOperationException | RemoteException e) {
            throw new IllegalStateException("cannot send text to the focused editor", e);
        }
    }

    private void bind(int seq, long current, boolean restarting) {
        try {
            if (method == null) {
                pendingSeq = seq;
                pendingGeneration = current;
                pendingRestarting = restarting;
                Intent intent = new Intent(InputMethod.SERVICE_INTERFACE).setClassName(PACKAGE, SERVICE);
                int ok = ActiveServices.get().bind(intent, null, connected, Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND);
                if (ok == 0) {
                    Log.e("capdroid", "Gboard's keyboard is not there to bind");
                    tell(new InputBindResult(InputBindResult.ResultCode.ERROR_NO_IME, null, null, null, null, sequence, false), seq);
                    return;
                }
                return;
            }
            attach(seq, current, restarting);
        } catch (Exception e) {
            Log.e("capdroid", "cannot start Gboard", e);
            tell(new InputBindResult(InputBindResult.ResultCode.ERROR_IME_NOT_CONNECTED, null, null, null, null, sequence, false), seq);
        }
    }

    private long pendingGeneration;
    private int pendingSeq;
    private boolean pendingRestarting;

    private final IServiceConnection connected = new IServiceConnection.Stub() {
        @Override
        public void connected(ComponentName name, IBinder binder, android.app.IBinderSession session, boolean dead) {
            main.post(() -> {
                method = IInputMethod.Stub.asInterface(binder);
                attach(pendingSeq, pendingGeneration, pendingRestarting);
            });
        }
    };

    private void attach(int seq, long current, boolean restarting) {
        if (current != generation || method == null || editor == null || client == null) {
            return;
        }
        try {
            if (!bound) {
                IInputMethod.InitParams init = new IInputMethod.InitParams();
                init.token = token;
                init.privilegedOperations = privileged.as();
                init.navigationBarFlags = 0;
                method.initializeInternal(init);
                InputBinding binding = new InputBinding(null, connection == null ? token : connection.asBinder(), Process.myUid(), Process.myPid());
                method.bindInput(binding);
                bound = true;
            }
            IInputMethod.StartInputParams params = new IInputMethod.StartInputParams();
            params.startInputToken = token;
            params.remoteInputConnection = connection;
            params.editorInfo = editor;
            params.restarting = restarting;
            params.navigationBarFlags = 0;
            method.startInput(params);
            if (session != null) {
                reportSession(seq);
                return;
            }
            method.createSession(null, new IInputMethodSessionCallback.Stub() {
                @Override
                public void sessionCreated(IInputMethodSession created) {
                    main.post(() -> {
                        if (created == null) return;
                        if (current != generation || editor == null) {
                            try { created.finishSession(); } catch (RemoteException ignored) { }
                            return;
                        }
                        session = created;
                        sequence++;
                        reportSession(seq);
                    });
                }
            });
        } catch (Exception e) {
            Log.e("capdroid", "cannot start Gboard", e);
            tell(new InputBindResult(InputBindResult.ResultCode.ERROR_IME_NOT_CONNECTED, null, null, null, null, sequence, false), seq);
        }
    }

    private void reportSession(int seq) {
        tell(new InputBindResult(InputBindResult.ResultCode.SUCCESS_WITH_IME_SESSION, session, null, null, ID, sequence, false), seq);
        if (!clientActive) {
            try {
                client.setActive(true, false);
                client.setInteractive(true, false);
                clientActive = true;
            } catch (RemoteException e) {
                Log.e("capdroid", "cannot tell the app that Gboard is ready", e);
            }
        }
        if (wantVisible) show();
    }

    /** The app asked for the keyboard through its window insets, as Android 17 does. */
    void imeVisible(boolean visible) {
        imeVisible(null, visible);
    }

    void imeVisible(IBinder target, boolean visible) {
        main.post(() -> {
            if (target != null) {
                WindowState focused = WindowManagerState.get().focused();
                if (focused == null || focused.token() != target) return;
            }
            wantVisible = visible && on();
            if (wantVisible) {
                show();
            } else {
                hide();
            }
        });
    }

    private void show() {
        if (method == null || session == null || editor == null || !wantVisible || shown) {
            return;
        }
        shown = true;
        try {
            method.showSoftInput(ImeTracker.Token.empty());
            if (client != null) {
                client.setImeVisibility(true, null);
            }
        } catch (Exception e) {
            shown = false;
            Log.e("capdroid", "cannot show Gboard", e);
        }
    }

    private void hide() {
        if (method == null || !shown) {
            return;
        }
        shown = false;
        try {
            method.hideSoftInput(ImeTracker.Token.empty());
            if (client != null) {
                client.setImeVisibility(false, null);
            }
        } catch (Exception e) {
            Log.e("capdroid", "cannot hide Gboard", e);
        }
    }

    private void tell(InputBindResult result, int seq) {
        if (client == null) {
            return;
        }
        try {
            client.onStartInputResult(result, seq);
        } catch (RemoteException e) {
            Log.e("capdroid", "cannot tell the app about the keyboard", e);
        }
    }

    private final Service privileged = new Service(IInputMethodPrivilegedOperations.class)
            .on("setImeWindowStatusAsync", a -> null)
            .on("reportStartInputAsync", a -> null)
            .on("reportFullscreenModeAsync", a -> null)
            .on("createInputContentUriToken", a -> done(a, null))
            .on("setInputMethod", a -> done(a, null))
            .on("setInputMethodAndSubtype", a -> done(a, null))
            .on("hideMySoftInput", a -> {
                imeVisible(false);
                return done(a, null);
            })
            .on("showMySoftInput", a -> {
                imeVisible(true);
                return done(a, null);
            })
            .on("switchToPreviousInputMethod", a -> done(a, false))
            .on("switchToNextInputMethod", a -> done(a, false))
            .on("shouldOfferSwitchingToNextInputMethod", a -> done(a, false))
            .on("notifyUserActionAsync", a -> null);

    /** The IME waits on the future that the oneway call carries. Leaving it unfinished parks the app's main thread. */
    private static Object done(Object[] a, Object value) {
        Object last = a.length == 0 ? null : a[a.length - 1];
        if (last instanceof AndroidFuture) {
            @SuppressWarnings("unchecked")
            AndroidFuture<Object> future = (AndroidFuture<Object>) last;
            future.complete(value);
        }
        return null;
    }
}
