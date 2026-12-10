package androidx.test.runner.intent;

import android.app.Instrumentation;
import android.content.Intent;

/** Test-only shim (see androidx/test/README.txt). */
public interface IntentStubber { Instrumentation.ActivityResult getActivityResultForIntent(Intent intent); }
