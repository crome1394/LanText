package app.lantext.net

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Runs [check] whenever a screen of the app comes to the front. If Android refused to
 * start the computer inbox from the background, opening the app is when it may start.
 */
internal class ResumeCheck(private val check: () -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) = check()
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
