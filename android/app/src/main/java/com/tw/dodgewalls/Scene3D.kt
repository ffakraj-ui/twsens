package com.tw.dodgewalls

import android.content.Context
import android.util.Log
import android.view.Surface
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.EntityManager
import com.google.android.filament.LightManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.View
import com.google.android.filament.Viewport
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.FilamentInstance
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer

/**
 * Real 3D scene for the corridor + wall tiles (Google Filament).
 * Fallback: if init fails, ready stays false and GameView keeps drawing the 2D corridor.
 */
class Scene3D(private val ctx: Context) {

    var ready = false
        private set

    val wallRootCount: Int get() = wallRoots.size
    val corridorRootCount: Int get() = corridorRoots.size

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var swapChain: SwapChain? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var camera: Camera? = null
    private var cameraEntity = 0

    private var assetLoader: AssetLoader? = null
    private var resourceLoader: ResourceLoader? = null
    private var provider: UbershaderProvider? = null

    private val wallRoots = ArrayList<Int>()       // root entity per tile instance
    private val corridorRoots = ArrayList<Int>()   // root entity per corridor segment

    private var surfaceW = 1
    private var surfaceH = 1

    companion object {
        /** last init error (screen par dikhaya jata hai, debugging ke liye) */
        @JvmField var lastError: String = ""
        const val MAX_TILES = 30
        const val CORRIDOR_SEGS = 9
        const val CORRIDOR_LEN = 4f
        private const val TAG = "Scene3D"
    }

    fun init(surface: Surface, w: Int, h: Int): Boolean {
        if (ready) return true
        lastError = ""
        var step = "start"
        try {
            surfaceW = maxOf(1, w)
            surfaceH = maxOf(1, h)

            step = "load"
            try { com.google.android.filament.Filament.init() } catch (t: Throwable) { }
            step = "engine"
            val e = Engine.create()
            engine = e
            renderer = e.createRenderer()
            swapChain = e.createSwapChain(surface)
            val sc = e.createScene()
            scene = sc
            val v = e.createView()
            view = v
            v.scene = sc
            // viewport set karna zaroori hai (warna view ka size 0x0 rehta hai)
            v.viewport = Viewport(0, 0, surfaceW, surfaceH)

            cameraEntity = EntityManager.get().create()
            val cam = e.createCamera(cameraEntity)
            camera = cam
            v.camera = cam

            // lights: ek key light upar se, ek fill neeche se
            val em = EntityManager.get()
            val keyEntity = em.create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(0.85f, 0.92f, 1f)
                .intensity(95000f)
                .direction(-0.35f, -0.75f, 0.55f)
                .castShadows(false)
                .build(e, keyEntity)
            sc.addEntity(keyEntity)
            val fillEntity = em.create()
            LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(0.45f, 0.7f, 0.8f)
                .intensity(30000f)
                .direction(0.25f, 0.5f, -0.8f)
                .castShadows(false)
                .build(e, fillEntity)
            sc.addEntity(fillEntity)

            val co = Renderer.ClearOptions()
            co.clear = true
            co.clearColor = doubleArrayOf(0.004, 0.018, 0.014, 1.0)
            renderer!!.setClearOptions(co)

            step = "ambient"
            // ambient light (bina iske corridor ke dark panels lagbhag kaale dikhte hain)
            val ibl = IndirectLight.Builder()
                .irradiance(1, floatArrayOf(0.42f, 0.62f, 0.66f))
                .intensity(28000f)
                .build(e)
            sc.indirectLight = ibl

            step = "fog"
            // fog: door ka corridor andhere me ghul jata hai
            val fo = v.fogOptions
            fo.enabled = true
            fo.distance = 30f
            fo.density = 0.022f
            fo.maximumOpacity = 0.70f
            fo.color = floatArrayOf(0.02f, 0.085f, 0.065f)
            fo.heightFalloff = 0.0f
            v.fogOptions = fo

            // neon strips ka glow
            val bo = v.bloomOptions
            bo.enabled = true
            bo.strength = 0.22f
            bo.threshold = true
            v.bloomOptions = bo

            step = "gltfio"
            try { com.google.android.filament.gltfio.Gltfio.init() } catch (t: Throwable) { }
            val prov = UbershaderProvider(e)
            provider = prov
            val al = AssetLoader(e, prov, EntityManager.get())
            assetLoader = al
            val rl = ResourceLoader(e)
            resourceLoader = rl

            // ---- wall tile asset: 1 asset + instances ----
            step = "assets"
            val wallBuf = readAsset("models/wall_tile.glb")
            if (wallBuf != null) {
                val a: FilamentAsset? = al.createAsset(wallBuf)
                if (a != null) {
                    rl.loadResources(a)
                    sc.addEntities(a.entities)
                    wallRoots.add(a.root)
                    for (i in 1 until MAX_TILES) {
                        val inst: FilamentInstance? = al.createInstance(a)
                        if (inst != null) {
                            wallRoots.add(inst.root)
                            sc.addEntities(inst.entities)
                        }
                    }
                }
            }

            // ---- corridor segment asset: 1 asset + instances ----
            val corBuf = readAsset("models/corridor_segment.glb")
            if (corBuf != null) {
                val a: FilamentAsset? = al.createAsset(corBuf)
                if (a != null) {
                    rl.loadResources(a)
                    sc.addEntities(a.entities)
                    corridorRoots.add(a.root)
                    for (i in 1 until CORRIDOR_SEGS) {
                        val inst: FilamentInstance? = al.createInstance(a)
                        if (inst != null) {
                            corridorRoots.add(inst.root)
                            sc.addEntities(inst.entities)
                        }
                    }
                }
            }

            if (wallRoots.isEmpty() || corridorRoots.isEmpty()) {
                lastError = "asset load failed (wall=${wallRoots.size}, corridor=${corridorRoots.size})"
                Log.w(TAG, "assets missing, 3D off")
                return false
            }

            ready = true
            return true
        } catch (t: Throwable) {
            lastError = step + ": " + (t.javaClass.simpleName) + " " + (t.message ?: "")
            Log.w(TAG, "3D init failed", t)
            ready = false
            return false
        }
    }

    private fun readAsset(path: String): ByteBuffer? {
        return try {
            val bytes = ctx.assets.open(path).use { it.readBytes() }
            val buf = ByteBuffer.allocateDirect(bytes.size)
            buf.put(bytes)
            buf.flip()
            buf
        } catch (t: Throwable) {
            Log.w(TAG, "asset read failed $path", t)
            null
        }
    }

    fun resize(w: Int, h: Int) {
        surfaceW = maxOf(1, w)
        surfaceH = maxOf(1, h)
        try { view?.viewport = Viewport(0, 0, surfaceW, surfaceH) } catch (t: Throwable) { }
    }

    /** camera: game coords (y down) -> Filament (y up) */
    fun setCamera(x: Float, yUp: Float, z: Float, roll: Float, fovDeg: Float) {
        val e = engine ?: return
        val cam = camera ?: return
        try {
            cam.setExposure(1.0f)
            cam.setProjection(
                fovDeg.toDouble(),
                surfaceW.toDouble() / surfaceH.toDouble(),
                0.05, 90.0,
                Camera.Fov.VERTICAL
            )
            val c = kotlin.math.cos(roll.toDouble()).toFloat()
            val s = kotlin.math.sin(roll.toDouble()).toFloat()
            // camera looks along +Z: local -Z = +Z  => local +Z = -Z
            // right-handed basis: camera +Z ki taraf dekhta hai (local -Z = world +Z)
            // right = (-cos, sin, 0), up = (sin, cos, 0), back = (0, 0, -1)
            val m = floatArrayOf(
                -c, s, 0f, 0f,       // right
                s, c, 0f, 0f,        // up
                0f, 0f, -1f, 0f,     // back
                x, yUp, z, 1f        // position
            )
            val tm = e.transformManager
            tm.setTransform(tm.getInstance(cameraEntity), m)
        } catch (t: Throwable) { }
    }

    /** one wall tile: centre x, centre y (Filament, y up), world z, size */
    fun setTile(i: Int, x: Float, y: Float, z: Float, sx: Float, sy: Float) {
        val e = engine ?: return
        if (i < 0 || i >= wallRoots.size) return
        try {
            val tm = e.transformManager
            val m = floatArrayOf(
                sx, 0f, 0f, 0f,
                0f, sy, 0f, 0f,
                0f, 0f, 1f, 0f,
                x, y, z, 1f
            )
            tm.setTransform(tm.getInstance(wallRoots[i]), m)
        } catch (t: Throwable) { }
    }

    fun hideTile(i: Int) {
        setTile(i, 0f, -999f, 0f, 0.001f, 0.001f)
    }

    /** corridor segments tile along Z; halfH = game H, halfW = game W */
    fun setCorridor(camZ: Float, halfW: Float, halfH: Float) {
        val e = engine ?: return
        try {
            val tm = e.transformManager
            val base = kotlin.math.floor((camZ / CORRIDOR_LEN).toDouble()).toFloat() * CORRIDOR_LEN - CORRIDOR_LEN
            val sx = (2f * halfW) / 3.2f
            val sy = (2f * halfH) / 3.4f
            for (k in 0 until corridorRoots.size) {
                val z = base + k * CORRIDOR_LEN
                // model: length along X (4), width along Z (3.2), height Y 0..3.4, floor y=0
                val m = floatArrayOf(
                    0f, 0f, -1f, 0f,
                    0f, sy, 0f, 0f,
                    sx, 0f, 0f, 0f,
                    0f, -halfH, z, 1f
                )
                tm.setTransform(tm.getInstance(corridorRoots[k]), m)
            }
        } catch (t: Throwable) { }
    }

    fun render(frameNanos: Long) {
        if (!ready) return
        try {
            val r = renderer ?: return
            val sc = swapChain ?: return
            val v = view ?: return
            if (r.beginFrame(sc, frameNanos)) {
                r.render(v)
                r.endFrame()
            }
        } catch (t: Throwable) { }
    }

    fun release() {
        ready = false
        try { engine?.destroyRenderer(renderer!!) } catch (t: Throwable) { }
        try { engine?.destroyView(view!!) } catch (t: Throwable) { }
        try { engine?.destroyScene(scene!!) } catch (t: Throwable) { }
        try { engine?.destroySwapChain(swapChain!!) } catch (t: Throwable) { }
        try { assetLoader?.destroy() } catch (t: Throwable) { }
        try { provider?.destroy() } catch (t: Throwable) { }
        try { resourceLoader?.destroy() } catch (t: Throwable) { }
        try { engine?.destroy() } catch (t: Throwable) { }
        renderer = null
        view = null
        scene = null
        swapChain = null
        engine = null
    }
}
