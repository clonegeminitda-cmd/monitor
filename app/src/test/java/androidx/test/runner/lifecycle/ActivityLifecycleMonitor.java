package androidx.test.runner.lifecycle;

import android.app.Activity;
import java.util.Collection;

/** Test-only shim (see androidx/test/README.txt). */
public interface ActivityLifecycleMonitor {
  void addLifecycleCallback(ActivityLifecycleCallback callback);
  void removeLifecycleCallback(ActivityLifecycleCallback callback);
  Stage getLifecycleStageOf(Activity activity);
  Collection<Activity> getActivitiesInStage(Stage stage);
}
