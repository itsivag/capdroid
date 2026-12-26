package androidx.inspection;

public abstract class InspectorFactory<T extends Inspector> {
    public InspectorFactory(String id) {}
    public abstract T createInspector(Connection connection, InspectorEnvironment environment);
}
