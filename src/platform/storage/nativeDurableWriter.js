// @ts-check
// Thin Capacitor bridge accessor for KanataDurableWriterPlugin (Android commit-backed
// fenced Preferences & SecureCredentials writer lease adapter).
// Web and non-Android platforms return false from isNativeDurableWriterAvailable().

import { Capacitor, registerPlugin } from '@capacitor/core'

/** @type {any} */
let cachedPlugin = null

/**
 * @param {typeof Capacitor} [capacitor]
 * @returns {boolean}
 */
export function isNativeDurableWriterAvailable(capacitor = Capacitor) {
  return capacitor?.getPlatform?.() === 'android'
    && Boolean(capacitor?.isPluginAvailable?.('KanataDurableWriter'))
}

export function getNativeDurableWriterPlugin() {
  if (!cachedPlugin) {
    cachedPlugin = registerPlugin('KanataDurableWriter')
  }
  return cachedPlugin
}
