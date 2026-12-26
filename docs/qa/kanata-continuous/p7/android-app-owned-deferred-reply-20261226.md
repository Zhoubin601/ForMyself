# P7 app-owned Android delayed reply integration (2026-12-26)

- App-owned product native prepared-source save now schedules the linked pending reply in the same SQL transaction when the conversation's actual timing policy requires it. The source ID and revision are retained; a failed or ambiguous commit is not resent.
- Native due inspection, claim and exact planned private/group completion use the existing native SQLite lease. The product foreground consumer invokes only the prepared native configured-model transport, and cancellation or foreground loss retires the running session. Direct renderer send-deferred and configured sends are still refused.
- Product conversation controls expose timing, pending cancellation, and explicit foreground due processing. No signed fixture or fallback provider is selected in product mode.

## Verification
Product debug app and instrumentation APK assembled. Java native unit tests 165/165; three Node suites 65/65; three Vue suites 25/25; Vue/contract typecheck passed. APK SHA256 app e4e445c27b76efdc89724bf2fdf136194b3842ddede771880f914fe72d88fd0f, test 148f33355f31f4afac9f3e96b58671e4443fd1110cbe13aa44fcc9dd6649d2d3. No actual configured provider request made.
This is code/build/host evidence, not Android runtime or P7 acceptance; native due processing across real process restart and positive configured reply still require Android proof. Public production activation and portable profile approval unchanged.
