Test-only shims. androidx.test:monitor is published only on Google Maven, which this build
environment cannot reach, and Robolectric 4.16 links against a handful of its classes. These
minimal re-implementations cover exactly the calls Robolectric makes. They are compiled into
the unit-test classpath only and never packaged into the APK.
