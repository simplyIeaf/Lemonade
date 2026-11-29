package com.leaf.lemonade.render

import android.content.Context
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.leaf.lemonade.core.OutputLog

class WgpuView(ctx: Context, private val renderer: SceneRenderer, private val onFailed: (String) -> Unit) :
    SurfaceView(ctx), SurfaceHolder.Callback {
    @Volatile private var running = false
    @Volatile private var width = 1
    @Volatile private var height = 1
    private var thread: Thread? = null
    private var ready = false

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val frame = holder.surfaceFrame
        width = frame.width().coerceAtLeast(1)
        height = frame.height().coerceAtLeast(1)
        val status = try {
            WgpuNative.init(holder.surface, width, height, com.leaf.lemonade.core.Settings.activeMsaa)
        } catch (t: Throwable) {
            "error:${t.message}"
        }
        if (!status.startsWith("ok:")) {
            OutputLog.warn("wgpu renderer unavailable ($status); using OpenGL ES")
            post { onFailed(status) }
            return
        }
        android.util.Log.i("LemonadeGfx", "wgpu renderer: ${status.removePrefix("ok:")}")
        renderer.wgpuReset()
        ready = true
        running = true
        thread = Thread({
            var counter = 0
            while (running) {
                val drawn = try {
                    renderer.wgpuFrame(width, height)
                } catch (t: Throwable) {
                    OutputLog.error("wgpu frame failed: $t")
                    false
                }
                if (!drawn) {
                    try { Thread.sleep(8) } catch (_: InterruptedException) { }
                }
                if (++counter % 30 == 0) {
                    val err = try { WgpuNative.lastError() } catch (_: Throwable) { "" }
                    if (err.isNotBlank()) OutputLog.error("wgpu: " + err.trim().take(600))
                }
            }
        }, "wgpu-render").also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        if (ready) WgpuNative.resize(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        thread?.join()
        thread = null
        if (ready) WgpuNative.destroy()
        ready = false
    }
}
