package androidx.inspection;

public abstract class Inspector {
    public interface CommandCallback { void reply(byte[] data); }
    public Inspector(Connection connection) {}
    public abstract void onReceiveCommand(byte[] data, CommandCallback callback);
}
