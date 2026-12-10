package app.lody.android.home

/** Absent = keep, null = remove, including an empty string = an explicit replacement. */
internal fun validEnvironmentKey(key: String) = key.matches(Regex("[A-Za-z_][A-Za-z0-9_]*")) && key.length <= 128
