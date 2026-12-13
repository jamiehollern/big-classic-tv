# App-specific R8 rules. Libraries ship their own consumer rules.

# Playback states are written to logcat and the statistics overlay by name.
-keepnames class dev.iptiv.player.PlaybackState
-keepnames class dev.iptiv.player.PlaybackState$*
