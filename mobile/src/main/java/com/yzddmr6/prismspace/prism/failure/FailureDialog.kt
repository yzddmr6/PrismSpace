package com.yzddmr6.prismspace.prism.failure

import android.app.Activity
import android.app.AlertDialog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.record
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.prismResolver

/**
 * The failure carrier of Activity shells without a Compose host (the setup wizard's dialogs): the
 * same presentation as [FailureHost], shown until the user taps its action or closes it.
 */
object FailureDialog {
    @JvmStatic @JvmOverloads fun show(activity: Activity, failure: Failure, subject: String? = null, action: FailureAction? = null) {
        val recorded = failure.record()
        val res = prismResolver(activity)
        val shown = presentFailure(recorded, subject, action, res)
        val kind = failureHostKind(activity)
        val run = failureDispatch(activity, kind)(PendingFailure(0, recorded, subject, action), shown.action)
        val message = listOfNotNull(
            shown.body,
            run?.let { null } ?: failureHint(activity, kind)(shown.action),
            listOfNotNull(shown.attributionLabel, shown.codeLine(res)).joinToString(" · "),
        ).joinToString("\n\n")
        val builder = AlertDialog.Builder(activity)
            .setTitle(shown.title)
            .setMessage(message)
            .setNegativeButton(res(R.string.fail_dismiss, emptyArray()), null)
        if (run != null && shown.actionLabel != null) builder.setPositiveButton(shown.actionLabel) { _, _ -> run() }
        if (!activity.isFinishing) builder.show()
    }
}
