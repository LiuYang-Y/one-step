# Wireless ADB and Shizuku setup notes

## Two separate mechanisms

One Step contains both a Shizuku-based hosting path and a local wireless ADB helper. They serve related setup/host tasks but are not interchangeable:

- **Shizuku** provides the authorized user-service environment used by the hosting layer.
- **Wireless ADB discovery/connection** detects Android wireless-debugging endpoints and can perform pairing or TLS connection through the bundled ADB library.

## Shizuku

The repository includes `ShizukuGate.kt`, `ShellPort.kt`, `ShizukuStatusMonitor.kt`, `ShizukuBootPrompt.kt` and the AIDL interface `IHostShell.aidl`.

Typical user setup should follow the current instructions in the official [Shizuku documentation](https://shizuku.rikka.app/). Exact steps vary by Android version and device manufacturer. The app needs the user to complete the system authorization flow; do not assume that installing Shizuku alone grants access.

## Wireless debugging discovery

`WirelessAdbDiscovery.kt` uses Android `NsdManager` to discover two DNS-SD service types:

- `_adb-tls-pairing._tcp` — pairing endpoint.
- `_adb-tls-connect._tcp` — connection endpoint.

The class maintains separate host/port values for pairing and connection. It acquires a Wi-Fi multicast lock while discovery is active and releases it when discovery stops or both listeners fail.

Android version differences matter: the implementation uses service-info callbacks on newer Android versions and a queued resolve path on older supported versions.

## Pairing and connection

`LocalAdbConnectionManager.kt` extends the bundled ADB connection manager. It loads or creates a local key identity, configures timeouts, and exposes separate pairing and connection operations. It also supports a TLS connection path and an ADB shell stream helper.

Discovery only identifies an endpoint. It does not prove that pairing has succeeded, that the device trusts the key, or that a later connection will remain available.

## Troubleshooting

1. Enable Wireless debugging in Android Developer options.
2. Keep the device and app in the expected network/debugging state.
3. Confirm that pairing and connect endpoints are discovered separately.
4. If discovery returns no endpoint, restart discovery and check local network/multicast restrictions.
5. If pairing fails, verify the pairing code and that the pairing endpoint is still current.
6. If connection fails after pairing, refresh the connect endpoint; Android may rotate ports.
7. Check app logs for transport errors and authorization failures.

Do not publish private keys, pairing codes, device identifiers or diagnostic logs containing sensitive data in public issue reports.