package androidx.test.runner.lifecycle;

import android.app.Activity;

/** Test-only shim (see androidx/test/README.txt). */
public interface ActivityLifecycleCallback { void onActivityLifecycleChanged(Activity activity, Stage stage); }
