package androidx.inspection;

public interface ArtTooling {
    interface EntryHook { void onEntry(Object on, java.util.List<Object> args); }
    interface ExitHook<T> { T onExit(T returned); }
    void registerEntryHook(Class<?> of, String method, EntryHook hook);
    <T> void registerExitHook(Class<?> of, String method, ExitHook<T> hook);
}
