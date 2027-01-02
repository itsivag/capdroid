package android.os;

/** Stands in for the class that Android's CachedProperty annotation processor writes: it asks every time. */
final class UserManagerCache {
    interface Query<A, R> { R get(A argument) throws RemoteException; }

    private static <A, R> R ask(Query<A, R> query, A argument) {
        try {
            return query.get(argument);
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    static <A, R> R isUserUnlocked(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R isUserUnlockingOrUnlocked(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getUserInfo(Query<A, R> q, A a) { return ask(q, a); }
    <A, R> R getUserPropertiesFromQuery(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getUserRestrictionFromQuery(Query<A, R> q, java.util.function.Predicate<A> bypass, A a) { return ask(q, a); }
    static <A, R> R getProfiles(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getProfileIdsWithDisabled(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getEnabledProfileIds(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getProfileParent(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R isQuietModeEnabled(Query<A, R> q, A a) { return ask(q, a); }
    static <A, R> R getUserSerialNumber(Query<A, R> q, A a) { return ask(q, a); }

    static void invalidateUserUnlocked() {}
    static void invalidateUserPropertiesFromQuery() {}
    static void invalidateUserRestrictionFromQuery() {}
    static void invalidateEnabledProfileIds() {}
    static void invalidateQuietModeEnabled() {}
    static void invalidateUserSerialNumber() {}
    static void invalidateProfileParent() {}
    static void invalidateProfiles() {}
}
