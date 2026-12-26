# Product foreground resume and UI regression fix (2026-12-26)

A new app-owned authentication resumes native due scanning for previously persisted delayed replies, never new source submission. It pauses while editing or reviewing and when there is an unresolved source hint. Lock or background revokes the exact foreground owner. Native timing and claim policy remains authoritative. The new product message, module and policy choices now use app-owned buttons instead of forbidden WebView native select dialogs, preserving the existing UI contract.

Targeted Node 27/27 including the original no-WebView-native-dropdown contract, Vue 27/27 including product foreground reauth/owner loss, typecheck and changed-file lint passed. Product Java native165 and compilation/paired APK build passed, with final app 941d56f41d1e9b8b31e6821c570d1023830ea99614dd652d1aa0066c9c35afcc and test 5e30fd11f611b3eb9de9ffabbd727c6b8e8eb1607b4c3823fe9dcd2b215f760d.

Earlier full Node 1256/1257 had one actual UI contract failure now corrected and targeted retest passed. Full Vue under concurrent Gradle/full Node was 896/920, with several five-second harness timeouts and subsequent closed-admission cascades. These remain failed run evidence until isolated re-run, not a functional or performance PASS. Real Android and representative ARM remain pending; no production portable format activated.
