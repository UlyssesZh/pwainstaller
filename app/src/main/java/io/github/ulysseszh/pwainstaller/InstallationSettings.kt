package io.github.ulysseszh.pwainstaller

import android.content.Context
import androidx.core.content.edit

object InstallationSettings {
	fun method(context: Context): String = context.getSharedPreferences("installation", 0).getString("method", "system")!!

	fun save(context: Context, method: String) {
		require(method in setOf("system", "shizuku"))
		context.getSharedPreferences("installation", 0).edit { putString("method", method) }
	}
}
