/** Only the input-length check may report a too-short password. */
export async function submitMasterPasswordSetup(password, submit) {
  if (typeof password !== 'string' || password.length < 4) return 'TOO_SHORT'
  return await submit(password) === true ? 'SET_UP' : 'REJECTED'
}
