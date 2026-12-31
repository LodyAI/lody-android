package app.lody.android.firstrun

import android.content.res.Resources
import app.lody.android.R
import app.lody.android.auth.LastLoginMethod

/** How to sign in on the computer so that it joins this account. */
internal fun signInHint(resources: Resources, email: String, method: LastLoginMethod?): String = when {
    // A relay address is Apple's, and nobody recognizes theirs.
    email.endsWith("@privaterelay.appleid.com", ignoreCase = true) ->
        resources.getString(R.string.first_run_connect_sign_in_with, LastLoginMethod.Apple.name)
    method == null || method == LastLoginMethod.Email ->
        resources.getString(R.string.first_run_connect_sign_in_as, email)
    else -> resources.getString(R.string.first_run_connect_sign_in_with_as, method.name, email)
}
