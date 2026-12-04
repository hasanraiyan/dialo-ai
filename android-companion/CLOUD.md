# Dialo Cloud on Android

Implementation for [issue #10](https://github.com/hasanraiyan/dialo-ai/issues/10).

Build with `-PdialoGoogleClientId=YOUR_SERVER_CLIENT_ID.apps.googleusercontent.com`. Use the Google server OAuth client ID accepted in the backend's `DIALO_AUTH__GOOGLE_ANDROID_AUDIENCES`. Register the Android OAuth client for `com.simaigateway.companion` and the signing certificate fingerprint for the APK under test. Configure its ID in `DIALO_AUTH__GOOGLE_ANDROID_CLIENT_IDS`.

Open **Settings → AI → Dialo Cloud and BYOK**, choose **Dialo Cloud**, and sign in with Google. Pick catalogue models for chat, voice, image generation, and image editing. BYOK remains the default for existing and new installations. The Android build targets `https://api.dialo.hasanraiyan.me`.

History and diagnostic metadata are independent account preferences. With history enabled, the app uploads completed plain-text chat exchanges without attachments or tool rounds. The recent Cloud history list supports deletion. Diagnostic metadata includes model, timing and status for managed chat requests and correlates with backend spans by trace ID and parent span ID. Cloud account deletion requires a fresh Google credential and leaves Android local data on the device.

## Device acceptance

- Sign in with a fresh account on the signed APK and run managed chat, live audio, generation and editing without provider keys. Check the wallet and usage after each request.
- Revoke the Android session from another authenticated device. Check expired access renewal, revoked-session recovery, empty balance, unavailable models and offline errors.
- Start and cancel chat and live voice. During live voice, background the app and disconnect the network. Check microphone release and recovery.
- Exercise BYOK chat, images and voice. Make a manual SIM call and check SIM routing, local memory and tool approvals.
- Confirm history and trace content start off and diagnostic metadata starts on for a new account. Change the settings independently, verify the matching backend records, and confirm subsequent requests honor opt-outs. Delete cloud history and verify account deletion revokes all sessions.
