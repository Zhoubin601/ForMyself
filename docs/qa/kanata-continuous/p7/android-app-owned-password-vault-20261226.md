# P7 app-owned vault integration (2026-12-26)

The actual app-owned native password dialog and active SQLite session are used for password-vault record management. No signed test companion authority is used. Existing encrypted my_password_vault_encrypted and my_password_vault_categories_encrypted are retained in their compatible format so the already integrated password-rotation path handles the same slots. The product editor binds the installation's actual authenticated head, the exact pair of ciphertexts and current master password, validates the canonical document, applies the selected edit preserving other records, commits the pair using one Android SharedPreferences transaction, and independently verifies disk XML, Auth verifier, selected SQLite generation and decrypted resulting pair. A malformed or noncanonical old document refuses without rewriting or deleting it.

Native UI offers add, password change, favorite and delete. Product-only reveal requires independent AndroidKeyStore per-operation strong biometric proof and a new native master-password prompt. No PIN fallback, no renderer secret output; secure window and 30-second deadline. Actual Android biometric behavior is unverified. The product test uses a canonical synthetic existing record, verifies incorrect master password refuses, adds one synthetic record, and requires independent process cold readback of both original and inserted records and the same active SQLite access.

## Evidence
Native Java unit tests 165/165, product Java + instrumentation compile and paired APKs assembled. Exact APK SHA256:
- app 89553d2a30762a500fe15da72d0134b3bb1708a4c597ddc8b171fb9cfd383b51
- test f8e2f45094a4486f6481c24d38633c0a6f31c51e8ea17b73d320ceece1ee6770

Android runtime, strong biometric device compatibility, legacy noncanonical migration and actual full product acceptance remain pending. No real device used and no public release enabled.
