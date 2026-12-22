package app.lody.android.runtime.rust

import android.app.Application
import app.lody.android.runtime.RoostPreferences
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Cold start asks [RustRuntimePreferences.shouldUseRust] on the main thread. Loading the 38 MB
 * `liblody_mobile_uniffi.so` there is only justified once the developer switch is on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class RustLibraryLoadingTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        UniFfiMobileClientFactory.resetProbeForTests()
        RustRuntimePreferences.resetForTests()
        RoostPreferences.setDeveloper(app, false)
        RustRuntimePreferences.setRustExposureEnabled(app, false)
    }

    @After
    fun tearDown() {
        UniFfiMobileClientFactory.resetProbeForTests()
        RustRuntimePreferences.resetForTests()
        RoostPreferences.setDeveloper(app, false)
        RustRuntimePreferences.setRustExposureEnabled(app, false)
    }

    @Test
    fun `cold start with the switch off never loads the native library`() {
        assertFalse(RustRuntimePreferences.shouldUseRust(app))
        assertFalse(UniFfiMobileClientFactory.nativeLibraryProbed)
    }

    @Test
    fun `developer mode alone or the switch alone still never loads the native library`() {
        RoostPreferences.setDeveloper(app, true)
        assertFalse(RustRuntimePreferences.shouldUseRust(app))
        assertFalse(UniFfiMobileClientFactory.nativeLibraryProbed)

        RoostPreferences.setDeveloper(app, false)
        RustRuntimePreferences.setRustExposureEnabled(app, true)
        assertFalse(RustRuntimePreferences.shouldUseRust(app))
        assertFalse(UniFfiMobileClientFactory.nativeLibraryProbed)
    }

    @Test
    fun `an open gate loads the library to confirm it and falls back when it cannot load`() {
        RoostPreferences.setDeveloper(app, true)
        RustRuntimePreferences.setRustExposureEnabled(app, true)
        // The JVM test classpath has no liblody_mobile_uniffi, like a device that cannot load it.
        assertFalse(RustRuntimePreferences.shouldUseRust(app))
        assertTrue(UniFfiMobileClientFactory.nativeLibraryProbed)
    }

    @Test
    fun `an open gate uses Rust when the library is available`() {
        RoostPreferences.setDeveloper(app, true)
        RustRuntimePreferences.setRustExposureEnabled(app, true)
        UniFfiMobileClientFactory.libraryLoadedOverride = true
        UniFfiMobileClientFactory.clientClassAvailableOverride = true
        assertTrue(RustRuntimePreferences.shouldUseRust(app))
    }
}
