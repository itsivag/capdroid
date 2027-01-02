package capdroid.engine;

/** The user that the app's process has on its phone, which Process.myUid(), getuid() and callers of binders tell. */
class ProcessIdentity {
    static native boolean set(int uid, int gid);
}
