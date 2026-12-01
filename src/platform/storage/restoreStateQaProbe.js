/**
 * Separate Vite split entry for native QA inspection of the app's shared restore gate.
 * Loaded only when the isolated Kanata M6 restore bridge is registered.
 */
export { restoreState } from './restoreState.js'
