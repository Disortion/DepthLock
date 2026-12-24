package com.depthlock.xposed

import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.depthlock.xposed.data.DepthContract
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * LSPosed hook for com.android.systemui (AOSP + Samsung One UI 7 / Duhan ROM).
 * Layers the segmented wallpaper foreground above the lock screen clock container
 * and below notifications.
 */
class DepthLockHook : IXposedHookLoadPackage {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayRef: WeakReference<ImageView>? = null
    private var appContextRef: WeakReference<Context>? = null
    private var observerRegistered = false

    @Volatile private var enabled = true
    @Volatile private var hideOnAod = true
    @Volatile private var fadeOnShade = true
    @Volatile private var offsetPx = 0
    @Volatile private var opacityPercent = 100
    @Volatile private var lastDozeAmount = 0f
    @Volatile private var lastShadeExpansion = 0f

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != SYSTEM_UI_PACKAGE) return
        XposedBridge.log("$TAG: Loaded in SystemUI")

        hookNotificationShadeWindow(lpparam.classLoader)
        hookDozeTransitions(lpparam.classLoader)
        hookPanelExpansion(lpparam.classLoader)
    }

    private fun hookNotificationShadeWindow(cl: ClassLoader) {
        val candidates = listOf(
            "com.android.systemui.shade.NotificationShadeWindowView",
            "com.android.systemui.statusbar.phone.NotificationShadeWindowView"
        )
        for (className in candidates) {
            val clazz = XposedHelpers.findClassIfExists(className, cl) ?: continue
            XposedHelpers.findAndHookMethod(
                clazz,
                "onFinishInflate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val root = param.thisObject as? ViewGroup ?: return
                        // Defer slightly so One UI FaceWidget / clock views finish attaching
                        root.post { installOverlay(root) }
                    }
                }
            )
            XposedBridge.log("$TAG: Hooked $className.onFinishInflate")
            return
        }
        XposedBridge.log("$TAG: Could not find NotificationShadeWindowView")
    }

    private fun hookDozeTransitions(cl: ClassLoader) {
        val candidates = listOf(
            "com.android.systemui.statusbar.NotificationShadeDepthController",
            "com.android.systemui.shade.NotificationShadeWindowControllerImpl",
            "com.android.systemui.doze.DozeTriggers"
        )
        for (className in candidates) {
            val clazz = XposedHelpers.findClassIfExists(className, cl) ?: continue
            try {
                XposedBridge.hookAllMethods(clazz, "setDozeAmount", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val amount = (param.args.firstOrNull() as? Number)?.toFloat() ?: return
                        lastDozeAmount = amount
                        updateOverlayVisibility()
                    }
                })
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: doze hook skipped on $className: ${t.message}")
            }
        }
    }

    private fun hookPanelExpansion(cl: ClassLoader) {
        val candidates = listOf(
            "com.android.systemui.shade.ShadeViewController",
            "com.android.systemui.shade.NotificationPanelViewController",
            "com.android.systemui.statusbar.phone.NotificationPanelViewController"
        )
        for (className in candidates) {
            val clazz = XposedHelpers.findClassIfExists(className, cl) ?: continue
            try {
                XposedBridge.hookAllMethods(clazz, "setQsExpansion", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val fraction = (param.args.firstOrNull() as? Number)?.toFloat() ?: return
                        lastShadeExpansion = fraction
                        updateOverlayVisibility()
                    }
                })
                return
            } catch (_: Throwable) {
                // Continue trying other candidates
            }
        }
    }

    private fun findByAnyId(root: ViewGroup, names: List<String>): View? {
        val res = root.context.resources
        for (name in names) {
            val id = res.getIdentifier(name, "id", SYSTEM_UI_PACKAGE)
            if (id != 0) {
                val found = root.findViewById<View>(id)
                if (found != null) {
                    XposedBridge.log("$TAG: Matched view id '$name' -> ${found.javaClass.simpleName}")
                    return found
                }
            }
        }
        return null
    }

    private fun findByNameSubstring(view: View, keywords: List<String>): View? {
        if (view.id != View.NO_ID) {
            val entryName = runCatching { view.resources.getResourceEntryName(view.id) }.getOrNull()
            if (entryName != null && keywords.any { entryName.contains(it, ignoreCase = true) }) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val hit = findByNameSubstring(view.getChildAt(i), keywords)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun installOverlay(root: ViewGroup) {
        val ctx = root.context
        appContextRef = WeakReference(ctx)

        if (root.findViewWithTag<View>(OVERLAY_TAG) != null) return

        val overlay = ImageView(ctx).apply {
            tag = OVERLAY_TAG
            scaleType = ImageView.ScaleType.CENTER_CROP
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        // Include both Samsung One UI 7 (FaceWidget / Keyguard) and AOSP resource names.
        val clockView = findByAnyId(
            root,
            listOf(
                "facewidget_clock_container",
                "keyguard_facewidget_container",
                "keyguard_clock_holder",
                "keyguard_clock_container",
                "keyguard_status_view"
            )
        ) ?: findByNameSubstring(root, listOf("facewidget_clock", "clock_container", "keyguard_status"))

        val scrollerView = findByAnyId(
            root,
            listOf(
                "notification_stack_scroller",
                "keyguard_notification_icon_container",
                "notification_panel"
            )
        ) ?: findByNameSubstring(root, listOf("notification_stack_scroller"))

        val targetParent: ViewGroup
        val insertIndex: Int

        when {
            clockView?.parent is ViewGroup -> {
                targetParent = clockView.parent as ViewGroup
                insertIndex = (targetParent.indexOfChild(clockView) + 1).coerceAtMost(targetParent.childCount)
            }
            scrollerView?.parent is ViewGroup -> {
                targetParent = scrollerView.parent as ViewGroup
                insertIndex = targetParent.indexOfChild(scrollerView).coerceAtLeast(0)
            }
            else -> {
                targetParent = root
                insertIndex = 0
            }
        }

        targetParent.addView(overlay, insertIndex, lp)
        overlayRef = WeakReference(overlay)
        XposedBridge.log("$TAG: Installed overlay in ${targetParent.javaClass.simpleName} at index $insertIndex")

        registerObservers(ctx)
        reloadConfigAndMask()
    }

    private fun registerObservers(ctx: Context) {
        if (observerRegistered) return
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                reloadConfigAndMask()
            }
        }
        try {
            ctx.contentResolver.registerContentObserver(DepthContract.CONFIG_URI, true, observer)
            ctx.contentResolver.registerContentObserver(DepthContract.MASK_URI, true, observer)
            observerRegistered = true
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed to register ContentObserver: ${t.message}")
        }
    }

    private fun reloadConfigAndMask() {
        val ctx = appContextRef?.get() ?: return
        ioExecutor.execute {
            try {
                ctx.contentResolver.query(DepthContract.CONFIG_URI, null, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        val value = c.getString(1)
                        when (key) {
                            DepthContract.KEY_ENABLED -> enabled = value.toBooleanStrictOrNull() ?: true
                            DepthContract.KEY_HIDE_ON_AOD -> hideOnAod = value.toBooleanStrictOrNull() ?: true
                            DepthContract.KEY_FADE_ON_SHADE -> fadeOnShade = value.toBooleanStrictOrNull() ?: true
                            DepthContract.KEY_OFFSET_PX -> offsetPx = value.toIntOrNull() ?: 0
                            DepthContract.KEY_OPACITY -> opacityPercent = value.toIntOrNull() ?: 100
                        }
                    }
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: Config query failed: ${t.message}")
            }

            val bitmap: Bitmap? = try {
                ctx.contentResolver.openInputStream(DepthContract.MASK_URI)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: Mask load failed: ${t.message}")
                null
            }

            mainHandler.post {
                val view = overlayRef?.get() ?: return@post
                if (bitmap != null) {
                    view.setImageBitmap(bitmap)
                }
                view.translationY = offsetPx.toFloat()
                updateOverlayVisibility()
            }
        }
    }

    private fun updateOverlayVisibility() {
        mainHandler.post {
            val view = overlayRef?.get() ?: return@post
            if (!enabled || view.drawable == null) {
                view.visibility = View.GONE
                return@post
            }

            var alpha = opacityPercent / 100f
            if (hideOnAod && lastDozeAmount > 0.05f) {
                alpha *= (1f - lastDozeAmount).coerceIn(0f, 1f)
            }
            if (fadeOnShade && lastShadeExpansion > 0.05f) {
                alpha *= (1f - lastShadeExpansion * 1.4f).coerceIn(0f, 1f)
            }

            view.alpha = alpha
            view.visibility = if (alpha > 0.01f) View.VISIBLE else View.GONE
        }
    }

    companion object {
        private const val TAG = "DepthLock"
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val OVERLAY_TAG = "depthlock_foreground_overlay"
    }
}
