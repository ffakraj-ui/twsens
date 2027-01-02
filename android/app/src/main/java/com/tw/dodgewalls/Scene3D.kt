package com.tw.dodgewalls

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.util.Log
import android.view.Surface
import com.google.android.filament.Box
import com.google.android.filament.Camera
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Renderer
import com.google.android.filament.Scene
import com.google.android.filament.SwapChain
import com.google.android.filament.Texture
import com.google.android.filament.TextureSampler
import com.google.android.filament.VertexBuffer
import com.google.android.filament.View
import com.google.android.filament.Viewport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * Filament 3D scene.
 * - apna material: assets/tw_panel.filamat (matc se compile, unlit + texture)
 * - apne mesh: assets/models (corridor.bin, wall.bin) - GLB se nikale positions/uvs/indices
 * - GLB ki textures: assets/tex (corridor_0/1, wall_0/1 png)
 * gltfio use nahi hota.
 */
class Scene3D(private val ctx: Context) {

    var ready = false
        private set

    private var engine: Engine? = null
    private var renderer: Renderer? = null
    private var swapChain: SwapChain? = null
    private var scene: Scene? = null
    private var view: View? = null
    private var camera: Camera? = null
    private var cameraEntity = 0
    private var material: Material? = null
    private var whiteTex: Texture? = null
    private val allTextures = ArrayList<Texture>()

    private class Part(
        val vb: VertexBuffer,
        val ib: IndexBuffer,
        val indexCount: Int,
        val matId: Int,
        val tx: Float, val ty: Float, val tz: Float
    )

    private class Model(
        val parts: ArrayList<Part>,
        val matCount: Int,
        val tint: Array<FloatArray>,
        val texOf: IntArray
    )

    private var corridorModel: Model? = null
    private var wallModel: Model? = null

    private val miCorr = ArrayList<MaterialInstance>()
    private val miWall = ArrayList<MaterialInstance>()
    private val corridorEntities = ArrayList<Int>()
    private val wallEntities = ArrayList<Int>()

    private var surfaceW = 1
    private var surfaceH = 1

    // style: hue shift + colour multipliers for the corridor / wall, and the clear colour
    private var corrMul = floatArrayOf(1f, 1f, 1f)
    private var wallMul = floatArrayOf(1f, 1f, 1f)
    private val corrBmp = ArrayList<Bitmap>()
    private val wallBmp = ArrayList<Bitmap>()
    private val corrTexNow = ArrayList<Texture>()
    private val wallTexNow = ArrayList<Texture>()
    private val oneMul = floatArrayOf(1f, 1f, 1f)
    private val texSampler = TextureSampler(
        TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR,
        TextureSampler.WrapMode.REPEAT
    )

    companion object {
        @JvmField var lastError: String = ""
        const val MAX_TILES = 30
        const val CORRIDOR_SEGS = 9
        const val CORRIDOR_LEN = 4f
        private const val TAG = "Scene3D"
    }

    // ------------------------------------------------------------------ init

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
            v.viewport = Viewport(0, 0, surfaceW, surfaceH)

            cameraEntity = EntityManager.get().create()
            val cam = e.createCamera(cameraEntity)
            camera = cam
            v.camera = cam

            val co = Renderer.ClearOptions()
            co.clear = true
            co.clearColor = floatArrayOf(0.004f, 0.018f, 0.014f, 1.0f)
            renderer!!.setClearOptions(co)

            step = "material"
            val matBytes = readAsset("tw_panel.filamat")
            if (matBytes == null) { lastError = "filamat missing"; return false }
            val mat = Material.Builder().payload(matBytes, matBytes.remaining()).build(e)
            material = mat

            step = "textures"
            whiteTex = solidTexture(e, 255, 255, 255)
            for (i in 0..1) readBitmap("tex/corridor_$i.png")?.let { corrBmp.add(it) }
            for (i in 0..1) readBitmap("tex/wall_$i.png")?.let { wallBmp.add(it) }
            for (b in corrBmp) corrTexNow.add(textureFrom(e, b))
            for (b in wallBmp) wallTexNow.add(textureFrom(e, b))
            val corrTex = corrTexNow
            val wallTex = wallTexNow

            step = "models"
            val cm = buildModel(e, "models/corridor.bin", corrTex) ?: run { lastError = "corridor model"; return false }
            val wm = buildModel(e, "models/wall.bin", wallTex) ?: run { lastError = "wall model"; return false }
            corridorModel = cm
            wallModel = wm

            step = "instances"
            val sampler = TextureSampler(
                TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR,
                TextureSampler.WrapMode.REPEAT
            )
            fun mk(mi: MaterialInstance, md: Model, m: Int) {
                val t = if (md.texOf[m] >= 0) {
                    if (md === cm) corrTex.getOrNull(md.texOf[m]) ?: whiteTex!! else wallTex.getOrNull(md.texOf[m]) ?: whiteTex!!
                } else whiteTex!!
                mi.setParameter("baseColorMap", t, sampler)
                setTint(mi, md.tint[m], 1f, oneMul)
            }
            for (k in 0 until CORRIDOR_SEGS) {
                for (m in 0 until cm.matCount) {
                    val mi = mat.createInstance(); mk(mi, cm, m); miCorr.add(mi)
                }
            }
            for (k in 0 until MAX_TILES) {
                for (m in 0 until wm.matCount) {
                    val mi = mat.createInstance(); mk(mi, wm, m); miWall.add(mi)
                }
            }
            addInstances(e, cm, miCorr, corridorEntities)
            addInstances(e, wm, miWall, wallEntities)

            ready = true
            return true
        } catch (t: Throwable) {
            lastError = "$step: ${t.javaClass.simpleName} ${t.message ?: ""}"
            Log.w(TAG, "3D init failed", t)
            ready = false
            return false
        }
    }

    private fun setTint(mi: MaterialInstance, tint: FloatArray, shade: Float, mul: FloatArray) {
        mi.setParameter("tint", tint[0] * shade * mul[0], tint[1] * shade * mul[1], tint[2] * shade * mul[2], 1f)
    }

    // ------------------------------------------------------------ asset load

    private fun readAsset(path: String): ByteBuffer? = try {
        val bytes = ctx.assets.open(path).use { it.readBytes() }
        val buf = ByteBuffer.allocateDirect(bytes.size)
        buf.put(bytes)
        buf.flip()
        buf
    } catch (t: Throwable) { null }

    private fun readBitmap(path: String): Bitmap? = try {
        BitmapFactory.decodeStream(ctx.assets.open(path))
    } catch (t: Throwable) { null }

    private fun solidTexture(e: Engine, r: Int, g: Int, b: Int): Texture {
        val tex = Texture.Builder()
            .width(1).height(1).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.RGBA8)
            .build(e)
        val buf = ByteBuffer.allocateDirect(4)
        buf.put(r.toByte()); buf.put(g.toByte()); buf.put(b.toByte()); buf.put(255.toByte())
        buf.flip()
        tex.setImage(e, 0, Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE))
        allTextures.add(tex)
        return tex
    }

    private fun textureFrom(e: Engine, bmp: Bitmap): Texture {
        val b = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
        val tex = Texture.Builder()
            .width(b.width).height(b.height).levels(1)
            .sampler(Texture.Sampler.SAMPLER_2D)
            .format(Texture.InternalFormat.SRGB8_A8)
            .build(e)
        val buf = ByteBuffer.allocateDirect(b.width * b.height * 4)
        b.copyPixelsToBuffer(buf)
        buf.flip()
        tex.setImage(e, 0, Texture.PixelBufferDescriptor(buf, Texture.Format.RGBA, Texture.Type.UBYTE))
        allTextures.add(tex)
        return tex
    }

    // ----------------------------------------------------------- model parse

    private fun buildModel(e: Engine, path: String, textures: ArrayList<Texture>): Model? {
        val raw = readAsset(path) ?: return null
        raw.order(ByteOrder.LITTLE_ENDIAN)
        val matCount = raw.int
        val matTex = IntArray(matCount)
        val matTint = Array(matCount) { FloatArray(4) }
        for (i in 0 until matCount) {
            val tex = raw.int
            matTex[i] = tex
            val bcf = FloatArray(4) { raw.float }
            val em = FloatArray(4) { raw.float }
            val metal = raw.float
            val rough = raw.float
            // flat tint (bin me pehle se texture ka average color + emissive bhara hai)
            // tint sirf multiplier hai (color vertex me baked hai)
            matTint[i][0] = (bcf[0] + em[0]).coerceIn(0f, 1.5f)
            matTint[i][1] = (bcf[1] + em[1]).coerceIn(0f, 1.5f)
            matTint[i][2] = (bcf[2] + em[2]).coerceIn(0f, 1.5f)
            matTint[i][3] = 1f
        }

        val parts = ArrayList<Part>()
        val partCount = raw.int
        for (i in 0 until partCount) {
            val matId = raw.int
            val tx = raw.float; val ty = raw.float; val tz = raw.float
            val vc = raw.int
            val ic = raw.int
            val pos = FloatArray(vc * 3); for (k in pos.indices) pos[k] = raw.float
            for (k in 0 until vc * 3) raw.float    // normals (unlit me zaroorat nahi)
            val uv = FloatArray(vc * 2); for (k in uv.indices) uv[k] = raw.float
            val col = FloatArray(vc * 3); for (k in col.indices) col[k] = raw.float
            val idx = IntArray(ic); for (k in idx.indices) idx[k] = raw.int

            // vertex color -> UBYTE4 (normalized)
            val cb = ByteBuffer.allocateDirect(vc * 4)
            for (k in 0 until vc) {
                cb.put((col[k * 3] * 255f).toInt().coerceIn(0, 255).toByte())
                cb.put((col[k * 3 + 1] * 255f).toInt().coerceIn(0, 255).toByte())
                cb.put((col[k * 3 + 2] * 255f).toInt().coerceIn(0, 255).toByte())
                cb.put(255.toByte())
            }
            cb.position(0)

            val vb = VertexBuffer.Builder()
                .vertexCount(vc)
                .bufferCount(3)
                .attribute(VertexBuffer.VertexAttribute.POSITION, 0, VertexBuffer.AttributeType.FLOAT3, 0, 12)
                .attribute(VertexBuffer.VertexAttribute.UV0, 1, VertexBuffer.AttributeType.FLOAT2, 0, 8)
                .attribute(VertexBuffer.VertexAttribute.COLOR, 2, VertexBuffer.AttributeType.UBYTE4, 0, 4)
                .normalized(VertexBuffer.VertexAttribute.COLOR)
                .build(e)
            vb.setBufferAt(e, 0, floatBuf(pos))
            vb.setBufferAt(e, 1, floatBuf(uv))
            vb.setBufferAt(e, 2, cb)

            val ib = IndexBuffer.Builder()
                .indexCount(ic)
                .bufferType(IndexBuffer.Builder.IndexType.UINT)
                .build(e)
            ib.setBuffer(e, intBuf(idx))

            parts.add(Part(vb, ib, ic, matId, tx, ty, tz))
        }

        return Model(parts, matCount, matTint, matTex)
    }

    private fun floatBuf(a: FloatArray): FloatBuffer {
        val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        b.put(a); b.position(0)
        return b
    }

    private fun intBuf(a: IntArray): IntBuffer {
        val b = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        b.put(a); b.position(0)
        return b
    }

    // ------------------------------------------------------------- instances

    private fun addInstances(e: Engine, model: Model, mi: ArrayList<MaterialInstance>, out: ArrayList<Int>) {
        val instances = mi.size / model.matCount
        for (k in 0 until instances) {
            for (p in model.parts) {
                val entity = EntityManager.get().create()
                RenderableManager.Builder(1)
                    .boundingBox(Box(0f, 0f, 0f, 1f, 1f, 1f))
                    .geometry(0, RenderableManager.PrimitiveType.TRIANGLES, p.vb, p.ib, 0, p.indexCount)
                    .material(0, mi[k * model.matCount + p.matId])
                    .culling(false)
                    .receiveShadows(false)
                    .castShadows(false)
                    .build(e, entity)
                scene?.addEntity(entity)
                out.add(entity)
            }
        }
    }

    // ------------------------------------------------------------ transforms

    private val mSeg = FloatArray(16)
    private val mOut = FloatArray(16)

    private fun setPartTransform(e: Engine, entity: Int, m: FloatArray, p: Part) {
        val tm = e.transformManager
        val mtx = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            p.tx, p.ty, p.tz, 1f
        )
        mul(m, mtx, mOut)
        tm.setTransform(tm.getInstance(entity), mOut)
    }

    private fun mul(a: FloatArray, b: FloatArray, o: FloatArray) {
        for (c in 0..3) {
            for (r in 0..3) {
                var s = 0f
                for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
                o[c * 4 + r] = s
            }
        }
    }

    /** corridor segments along Z, with distance shading */
    fun setCorridor(camZ: Float, halfW: Float, halfH: Float) {
        val e = engine ?: return
        val cm = corridorModel ?: return
        try {
            val base = kotlin.math.floor((camZ / CORRIDOR_LEN).toDouble()).toFloat() * CORRIDOR_LEN - CORRIDOR_LEN
            val sx = (2f * halfW) / 3.2f
            val sy = (2f * halfH) / 3.4f
            for (k in 0 until CORRIDOR_SEGS) {
                val z = base + k * CORRIDOR_LEN
                val dz = z - camZ
                val shade = (1f - dz * 0.035f).coerceIn(0.2f, 1f)
                for (m in 0 until cm.matCount) {
                    val mi = miCorr.getOrNull(k * cm.matCount + m) ?: continue
                    setTint(mi, cm.tint[m], shade, corrMul)
                }
                // model X (length) -> world -Z, model Z (width) -> world X, Y up; floor at -halfH
                mSeg[0] = 0f; mSeg[1] = 0f; mSeg[2] = -1f; mSeg[3] = 0f
                mSeg[4] = 0f; mSeg[5] = sy; mSeg[6] = 0f; mSeg[7] = 0f
                mSeg[8] = sx; mSeg[9] = 0f; mSeg[10] = 0f; mSeg[11] = 0f
                mSeg[12] = 0f; mSeg[13] = -halfH; mSeg[14] = z; mSeg[15] = 1f
                for (i in cm.parts.indices) {
                    val ei = k * cm.parts.size + i
                    if (ei < corridorEntities.size) setPartTransform(e, corridorEntities[ei], mSeg, cm.parts[i])
                }
            }
        } catch (t: Throwable) { }
    }

    /** one wall tile: centre x, centre y (Filament, y up), world z, size */
    fun setTile(i: Int, x: Float, y: Float, z: Float, sx: Float, sy: Float) {
        val e = engine ?: return
        val wm = wallModel ?: return
        if (i < 0 || i >= MAX_TILES) return
        try {
            mSeg[0] = sx; mSeg[1] = 0f; mSeg[2] = 0f; mSeg[3] = 0f
            mSeg[4] = 0f; mSeg[5] = sy; mSeg[6] = 0f; mSeg[7] = 0f
            mSeg[8] = 0f; mSeg[9] = 0f; mSeg[10] = 1f; mSeg[11] = 0f
            mSeg[12] = x; mSeg[13] = y; mSeg[14] = z; mSeg[15] = 1f
            for (i2 in wm.parts.indices) {
                val ei = i * wm.parts.size + i2
                if (ei < wallEntities.size) setPartTransform(e, wallEntities[ei], mSeg, wm.parts[i2])
            }
        } catch (t: Throwable) { }
    }

    fun hideTile(i: Int) {
        setTile(i, 0f, -999f, 0f, 0.001f, 0.001f)
    }

    // ---------------------------------------------------------------- style

    /** hue shift a bitmap (0 = original) */
    private fun hueShift(src: Bitmap, deg: Float): Bitmap {
        if (deg == 0f) return src
        val rad = Math.toRadians(deg.toDouble())
        val c = Math.cos(rad).toFloat()
        val s = Math.sin(rad).toFloat()
        val m = floatArrayOf(
            0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0f, 0f,
            0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0f, 0f,
            0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        val p = Paint()
        p.colorFilter = ColorMatrixColorFilter(ColorMatrix(m))
        cv.drawBitmap(src, 0f, 0f, p)
        return out
    }

    /**
     * style: hue shift (degrees) for the corridor and the wall textures, colour multipliers,
     * and the background clear colour. Called when the player picks a style.
     */
    fun setStyle(corrHue: Float, wallHue: Float, corrTint: FloatArray, wallTint: FloatArray, clear: FloatArray) {
        corrMul = corrTint
        wallMul = wallTint
        val e = engine
        if (e != null && ready) {
            try {
                val newCorr = ArrayList<Texture>()
                val newWall = ArrayList<Texture>()
                for (b in corrBmp) newCorr.add(textureFrom(e, hueShift(b, corrHue)))
                for (b in wallBmp) newWall.add(textureFrom(e, hueShift(b, wallHue)))

                val cm = corridorModel
                if (cm != null) {
                    for (k in 0 until CORRIDOR_SEGS) {
                        for (m in 0 until cm.matCount) {
                            val mi = miCorr.getOrNull(k * cm.matCount + m) ?: continue
                            val ti = cm.texOf[m]
                            val t = if (ti >= 0) newCorr.getOrNull(ti) ?: whiteTex!! else whiteTex!!
                            mi.setParameter("baseColorMap", t, texSampler)
                            setTint(mi, cm.tint[m], 1f, corrMul)
                        }
                    }
                }
                val wm = wallModel
                if (wm != null) {
                    for (k in 0 until MAX_TILES) {
                        for (m in 0 until wm.matCount) {
                            val mi = miWall.getOrNull(k * wm.matCount + m) ?: continue
                            val ti = wm.texOf[m]
                            val t = if (ti >= 0) newWall.getOrNull(ti) ?: whiteTex!! else whiteTex!!
                            mi.setParameter("baseColorMap", t, texSampler)
                            setTint(mi, wm.tint[m], 1f, wallMul)
                        }
                    }
                }

                for (t in corrTexNow) { allTextures.remove(t); try { e.destroyTexture(t) } catch (x: Throwable) { } }
                for (t in wallTexNow) { allTextures.remove(t); try { e.destroyTexture(t) } catch (x: Throwable) { } }
                corrTexNow.clear(); corrTexNow.addAll(newCorr)
                wallTexNow.clear(); wallTexNow.addAll(newWall)
            } catch (t: Throwable) { }
        }
        try {
            val r = renderer
            if (r != null) {
                val co = Renderer.ClearOptions()
                co.clear = true
                co.clearColor = floatArrayOf(clear[0], clear[1], clear[2], 1.0f)
                r.setClearOptions(co)
            }
        } catch (t: Throwable) { }
    }

    // --------------------------------------------------------------- camera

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
            // camera looks along +Z; right = world +X (2D ke saath match: left/right sahi)
            val m = floatArrayOf(
                c, s, 0f, 0f,
                -s, c, 0f, 0f,
                0f, 0f, -1f, 0f,
                x, yUp, z, 1f
            )
            val tm = e.transformManager
            tm.setTransform(tm.getInstance(cameraEntity), m)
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
        try { engine?.destroy() } catch (t: Throwable) { }
        renderer = null; view = null; scene = null; swapChain = null; engine = null
    }
}
