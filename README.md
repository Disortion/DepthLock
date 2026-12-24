# DepthLock — LSPosed iOS 16 Wallpaper Depth Effect (One UI 7 / Duhan ROM + AOSP)

DepthLock layers a segmented foreground cutout of your lock screen wallpaper **above** the lock screen clock and **below** notifications, recreating the iOS 16 depth effect. Includes fallback view lookup for **Samsung One UI 7 (Android 15 / Duhan ROM)** as well as AOSP SystemUI.

## Build an APK with GitHub Actions (No Local Setup)
1. Create a new GitHub repository.
2. Extract this zip and push all files inside `DepthLock/` to the root of the repo (`main` branch) — make sure `.github/workflows/build.yml` is included.
3. Open the **Actions** tab on GitHub.
4. Select **Build DepthLock APK** (it starts automatically on push, or click **Run workflow**).
5. When it finishes, download the **`DepthLock-debug-apk`** artifact and extract `app-debug.apk`.

## Activation & Usage
1. Install `app-debug.apk` on your rooted phone with **LSPosed** installed.
2. Open **LSPosed Manager → Modules → DepthLock**, enable it, and confirm **System UI** (`com.android.systemui`) is checked.
3. Reboot once so SystemUI loads the hook.
4. Open **DepthLock**, pick a wallpaper with a clear foreground subject, tune offset/opacity if needed, and tap **Apply & Set Lock Wallpaper**.
5. Lock your phone to preview the depth effect (future wallpaper updates do not require rebooting).

## One UI 7 / Duhan ROM Notes
- `DepthLockHook.kt` checks Samsung One UI FaceWidget/Keyguard IDs (`facewidget_clock_container`, `keyguard_facewidget_container`, `keyguard_clock_holder`) before falling back to AOSP IDs and substring search.
- If the clock or overlay layering needs adjustment on Duhan ROM, check **LSPosed Manager → Logs** and filter for `DepthLock:` to see which view ID and parent container were matched.
