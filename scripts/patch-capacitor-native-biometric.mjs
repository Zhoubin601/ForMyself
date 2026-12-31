import { readFile, writeFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'

const pluginFile = fileURLToPath(new URL(
  '../node_modules/@capgo/capacitor-native-biometric/android/src/main/java/ee/forgr/biometric/NativeBiometric.java',
  import.meta.url
))

// API credentials must be on disk before JS can report a successful save.
// Reading immediately after apply() only verifies SharedPreferences' memory cache.
const original = `                editor.putString(KEY_ALIAS + "-username", encryptString(username, KEY_ALIAS));
                editor.putString(KEY_ALIAS + "-password", encryptString(password, KEY_ALIAS));
                editor.apply();
                call.resolve();`
const patched = `                editor.putString(KEY_ALIAS + "-username", encryptString(username, KEY_ALIAS));
                editor.putString(KEY_ALIAS + "-password", encryptString(password, KEY_ALIAS));
                if (!editor.commit()) {
                    call.reject("Failed to persist credentials");
                    return;
                }
                call.resolve();`

// The upstream delete clears shared preferences for every credential, including biometric unlock.
const originalDelete = `                editor.clear();
                editor.apply();`
const patchedDelete = `                editor.remove(KEY_ALIAS + "-username");
                editor.remove(KEY_ALIAS + "-password");
                editor.remove("secure_" + KEY_ALIAS);
                if (!editor.commit()) {
                    call.reject("Failed to persist credential deletion");
                    return;
                }`

const replaceExactly = (code, before, after) => {
  if (code.includes(after)) return code
  if (code.split(before).length === 2) return code.replace(before, after)
  throw new Error('Unsupported @capgo/capacitor-native-biometric source; credential patch was not applied.')
}
export function patchNativeBiometricSource(source) {
  const deleteStart = source.indexOf('    public void deleteCredentials(final PluginCall call) {')
  const deleteEnd = source.indexOf('    public void isCredentialsSaved(final PluginCall call) {', deleteStart)
  if (deleteStart < 0 || deleteEnd < 0) throw new Error('Unsupported Native Biometric credential deletion source.')
  const deleteBody = replaceExactly(source.slice(deleteStart, deleteEnd), originalDelete, patchedDelete)
  return replaceExactly(source.slice(0, deleteStart), original, patched) + deleteBody + source.slice(deleteEnd)
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const source = (await readFile(pluginFile, 'utf8')).replace(/\r\n/g, '\n')
  const updated = patchNativeBiometricSource(source)
  if (updated !== source) await writeFile(pluginFile, updated, 'utf8')
  console.log('Native Biometric credential write and scoped deletion patches verified.')
}
