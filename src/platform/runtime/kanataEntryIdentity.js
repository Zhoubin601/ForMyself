// @ts-check
import { App } from '@capacitor/app'
import { Capacitor } from '@capacitor/core'

export const KANATA_P7_QA_PACKAGE_ID = 'com.yubin.formyself.p7qa'
const ANDROID_PACKAGE_ID_PATTERN = /^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+)+$/

/**
 * Resolve Kanata chat entry routing from verified platform + Capacitor App package identity.
 * Positive verification only, with zero side effects and fail-closed defaults on native Android.
 *
 * @param {{
 *   capacitor?: Pick<typeof Capacitor, 'getPlatform' | 'isNativePlatform'>,
 *   app?: Pick<typeof App, 'getInfo'>,
 * }} [adapters]
 * @returns {Promise<{
 *   status: 'legacy' | 'p7-unavailable' | 'unavailable',
 *   platform: string,
 *   packageId: string,
 *   isP7Qa: boolean,
 *   reason: string,
 * }>}
 */
export async function resolveKanataChatEntryIdentity({
  capacitor = Capacitor,
  app = App,
} = {}) {
  const platform = typeof capacitor?.getPlatform === 'function' ? capacitor.getPlatform() : ''
  const isNative = typeof capacitor?.isNativePlatform === 'function' ? capacitor.isNativePlatform() : null

  if (platform === 'web' && isNative === false) {
    return {
      status: 'legacy',
      platform: 'web',
      packageId: '',
      isP7Qa: false,
      reason: 'WEB_LEGACY_VERIFIED',
    }
  }

  if (platform !== 'android' || isNative !== true) {
    return {
      status: 'unavailable',
      platform: typeof platform === 'string' && platform ? platform : 'unknown',
      packageId: '',
      isP7Qa: false,
      reason: 'PLATFORM_UNVERIFIED',
    }
  }

  if (typeof app?.getInfo !== 'function') {
    return {
      status: 'unavailable',
      platform: 'android',
      packageId: '',
      isP7Qa: false,
      reason: 'APP_INFO_UNAVAILABLE',
    }
  }

  let info
  try {
    info = await app.getInfo()
  } catch {
    return {
      status: 'unavailable',
      platform: 'android',
      packageId: '',
      isP7Qa: false,
      reason: 'APP_INFO_FAILED',
    }
  }

  const packageId = typeof info?.id === 'string' ? info.id : ''
  if (!packageId || !ANDROID_PACKAGE_ID_PATTERN.test(packageId)) {
    return {
      status: 'unavailable',
      platform: 'android',
      packageId: '',
      isP7Qa: false,
      reason: 'APP_PACKAGE_UNVERIFIED',
    }
  }

  if (packageId === KANATA_P7_QA_PACKAGE_ID) {
    return {
      status: 'p7-unavailable',
      platform: 'android',
      packageId,
      isP7Qa: true,
      reason: 'P7_QA_STORAGE_UNAVAILABLE',
    }
  }

  return {
    status: 'legacy',
    platform: 'android',
    packageId,
    isP7Qa: false,
    reason: 'ANDROID_LEGACY_VERIFIED',
  }
}
