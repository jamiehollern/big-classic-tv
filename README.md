# Big Classic TV

A fast IPTV client for Amazon Fire TV (built for a Fire TV Cube), sideloaded over adb. Live TV, a merged
guide, movies, series and search in one screen; everything reads from a local database, so the interface
never waits on the network.

- Build and install: `scripts/tv.sh connect <ip>` once, then `scripts/tv.sh run release`.
- Tests: `./gradlew :provider:test :data:testDebugUnitTest :player:testDebugUnitTest`.
- How it is put together and the rules it follows: [CLAUDE.md](CLAUDE.md).
- The remote and what each button does: [docs/remote.md](docs/remote.md).

Provider credentials are entered on the TV and stored encrypted on the device. None are in this repository.
