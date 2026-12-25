package com.appgrowstack.purchases.play

import android.app.Activity
import android.app.Application
import android.os.Bundle

internal class AppOpeningCount {
    private var visible = 0
    private var closed = true

    fun started() {
        visible += 1
    }

    fun resumed(): Boolean = closed.also { closed = false }

    fun stopped(recreating: Boolean) {
        visible = maxOf(0, visible - 1)
        if (visible == 0 && !recreating) closed = true
    }
}

internal class AppOpenings(private val opened: () -> Unit) : Application.ActivityLifecycleCallbacks {
    private val count = AppOpeningCount()

    override fun onActivityStarted(activity: Activity) = count.started()

    override fun onActivityResumed(activity: Activity) {
        if (count.resumed()) activity.window.decorView.post(opened)
    }

    override fun onActivityStopped(activity: Activity) = count.stopped(recreating = activity.isChangingConfigurations)

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
