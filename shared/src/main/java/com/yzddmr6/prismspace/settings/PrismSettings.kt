package com.yzddmr6.prismspace.settings

import android.content.Context
import android.database.ContentObserver
import androidx.annotation.StringRes
import com.yzddmr6.prismspace.shared.R
import com.yzddmr6.prismspace.settings.AppSettings

class PrismSettings(private val context: Context) {

	inner class DynamicShortcutLabel: BooleanSetting(R.string.setting_dynamic_shortcut_label)

	open inner class BooleanSetting(@StringRes prefKeyStringRes: Int, singleUser: Boolean = true)
		: PrismSetting<Boolean>(prefKeyStringRes, singleUser) {

		open val enabled get() = mAppSettings.getBoolean(this)
		open fun set(value: Boolean) = mAppSettings.set(this, value)
	}

	open inner class PrismSetting<T>(override val prefKeyResId: Int, override val isSingleUser: Boolean) : AppSettings.AppSetting<T> {
		/** Use [android.content.ContentResolver.unregisterContentObserver] to unregister. */
		fun registerObserver(observer: ContentObserver) = mAppSettings.registerObserver(this, observer)
	}

	val singleUserRootUri; get() = mAppSettings.singleUserRootUri

	private val mAppSettings = AppSettings(context)
}

