package app.era.m0

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Everything M0 needs to know about the phone: SoC, GPU family (Adreno vs Mali), RAM, page size… */
object DeviceProbe {

    fun run(ctx: Context): JSONObject {
        val o = JSONObject()
        o.put("manufacturer", Build.MANUFACTURER)
        o.put("model", Build.MODEL)
        o.put("soc_manufacturer", Build.SOC_MANUFACTURER)
        o.put("soc_model", Build.SOC_MODEL)
        o.put("android", Build.VERSION.RELEASE)
        o.put("sdk", Build.VERSION.SDK_INT)
        o.put("abis", Build.SUPPORTED_ABIS.joinToString())

        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        o.put("ram_total_mb", mi.totalMem / 1_048_576)
        o.put("ram_avail_mb", mi.availMem / 1_048_576)
        o.put("large_heap_mb", am.largeMemoryClass)

        // 16 KB pages matter for native libraries (SYSTEM-DESIGN.md §7.6)
        o.put("page_size", Os.sysconf(OsConstants._SC_PAGESIZE))

        val cores = Runtime.getRuntime().availableProcessors()
        o.put("cpu_cores", cores)
        o.put("cpu_max_khz", JSONArray().apply {
            for (i in 0 until cores) put(readLong("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq"))
        })

        o.put("gl", glRenderer()) // "Qualcomm | Adreno (TM) 7xx" or "ARM | Mali-G…"
        val pm = ctx.packageManager
        o.put("vulkan", pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION))
        o.put("strongbox", pm.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE))

        val power = ctx.getSystemService(PowerManager::class.java)
        o.put("thermal_status", power.currentThermalStatus)
        o.put("thermal_headroom_10s", power.getThermalHeadroom(10).toDouble())

        o.put("standby_bucket", ctx.getSystemService(UsageStatsManager::class.java).appStandbyBucket)
        o.put("secure_lock", ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        o.put("free_storage_mb", StatFs(ctx.filesDir.path).availableBytes / 1_048_576)
        o.put("a11y_enabled", a11yEnabled(ctx))
        return o
    }

    fun a11yEnabled(ctx: Context): Boolean =
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains("${ctx.packageName}/") == true

    private fun readLong(path: String): Long =
        try { File(path).readText().trim().toLong() } catch (e: Exception) { -1 }

    private fun glRenderer(): String = try {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(dpy, ver, 0, ver, 1)
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        EGL14.eglChooseConfig(dpy, attribs, 0, configs, 0, 1, num, 0)
        val glCtx = EGL14.eglCreateContext(
            dpy, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        val surf = EGL14.eglCreatePbufferSurface(
            dpy, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        EGL14.eglMakeCurrent(dpy, surf, surf, glCtx)
        val r = "${GLES20.glGetString(GLES20.GL_VENDOR)} | ${GLES20.glGetString(GLES20.GL_RENDERER)}"
        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf)
        EGL14.eglDestroyContext(dpy, glCtx)
        EGL14.eglTerminate(dpy)
        r
    } catch (e: Throwable) {
        "error:${e.javaClass.simpleName}"
    }
}
