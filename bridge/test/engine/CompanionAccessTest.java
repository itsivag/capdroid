package dev.apkbox.bridge;

public class CompanionAccessTest {
    public static void main(String[] args) {
        String gms = "com.google.android.gms", store = "com.android.vending", type = "com.google";
        String play = "oauth2:https://www.googleapis.com/auth/googleplay";
        boolean paired = CompanionAccess.paired(gms, store, true, true);
        assert paired;
        assert !CompanionAccess.paired(gms, store, true, false);
        assert !CompanionAccess.paired(gms, store, false, true);
        assert !CompanionAccess.paired(gms, "other.fixture", true, true);
        assert !CompanionAccess.paired("other.fixture", store, true, true);
        for (int visibility : new int[]{0, 1, 2}) {
            assert CompanionAccess.visible(type, paired, visibility);
            assert CompanionAccess.tokenAllowed(type, play, paired, visibility, true);
            assert !CompanionAccess.tokenAllowed(type, play, false, visibility, true);
            assert !CompanionAccess.tokenAllowed(type, play, paired, visibility, false);
            assert !CompanionAccess.tokenAllowed(type, play + " extra", paired, visibility, true);
            assert !CompanionAccess.tokenAllowed("other", play, paired, visibility, true);
        }
        for (int visibility : new int[]{3, 4, -1, 5}) {
            assert !CompanionAccess.visible(type, paired, visibility);
            assert !CompanionAccess.tokenAllowed(type, play, paired, visibility, true);
        }
    }
}
