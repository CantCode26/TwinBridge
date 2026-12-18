# Contributing to TwinBridge

Thank you for helping improve TwinBridge.

## Development setup

1. Install JDK 17 and Android SDK Platform 35 with Build Tools 35.0.0.
2. Set `ANDROID_HOME`.
3. Run `./gradlew assembleDebug` and `./gradlew lintDebug`.
4. Test notification sync and nearby transfer on at least two real devices when changing transport, listener, storage, or lifecycle code.

## Pull requests

- Keep changes focused and describe the user-visible behavior.
- Explain which Android versions and OEM ROMs were tested.
- Do not commit keystores, passwords, APKs, local SDK paths, pairing codes, or real notification captures.
- Use synthetic notifications and harmless test files in screenshots.
- Preserve existing package and component names unless a migration plan is included.

## Useful checks

```bash
./gradlew lintDebug assembleDebug
git diff --check
```

For protocol changes, update `docs/ARCHITECTURE.md` and consider backward compatibility with existing encrypted events.
