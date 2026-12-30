# fOCUS release (R8) rules.
# Phase 1 needs no project-specific keep rules: no reflection, no serialization,
# no native code of our own. Add rules here only when a later phase proves one is
# needed (for example a Room or WorkManager component R8 removes incorrectly).

# Shizuku creates the user service by class name, in a separate process.
-keep class com.focus.app.device.ShellUserService { <init>(); }
