package com.appgrowstack.review.android

import android.app.Activity
import com.appgrowstack.review.ReviewAbandonment
import com.appgrowstack.review.ReviewAskOutcome
import com.appgrowstack.review.ReviewPrompt
import com.google.android.gms.tasks.Task
import com.google.android.play.core.review.ReviewManagerFactory
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

public class PlayReviewPrompt(private val activity: () -> Activity?) : ReviewPrompt {
    override suspend fun show(): ReviewAskOutcome {
        val host = activity()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return ReviewAskOutcome.Abandoned(ReviewAbandonment.NO_HOST)
        val manager = ReviewManagerFactory.create(host)
        val info = manager.requestReviewFlow().awaitResult()
        if (host.isFinishing || host.isDestroyed) return ReviewAskOutcome.Abandoned(ReviewAbandonment.INTERRUPTED)
        manager.launchReviewFlow(host, info).awaitResult()
        return ReviewAskOutcome.Requested
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        val error = task.exception
        if (error != null) continuation.resumeWithException(error) else continuation.resume(task.result)
    }
}
