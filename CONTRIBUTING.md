# Contributing

Thanks for your interest in One Step.

## Before opening a change

1. Read the relevant implementation and documentation.
2. Keep changes focused; avoid mixing UI redesigns, hosting lifecycle changes and unrelated cleanup in one pull request.
3. For behavior changes, add or update tests where practical.
4. Describe the Android version and device used for manual verification.
5. Do not include private ADB keys, pairing codes, personal data or unredacted diagnostic logs.

## Build and tests

Use JDK 17 and the Android SDK versions configured in `gradle/libs.versions.toml`.

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
./gradlew test
```

If you cannot run device tests, state that clearly in the pull request. Do not report a test as passing unless it was actually executed.

## Areas needing careful review

### Hosting and virtual displays

Changes to `VdHostService`, `HostShellService`, `ShellPort` or `IHostShell.aidl` can affect Binder lifecycle, display ownership, surface validity, focus, task placement and cleanup. Include failure and teardown behavior in the review description.

### Input pipeline

Changes to `TouchStreamSanitizer` should preserve pointer-ID and action-sequence invariants. Add tests for malformed and interrupted streams, not only the happy path.

### Wireless ADB

Keep pairing and connect endpoints distinct. Avoid logging secrets or persisting credentials in plaintext. Handle discovery stop/restart and network changes.

### Workspace UI

Keep layout state and hosting state consistent. Verify portrait and landscape layouts and avoid claiming animation latency without measurement.

## Pull request checklist

- [ ] The change has a clear, narrow purpose.
- [ ] Build/test results are reported accurately.
- [ ] Relevant tests were added or updated.
- [ ] Device-specific behavior includes device and Android version details.
- [ ] Documentation is updated when behavior or setup changes.
- [ ] No secrets, personal data or unredacted logs are included.
- [ ] No unsupported compatibility or performance claims were added.

## License

The repository currently has no confirmed license file. Until the maintainer adds a license, contributors should not assume that code can be redistributed under an implied open-source license.