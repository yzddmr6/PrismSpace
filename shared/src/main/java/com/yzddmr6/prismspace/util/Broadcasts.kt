package com.yzddmr6.prismspace.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log

inline fun receiver(crossinline onReceive: Context.(Intent) -> Unit) = object: BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) = onReceive.invoke(context, intent)
}

fun sendProtectedBroadcastInternally(context: Context, intent: Intent) {
	val myUid = Process.myUid()
	context.packageManager.queryBroadcastReceivers(intent, 0).filter { it.activityInfo.applicationInfo.uid == myUid }.forEach {
		try {
			val clazz = Class.forName(it.activityInfo.name)
			if (BroadcastReceiver::class.java.isAssignableFrom(clazz))
				(clazz.newInstance() as BroadcastReceiver).onReceive(context, intent)
		} catch (e: ClassNotFoundException) { Log.e(TAG, "Error sending internal broadcast", e) }}
}

private const val TAG = "Prism.Broadcast"
