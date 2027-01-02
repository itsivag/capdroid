package capdroid.engine;

import android.app.ActivityOptions;
import android.app.ResultInfo;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PersistableBundle;
import com.android.internal.content.ReferrerIntent;
import java.util.ArrayList;
import java.util.List;

/** An activity of the app. CapDroid's bridge reads and changes it, by these names. */
class ActivityRecord {
    /** Those of Android's activity manager. */
    enum State {INITIALIZING, STARTED, RESUMED, PAUSING, PAUSED, STOPPING, STOPPED, DESTROYING, DESTROYED}

    final IBinder token = new Binder();
    final Intent intent;
    final ActivityInfo info;
    final int launchedFromUid;
    final String launchedFromPackage;
    ComponentName component;
    int taskId;
    /** Who gets the result, under which name and number. */
    ActivityRecord resultTo;
    String resultWho;
    int requestCode = -1;
    /** What it gets when it resumes. */
    List<ResultInfo> results = new ArrayList<>();
    final List<ReferrerIntent> newIntents = new ArrayList<>();
    ActivityOptions.SceneTransitionInfo pendingSceneTransitionInfo;
    boolean mFinishing;
    /** The app knows it. */
    boolean launched;
    /** One does not see what is below it. */
    boolean occludesParent = true;
    Bundle mSavedState;
    PersistableBundle mPersistentSavedState;
    int configSeq;
    Configuration reportedGlobal, reportedOverride, overrideConfig;
    int orientation;
    private State mState = State.INITIALIZING;

    ActivityRecord(int taskId, Intent intent, ActivityInfo info, Configuration global, Configuration override, int uid, String from) {
        this.taskId = taskId;
        this.intent = intent;
        this.info = info;
        component = new ComponentName(String.valueOf(info.packageName), String.valueOf(info.name));
        reportedGlobal = global;
        overrideConfig = override;
        launchedFromUid = uid;
        launchedFromPackage = from;
        orientation = info.screenOrientation;
    }

    State state() {
        return mState;
    }

    void setState(State state) {
        mState = state;
    }

    boolean is(State... states) {
        return java.util.Arrays.asList(states).contains(mState);
    }

    boolean finishing() {
        return mFinishing;
    }

    void setSavedState(Bundle state, PersistableBundle kept) {
        mSavedState = state;
        mPersistentSavedState = kept;
    }

    @Override
    public String toString() {
        return "ActivityRecord{" + Integer.toHexString(System.identityHashCode(this)) + " u0 " + (component == null ? "?" : component.flattenToShortString()) + " t" + taskId + "}";
    }
}
