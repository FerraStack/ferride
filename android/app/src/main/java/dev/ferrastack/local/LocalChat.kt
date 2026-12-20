// SPDX-License-Identifier: Apache-2.0
package dev.ferrastack.local

import android.content.Context
import android.content.pm.PackageManager

/** Version 1. Only Android platform primitives cross the process boundary. Keep both apps in step. */
internal object LocalChat {
  const val SERVICE = "dev.lomio.bridge.EditorService"
  const val VERSION = 1
  const val STATUS = 1
  const val LOAD = 2
  const val ASK = 3
  const val STOP = 4
  const val SAVE = 5
  const val RESUME = 6
  const val MODELS = 11
  const val PARTIAL = 12
  const val RESULT = 13
  const val SAVED = 14
  const val HISTORY = 15
  const val FAILURE = 16
  const val MAX_TURNS = 48
  const val MAX_TEXT = 64_000
  const val MAX_REPLY = 16_384

  // Public production certificate digests in both projects' READMEs. Development builds
  // are isolated by package suffix and must share a debug key on the developer's machine.
  private const val FERRIDE = "7074323ff60a47bb09a92ecfba9108d2930e2e3b648e450627583872659347b6"
  private const val LOMIO = "c446124ae30802f97a63b9f81c9396ff11118328263f2e918a728018ab1c2572"

  fun packageOf(app: String, debug: Boolean) = if (debug) "dev.$app.debug" else "dev.$app"

  fun trusted(context: Context, app: String, debug: Boolean, sender: Int? = null): Boolean = runCatching {
    val pm = context.packageManager
    val name = packageOf(app, debug)
    val uid = pm.getPackageUid(name, 0)
    if (sender != null && sender != uid) return false
    if (pm.getPackagesForUid(uid)?.singleOrNull() != name) return false
    if (debug) {
      pm.checkSignatures(uid, context.applicationInfo.uid) == PackageManager.SIGNATURE_MATCH
    } else {
      val digest = when (app) {
        "ferride" -> FERRIDE
        "lomio" -> LOMIO
        else -> return false
      }
      pm.hasSigningCertificate(name, digest.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), PackageManager.CERT_INPUT_SHA256)
    }
  }.getOrDefault(false)

  fun valid(turns: List<String>, completed: Boolean): Boolean =
    turns.size in 1..MAX_TURNS && (turns.size % 2 == 0) == completed &&
      turns.sumOf { it.length.toLong() } <= MAX_TEXT && turns.none { it.isBlank() }
}
