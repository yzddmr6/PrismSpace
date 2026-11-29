package com.yzddmr6.prismspace.model

import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.CancellationException

fun AndroidViewModel.interactive(context: Context, block: suspend CoroutineScope.() -> Unit) {
	viewModelScope.launch(CoroutineExceptionHandler { _, e -> handleException(context, "Prism.VM", e) }, block = block)
}

/** An interaction that crashed is PrismSpace's own defect: one record, one presentation, no class name on screen. */
private fun handleException(context: Context, tag: String, t: Throwable) {
	if (t is CancellationException) return Unit.also { Log.i(tag, "Interaction canceled: ${t.message}") }
	FailureCenter.report(context, Failure(FailureReason.Unexpected, "interaction", t.failureDetail()))
}
