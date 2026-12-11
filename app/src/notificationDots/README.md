# Optional Notification Dots Source Set (Excluded from Default Builds)

This directory preserves `DotNotificationListenerService` and its `BIND_NOTIFICATION_LISTENER_SERVICE`
manifest overlay for a potential future official store distribution.

It is **intentionally not included** in the default `main`, `debug`, `release`, or `benchmark` builds:
- Default sideloadable GitHub APKs must not declare `DotNotificationListenerService` or
  `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE`, which triggers Google Play Protect's
  sensitive-permission installation block for sideloaded APKs.
- In default builds, `BuildConfig.NOTIFICATION_DOTS_SUPPORTED` is `false` and the Notification Dots
  settings controls are hidden so users are never shown an unavailable feature.
