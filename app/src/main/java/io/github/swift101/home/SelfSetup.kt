package io.github.swift101.home

import android.content.Context
import android.util.Log
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException

/**
 * One time setup without a computer.
 *
 * The app needs one permission that only ADB can give (see [ServiceGuard]). With "ADB debugging"
 * switched on in the stick's Developer options, the stick's own ADB listens on port 5555, so the
 * app can connect to it at 127.0.0.1 and give itself that permission. The TV shows its usual
 * "Allow USB debugging?" question first, and nothing happens unless the person accepts it.
 *
 * This is the only network connection the app ever makes, and it never leaves the stick. Android
 * still requires the INTERNET permission for it, which is why the manifest asks for one.
 *
 * The single command sent is:  pm grant <this app> android.permission.WRITE_SECURE_SETTINGS
 */
object SelfSetup {
    private const val TAG = "HomeSetup"
    private const val HOST = "127.0.0.1"
    private const val PORT = 5555
    private const val CONNECT_TIMEOUT_MS = 5_000

    /** How long the person has to answer "Allow USB debugging?" on the TV. */
    private const val ANSWER_TIMEOUT_MS = 120_000

    enum class Result { DONE, ADB_OFF, NOT_ALLOWED, FAILED }

    /** Blocks until done or refused. Call it off the main thread. */
    fun run(context: Context): Result {
        if (ServiceGuard.canWrite(context)) return Result.DONE
        return try {
            val dir = File(context.filesDir, "adb").apply { mkdirs() }
            val privateKey = File(dir, "adbkey")
            val publicKey = File(dir, "adbkey.pub")
            if (!privateKey.exists() || !publicKey.exists()) AdbKeyPair.generate(privateKey, publicKey)
            val keys = AdbKeyPair.read(privateKey, publicKey)

            Dadb.create(
                host = HOST,
                port = PORT,
                keyPair = keys,
                connectTimeout = CONNECT_TIMEOUT_MS,
                socketTimeout = ANSWER_TIMEOUT_MS,
            ).use { adb ->
                val reply = adb.shell("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
                Log.i(TAG, "pm grant: exit ${reply.exitCode} ${reply.allOutput.trim()}")
            }
            if (ServiceGuard.canWrite(context)) Result.DONE else Result.FAILED
        } catch (e: ConnectException) {
            Log.w(TAG, "ADB is not listening: $e")
            Result.ADB_OFF
        } catch (e: SocketTimeoutException) {
            Log.w(TAG, "No answer to the debugging question: $e")
            Result.NOT_ALLOWED
        } catch (t: Throwable) {
            Log.w(TAG, "Setup failed: $t")
            // The connection is closed when the question is refused.
            if (t.message?.contains("closed", ignoreCase = true) == true) Result.NOT_ALLOWED else Result.FAILED
        }
    }
}
