package com.yzddmr6.prismspace.analytics

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.annotation.CheckResult
import org.intellij.lang.annotations.Pattern

/**
 * The analytics implementation in local process
 *
 * Created by Oasis on 2017/3/23.
 */
internal class AnalyticsImpl(context: Context) : Analytics {

	@CheckResult override fun event(@Pattern("^[a-zA-Z][a-zA-Z0-9_]*$") event: String): Analytics.Event {
		val bundle = Bundle()
		return object : Analytics.Event {
			@CheckResult override fun withRaw(key: String, value: String?) = this.also { bundle.putString(key, value ?: return@also) }
			override fun send() = reportEvent(event, bundle) }
	}

	override fun trace(key: String, value: String): Analytics = this.also { CrashReport.setProperty(key, value) }
	override fun trace(key: String, value: Int): Analytics = this.also { CrashReport.setProperty(key, value) }
	override fun trace(key: String, value: Boolean): Analytics = this.also { CrashReport.setProperty(key, value) }

	override fun report(t: Throwable) = CrashReport.logException(t)
	override fun report(message: String, t: Throwable) = DiagnosticLog.e("Prism.Crash", message, t)

	/** One record per event, under its own tag (never re-logged as a crash-report line). */
	override fun reportEvent(event: String, params: Bundle) {
		DiagnosticLog.i(EVENT_TAG, if (params.isEmpty) event else "$event ${params.toString().substring(6/* Remove leading "Bundle" */)}")
	}

	override fun setProperty(property: Analytics.Property, value: String) {
		CrashReport.setProperty(property.key, value)
	}

	init { Log.d(TAG, "Local analytics initialized for ${context.packageName}") }
}

private const val TAG = "Analytics"
private const val EVENT_TAG = "Prism.Event"
