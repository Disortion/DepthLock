package com.depthlock.xposed

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import com.depthlock.xposed.data.DepthContract
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.util.concurrent.Executors

/** Draws only the cut-out subject directly above the system (Samsung / AOSP) lock screen clock. */
class DepthLockHook : IXposedHookLoadPackage {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var root: ViewGroup? = null
    private var overlay: ImageView? = null
    private var clock: View? = null
    private var bouncer: View? = null
    private var lastSearch = 0L
    private var placing = false
    private var observing = false
    private var retries = 0
    private var lastStatus = ""
    private var dumpedAt = 0L
    private var dumps = 0

    private var enabled = true
    private var hideOnAod = true
    private var offsetX = 0f
    private var offsetY = 0f
    private var scale = 1f
    private var opacity = 100

    private val reload = Runnable { load() }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        try { update() } catch (t: Throwable) { XposedBridge.log("$TAG: update failed: $t") }
        true
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != SYSTEM_UI) return
        XposedBridge.log("$TAG: loaded in SystemUI (diagnostic build)")
        val names = listOf(
            "com.android.systemui.shade.NotificationShadeWindowView",
            "com.android.systemui.statusbar.phone.NotificationShadeWindowView"
        )
        for (name in names) {
            val clazz = XposedHelpers.findClassIfExists(name, lpparam.classLoader) ?: continue
            val hooks = XposedBridge.hookAllMethods(clazz, "onAttachedToWindow", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) = attach(param.thisObject as ViewGroup)
            }) + XposedBridge.hookAllMethods(clazz, "onFinishInflate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as ViewGroup
                    view.post { attach(view) }
                }
            })
            if (hooks.isNotEmpty()) {
                XposedBridge.log("$TAG: hooked $name")
                return
            }
        }
        XposedBridge.log("$TAG: NotificationShadeWindowView not found")
    }

    private fun attach(view: ViewGroup) {
        if (root === view) return
        root = view
        clock = null
        overlay = ImageView(view.context).apply {
            id = View.generateViewId()
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.INVISIBLE
        }
        view.viewTreeObserver.addOnPreDrawListener(preDraw)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                v.viewTreeObserver.addOnPreDrawListener(preDraw)
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_UNLOCKED) }
        view.context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = load()
        }, filter)
        load()
    }

    private fun find(view: View, keys: List<String>): View? {
        if (view.id != View.NO_ID) {
            val name = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
            if (name != null && keys.any { name.contains(it) }) return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) find(view.getChildAt(i), keys)?.let { return it }
        }
        return null
    }

    private fun findClass(view: View, key: String): View? {
        if (view.javaClass.name.contains(key) && view.isShown) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findClass(view.getChildAt(i), key)?.let { return it }
        }
        return null
    }

    private fun contains(parent: View, child: View): Boolean =
        generateSequence(child) { it.parent as? View }.any { it === parent }

    private fun update() {
        val r = root ?: return
        val view = overlay ?: return

        diagnose(r, view)

        var c = clock
        if (c == null || !c.isAttachedToWindow || !c.isShown) {
            val now = SystemClock.uptimeMillis()
            if (now - lastSearch > 500) {
                lastSearch = now
                c = CLOCK_IDS.firstNotNullOfOrNull { key -> find(r, listOf(key))?.takeIf { it.isShown } }
                    ?: CLOCK_CLASSES.firstNotNullOfOrNull { key -> findClass(r, key) }
                bouncer = find(r, listOf("keyguard_pin_view", "keyguard_pattern_view", "keyguard_password_view"))
                if (c !== clock) XposedBridge.log("$TAG: clock view = ${c?.javaClass?.name}")
                clock = c
            }
        }
        val branch: View
        val parent: ViewGroup
        if (c == null) {
            // Clock not identified: draw on top of the whole lock screen so the object still shows
            parent = r
            branch = (r.childCount - 1 downTo 0).map { r.getChildAt(it) }.firstOrNull { it !== view } ?: return
        } else {
            // Find the level where the clock and notifications split, and sit just above the clock there
            val scroller = find(r, listOf("notification_stack_scroller"))
            var child: View = c
            var group = child.parent as? ViewGroup ?: return
            while (group !== r && (group is LinearLayout || scroller == null || !contains(group, scroller))) {
                child = group
                group = child.parent as? ViewGroup ?: return
            }
            branch = child
            parent = group
        }

        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        r.display?.getRealMetrics(metrics) ?: return
        val w = metrics.widthPixels
        val h = metrics.heightPixels

        if (view.parent !== parent || parent.indexOfChild(view) < parent.indexOfChild(branch)) {
            if (!placing) {
                placing = true
                r.post {
                    placing = false
                    (view.parent as? ViewGroup)?.removeView(view)
                    val index = parent.indexOfChild(branch)
                    if (index >= 0) parent.addView(view, index + 1, ViewGroup.LayoutParams(w, h))
                }
            }
            return
        }

        // Follow the real clock: fade and hide together with it
        var alpha = opacity / 100f
        var v: View? = c
        while (v != null && v !== parent) {
            alpha *= v.alpha
            v = v.parent as? View
        }
        val keyguard = r.context.getSystemService(KeyguardManager::class.java)
        val aod = r.display?.state != Display.STATE_ON
        val show = enabled && view.drawable != null && keyguard.isKeyguardLocked &&
            (c?.isShown ?: (bouncer?.isShown != true)) && !(hideOnAod && aod)

        val location = IntArray(2)
        parent.getLocationOnScreen(location)
        val x = offsetX * w - location[0] - view.left
        val y = offsetY * h - location[1] - view.top

        if (view.translationX != x) view.translationX = x
        if (view.translationY != y) view.translationY = y
        if (view.translationZ != branch.z) view.translationZ = branch.z
        if (view.scaleX != scale) { view.scaleX = scale; view.scaleY = scale }
        if (view.alpha != alpha) view.alpha = alpha
        val visibility = if (show) View.VISIBLE else View.INVISIBLE
        if (view.visibility != visibility) view.visibility = visibility
    }

    /** Logs why the object is or isn't drawn, and the lock screen view tree a few times. */
    private fun diagnose(r: ViewGroup, view: ImageView) {
        val locked = r.context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val status = "locked=$locked enabled=$enabled image=${view.drawable != null} " +
            "clock=${clock?.javaClass?.name} clockShown=${clock?.isShown} " +
            "parent=${view.parent?.javaClass?.name} visible=${view.visibility == View.VISIBLE} " +
            "display=${r.display?.state}"
        if (status != lastStatus) {
            lastStatus = status
            XposedBridge.log("$TAG: $status")
        }
        val now = SystemClock.uptimeMillis()
        if (locked && r.isShown && dumps < 3 && now - dumpedAt > 10000) {
            dumpedAt = now
            dumps++
            XposedBridge.log("$TAG: --- view tree $dumps ---")
            dump(r, 0)
        }
    }

    private fun dump(view: View, depth: Int) {
        val name = if (view.id == View.NO_ID) "-" else
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("?")
        XposedBridge.log("$TAG: ${" ".repeat(depth)}${view.javaClass.name} id=$name " +
            "vis=${view.visibility} size=${view.width}x${view.height}")
        if (view is ViewGroup && view.visibility == View.VISIBLE) {
            for (i in 0 until view.childCount) dump(view.getChildAt(i), depth + 1)
        }
    }

    private fun load() {
        val ctx = root?.context ?: return
        main.removeCallbacks(reload)
        io.execute {
            var values: Map<String, String>? = null
            var bitmap: Bitmap? = null
            try {
                val resolver = ctx.contentResolver
                if (!observing) {
                    val observer = object : ContentObserver(main) {
                        override fun onChange(selfChange: Boolean) = load()
                    }
                    resolver.registerContentObserver(DepthContract.CONFIG_URI, true, observer)
                    resolver.registerContentObserver(DepthContract.MASK_URI, true, observer)
                    observing = true
                }
                values = resolver.query(DepthContract.CONFIG_URI, null, null, null, null)?.use { c ->
                    buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) }
                }
                bitmap = resolver.openInputStream(DepthContract.MASK_URI)?.use { BitmapFactory.decodeStream(it) }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: load failed: $t")
            }
            main.post {
                values?.let { m ->
                    enabled = m[DepthContract.KEY_ENABLED]?.toBoolean() ?: true
                    hideOnAod = m[DepthContract.KEY_HIDE_ON_AOD]?.toBoolean() ?: true
                    offsetX = m[DepthContract.KEY_OFFSET_X]?.toFloatOrNull() ?: 0f
                    offsetY = m[DepthContract.KEY_OFFSET_Y]?.toFloatOrNull() ?: 0f
                    scale = m[DepthContract.KEY_SCALE]?.toFloatOrNull() ?: 1f
                    opacity = m[DepthContract.KEY_OPACITY]?.toIntOrNull() ?: 100
                }
                if (bitmap != null) {
                    overlay?.setImageBitmap(bitmap)
                    retries = 0
                } else if (retries++ < 10) {
                    // The app's provider may not be up yet right after boot
                    main.postDelayed(reload, 3000)
                }
                root?.invalidate()
            }
        }
    }

    companion object {
        private const val TAG = "DepthLock"
        private const val SYSTEM_UI = "com.android.systemui"
        private val CLOCK_CLASSES = listOf("FaceWidgetClock", "SecKeyguardStatusView", "KeyguardStatusView")
        private val CLOCK_IDS = listOf(
            "facewidget_clock", "keyguard_clock_container", "lockscreen_clock",
            "keyguard_clock", "clock_container", "keyguard_status"
        )
    }
}
