package io.github.ulysseszh.pwainstaller

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.KeyPairGeneratorSpec
import android.security.keystore.KeyGenParameterSpec
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import kotlin.apply

@SuppressLint("UseKtx")
inline fun SharedPreferences.commit(action: SharedPreferences.Editor.() -> Unit): Boolean = edit().apply(action).commit()

inline fun SharedPreferences.checkCommit(action: SharedPreferences.Editor.() -> Unit): Unit = check(commit(action))

inline fun SharedPreferences.checkCommit(failResult: Any, action: SharedPreferences.Editor.() -> Unit): Unit = check(commit(action)) { failResult }

@RequiresApi(Build.VERSION_CODES.M)
inline fun KeyGenParameterSpec(keystoreAlias: String, purposes: Int, action: KeyGenParameterSpec.Builder.() -> Unit): KeyGenParameterSpec {
	return KeyGenParameterSpec.Builder(keystoreAlias, purposes).apply(action).build()
}

@Suppress("DEPRECATION")
@Deprecated("Deprecated in Java.", ReplaceWith("KeyPairGeneratorSpec.Builder(context).apply(action).build()", "android.security.KeyPairGeneratorSpec"))
inline fun KeyPairGeneratorSpec(context: Context, action: KeyPairGeneratorSpec.Builder.() -> Unit): KeyPairGeneratorSpec {
	return KeyPairGeneratorSpec.Builder(context).apply(action).build()
}

inline fun JSONObject(action: JSONObject.() -> Unit): JSONObject = JSONObject().apply(action)

inline fun JSONObject(json: String, action: JSONObject.() -> Unit): JSONObject = JSONObject(json).apply(action)

inline fun Notification(context: Context, channelId: String, action: NotificationCompat.Builder.() -> Unit): Notification {
	return NotificationCompat.Builder(context, channelId).apply(action).build()
}

inline fun AlertDialog(context: Context, action: MaterialAlertDialogBuilder.() -> Unit): AlertDialog {
	return MaterialAlertDialogBuilder(context).apply(action).show()
}
