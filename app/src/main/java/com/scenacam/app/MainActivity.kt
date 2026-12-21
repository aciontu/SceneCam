package com.scenacam.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity(), CameraController.Listener, SurfaceHolder.Callback {

    private lateinit var surfaceView: AutoFitSurfaceView
    private lateinit var overlay: OverlayView
    private lateinit var flash: View
    private lateinit var sceneText: TextView
    private lateinit var settingsText: TextView
    private lateinit var detailText: TextView
    private lateinit var modeButton: TextView
    private lateinit var galleryButton: TextView
    private lateinit var styleButton: TextView
    private lateinit var infoButton: TextView
    private var style = PhotoStyle.ORIGINAL
    private lateinit var zoomText: TextView
    private lateinit var scaleDetector: ScaleGestureDetector
    private var zoom = 1f
    private var multiTouch = false
    private lateinit var nightButton: TextView
    private var nightEnabled = true
    private var lastPlan: ShotPlan = ShotPlan.DEFAULT
    private var soundPool: SoundPool? = null
    private var clickSound = 0
    private lateinit var bokehButton: TextView
    private var softBlur = false

    /** O extensie a telefonului (Night Sight sau Bokeh) face fotografia; analiza scenei e oprită. */
    private val extensionOn: Boolean get() = controller?.extension != null
    private var surfaceW = 0
    private var surfaceH = 0
    private lateinit var shutter: View
    private lateinit var zoomBar: View
    private lateinit var zoomSlider: Slider
    private lateinit var brightnessBar: View
    private lateinit var brightnessSlider: Slider
    private lateinit var brightnessText: TextView

    /** Corecția de luminozitate aleasă cu bara verticală, în trepte EV. */
    private var userEv = 0f
    private var lastInput: SceneInput? = null
    private var lastDetected = Scene.AUTO

    private var controller: CameraController? = null
    private lateinit var steadiness: SteadinessMonitor
    private lateinit var orientationListener: OrientationEventListener
    private val engine = SceneEngine()

    /** null = AI alege scena; altfel scena e forțată de utilizator. */
    private var forcedScene: Scene? = null
    private var surfaceReady = false
    private var resumed = false
    private var lastPhoto: Uri? = null
    private val clearTapRing = Runnable { overlay.clearTap() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        surfaceView = findViewById(R.id.surface)
        overlay = findViewById(R.id.overlay)
        flash = findViewById(R.id.flash)
        sceneText = findViewById(R.id.scene_text)
        settingsText = findViewById(R.id.settings_text)
        detailText = findViewById(R.id.detail_text)
        modeButton = findViewById(R.id.mode_button)
        galleryButton = findViewById(R.id.gallery_button)
        shutter = findViewById(R.id.shutter)
        styleButton = findViewById(R.id.style_button)
        infoButton = findViewById(R.id.info_button)
        zoomText = findViewById(R.id.zoom_text)
        nightButton = findViewById(R.id.night_button)
        nightEnabled = getPreferences(Context.MODE_PRIVATE).getBoolean(PREF_NIGHT, true)
        nightButton.setOnClickListener {
            cycleNight()
        }

        scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                applyZoom(zoom * detector.scaleFactor)
                return true
            }
        })
        zoomText.setOnClickListener { applyZoom(1f) }

        zoomBar = findViewById(R.id.zoom_bar)
        zoomSlider = findViewById(R.id.zoom_slider)
        zoomSlider.listener = Slider.OnChange { applyZoom(zoomFromSlider(it), fromSlider = true) }

        brightnessBar = findViewById(R.id.brightness_bar)
        brightnessText = findViewById(R.id.brightness_text)
        brightnessSlider = findViewById(R.id.brightness_slider)
        brightnessSlider.vertical = true
        brightnessSlider.ticks = floatArrayOf(0.5f)
        brightnessSlider.setValue(0.5f)
        brightnessSlider.listener = Slider.OnChange { setUserEv(it * 2f * EV_RANGE - EV_RANGE, fromSlider = true) }
        brightnessText.setOnClickListener { setUserEv(0f) }

        val savedStyle = getPreferences(Context.MODE_PRIVATE).getString(PREF_STYLE, null)
        style = PhotoStyle.values().firstOrNull { it.name == savedStyle } ?: PhotoStyle.ORIGINAL

        steadiness = SteadinessMonitor(this)
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                controller?.deviceOrientation = ((orientation + 45) / 90 * 90) % 360
            }
        }

        try {
            val c = CameraController(this, this)
            controller = c
            c.style = style
            c.nightBurst = nightEnabled
            setPreviewAspect(c.previewSize.width, c.previewSize.height)
            surfaceView.holder.setFixedSize(c.previewSize.width, c.previewSize.height)
            val manual = if (c.caps.manualSensor) getString(R.string.manual_yes) else getString(R.string.manual_no)
            detailText.text = getString(
                R.string.camera_info, c.hardwareLevel, manual, c.jpegSize.width, c.jpegSize.height
            )
        } catch (e: Exception) {
            sceneText.text = getString(R.string.no_camera)
        }
        surfaceView.holder.addCallback(this)

        setUpSound()
        bokehButton = findViewById(R.id.bokeh_button)
        renderBokehButton()
        bokehButton.setOnClickListener { toggleBokeh() }

        // Bara de zoom stă pe previzualizare, cu 8dp deasupra rândului de butoane, oricât de mare e ecranul.
        // Bara de luminozitate se centrează pe porțiunea de imagine de deasupra ei.
        nightButton.viewTreeObserver.addOnGlobalLayoutListener {
            if (nightButton.height > 0 && zoomBar.height > 0 && brightnessBar.height > 0) {
                val night = IntArray(2)
                val barAt = IntArray(2)
                nightButton.getLocationOnScreen(night)
                zoomBar.getLocationOnScreen(barAt)
                val gap = (8 * resources.displayMetrics.density).toInt()
                val dy = night[1] - gap - zoomBar.height - barAt[1]
                if (dy > 1 || dy < -1) zoomBar.translationY += dy

                val frame = findViewById<View>(R.id.preview_frame)
                val frameAt = IntArray(2)
                frame.getLocationOnScreen(frameAt)
                val freeBottom = (barAt[1] + dy) - frameAt[1] - gap
                val wantedTop = (freeBottom - brightnessBar.height) / 2f
                val dTop = wantedTop - brightnessBar.top
                if (dTop > 1 || dTop < -1) brightnessBar.translationY = dTop.coerceAtMost(0f)
            }
        }
        shutter.setOnClickListener { controller?.takePhoto() }

        modeButton.setOnClickListener {
            val scenes = Scene.values()
            val current = forcedScene
            forcedScene = when {
                current == null -> scenes[0]
                current.ordinal == scenes.size - 1 -> null
                else -> scenes[current.ordinal + 1]
            }
            renderMode()
        }

        styleButton.setOnClickListener {
            val all = PhotoStyle.values()
            style = all[(style.ordinal + 1) % all.size]
            controller?.style = style
            getPreferences(Context.MODE_PRIVATE).edit().putString(PREF_STYLE, style.name).apply()
            renderStyle()
        }

        infoButton.setOnClickListener { showDiagnostics() }

        galleryButton.setOnClickListener {
            val uri = lastPhoto
            if (uri == null) {
                Toast.makeText(this, R.string.no_photo_yet, Toast.LENGTH_SHORT).show()
            } else {
                try {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.setDataAndType(uri, "image/jpeg")
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, R.string.no_gallery, Toast.LENGTH_SHORT).show()
                }
            }
        }

        overlay.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> multiTouch = false
                MotionEvent.ACTION_POINTER_DOWN -> multiTouch = true
            }
            // O atingere simplă focalizează; un gest cu două degete face doar zoom.
            if (event.actionMasked == MotionEvent.ACTION_UP && !multiTouch && !extensionOn && v.width > 0 && v.height > 0) {
                val x = (event.x / v.width).coerceIn(0f, 1f)
                val y = (event.y / v.height).coerceIn(0f, 1f)
                controller?.focusAt(x, y)
                overlay.setTap(x, y)
                overlay.removeCallbacks(clearTapRing)
                overlay.postDelayed(clearTapRing, 5000)
                v.performClick()
            }
            true
        }

        renderMode()
        renderStyle()
        renderNight()
        setUpZoomTicks()
        applyZoom(1f)
        setUserEv(0f)
    }

    private fun setPreviewAspect(longSide: Int, shortSide: Int) {
        surfaceView.setAspect(longSide, shortSide)
        findViewById<AspectFrameLayout>(R.id.preview_frame).setAspect(longSide, shortSide)
    }

    /** Noapte+ (rafala aplicației) → Night Sight (dacă telefonul îl oferă) → oprit. */
    private fun cycleNight() {
        val c = controller ?: return
        if (c.busy) return
        val google = c.nightInfo
        when {
            google != null && c.extension === google -> {
                setNightBurst(false)
                switchExtension(null)
            }
            nightEnabled && google != null -> switchExtension(google)
            else -> setNightBurst(!nightEnabled)
        }
        renderNight()
    }

    private fun setNightBurst(on: Boolean) {
        nightEnabled = on
        controller?.nightBurst = on
        getPreferences(Context.MODE_PRIVATE).edit().putBoolean(PREF_NIGHT, on).apply()
    }

    private fun renderNight() {
        val c = controller
        val google = c?.nightInfo != null && c.extension === c.nightInfo
        nightButton.text = getString(
            when {
                google -> R.string.night_sight
                nightEnabled -> R.string.night_on
                else -> R.string.night_off
            }
        )
        nightButton.setTextColor(if (google || nightEnabled) 0xFFFFD54F.toInt() else 0xFF9E9E9E.toInt())
    }

    private fun applyZoom(ratio: Float, fromSlider: Boolean = false) {
        val c = controller ?: return
        zoom = ratio.coerceIn(c.zoomMin, c.zoomMax)
        c.setZoom(zoom)
        zoomText.text = String.format("%.1f×", zoom)
        if (!fromSlider) zoomSlider.setValue(sliderFromZoom(zoom))
    }

    /** Bara de zoom e logaritmică: de la 1× la 2× ocupă cât de la 2× la 4×, ca valorile mici să fie ușor de nimerit. */
    private fun zoomFromSlider(v: Float): Float {
        val c = controller ?: return 1f
        if (c.zoomMax <= c.zoomMin) return c.zoomMin
        return (c.zoomMin * Math.pow((c.zoomMax / c.zoomMin).toDouble(), v.toDouble())).toFloat()
    }

    private fun sliderFromZoom(z: Float): Float {
        val c = controller ?: return 0f
        if (c.zoomMax <= c.zoomMin) return 0f
        return (Math.log((z / c.zoomMin).toDouble()) / Math.log((c.zoomMax / c.zoomMin).toDouble())).toFloat()
    }

    private fun setUpZoomTicks() {
        val c = controller ?: return
        if (c.zoomMax <= c.zoomMin) {
            zoomBar.visibility = View.GONE
            return
        }
        zoomSlider.ticks = floatArrayOf(1f, 2f, 4f, 8f)
            .filter { it > c.zoomMin && it < c.zoomMax }
            .map { sliderFromZoom(it) }
            .toFloatArray()
    }

    /** Corecția de luminozitate: în trepte de 0,1 EV, cu prag în jurul lui 0 ca să revii ușor la automat. */
    private fun setUserEv(ev: Float, fromSlider: Boolean = false) {
        val c = controller
        val step = c?.caps?.evStep?.takeIf { it > 0f } ?: 0.1f
        var value = (Math.round(ev.coerceIn(-EV_RANGE, EV_RANGE) / step) * step)
        if (fromSlider && Math.abs(value) < 0.15f) value = 0f
        userEv = value
        brightnessText.text = if (value == 0f) "☀ 0.0" else String.format("☀ %+.1f", value)
        brightnessText.setTextColor(if (value == 0f) 0xFFFFFFFF.toInt() else 0xFFFFD54F.toInt())
        if (!fromSlider) brightnessSlider.setValue((value + EV_RANGE) / (2f * EV_RANGE))
        if (c == null) return

        if (extensionOn) {
            c.extEvSteps = Math.round(value / step)
            c.refreshPreview()
            return
        }
        // Aplicăm imediat, fără să așteptăm următoarea analiză a scenei.
        val input = lastInput ?: return
        val scene = forcedScene ?: lastDetected
        val plan = engine.plan(scene, input, c.caps, userEv)
        c.setPlan(plan)
        lastPlan = plan
        render(plan, input, lastDetected)
    }

    private fun renderStyle() {
        styleButton.text = getString(R.string.style_label, style.title)
        if (extensionOn) renderExtension()
    }

    private fun setUpSound() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build()
        soundPool = pool
        // Sunetul de declanșator al telefonului, dacă e accesibil; altfel unul inclus în aplicație.
        val system = listOf(
            "/system/media/audio/ui/camera_click.ogg",
            "/system/media/audio/ui/Shutter.ogg",
            "/product/media/audio/ui/camera_click.ogg"
        ).firstOrNull { File(it).canRead() }
        var id = 0
        if (system != null) {
            id = try {
                pool.load(system, 1)
            } catch (e: Exception) {
                0
            }
        }
        if (id == 0) id = pool.load(this, R.raw.shutter, 1)
        clickSound = id
    }

    private fun playClick() {
        soundPool?.play(clickSound, CLICK_VOLUME, CLICK_VOLUME, 1, 0, 1f)
    }

    private fun toggleBokeh() {
        val c = controller ?: return
        if (c.busy) return
        val phone = c.bokehInfo
        if (phone == null) {
            // Telefonul nu oferă Bokeh: aplicația estompează fundalul la salvare, în orice mod.
            softBlur = !softBlur
            c.softBlur = softBlur
            renderBokehButton()
            if (extensionOn) renderExtension()
            if (softBlur) Toast.makeText(this, R.string.soft_blur_hint, Toast.LENGTH_LONG).show()
            return
        }
        switchExtension(if (c.extension === phone) null else phone)
        renderNight()
    }

    /** Repornește camera cu extensia dată sau, pentru null, în modul normal. */
    private fun switchExtension(info: ExtensionInfo?) {
        val c = controller ?: return
        c.stop()
        c.extension = info
        shutter.setBackgroundResource(R.drawable.shutter)
        overlay.setFaces(emptyList())
        overlay.clearTap()
        val size = c.activePreviewSize
        setPreviewAspect(size.width, size.height)
        // Cu o extensie, zoomul și luminozitatea merg doar dacă procesarea telefonului le acceptă.
        val zoomOk = info == null || info.zoomSupported
        val evOk = info == null || info.evSupported
        zoomSlider.isEnabled = zoomOk
        zoomText.isEnabled = zoomOk
        zoomBar.alpha = if (zoomOk) 1f else 0.35f
        brightnessSlider.isEnabled = evOk
        brightnessText.isEnabled = evOk
        brightnessBar.alpha = if (evOk) 1f else 0.35f
        if (!zoomOk) applyZoom(1f)
        c.extEvSteps = if (evOk) Math.round(userEv / (c.caps.evStep.takeIf { it > 0f } ?: 0.1f)) else 0
        renderBokehButton()
        renderExtension()
        if (size.width == surfaceW && size.height == surfaceH) {
            startCameraIfReady()
        } else {
            // Suprafața trebuie să aibă dimensiunea cerută de mod; camera pornește din surfaceChanged.
            surfaceReady = false
            surfaceView.holder.setFixedSize(size.width, size.height)
        }
    }

    private fun renderBokehButton() {
        val c = controller
        val on = softBlur || (c?.bokehInfo != null && c.extension === c.bokehInfo)
        bokehButton.setTextColor(if (on) 0xFFFFC107.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun renderExtension() {
        val info = controller?.extension
        if (info != null) {
            val night = info.type == ExtensionSupport.NIGHT
            sceneText.text = getString(if (night) R.string.night_sight_scene else R.string.bokeh_scene)
            val settings = StringBuilder(getString(if (night) R.string.night_sight_settings else R.string.bokeh_settings))
            if (softBlur) settings.append(" · ").append(getString(R.string.soft_blur_tag))
            if (style != PhotoStyle.ORIGINAL) settings.append(" · ").append(style.title)
            settingsText.text = settings.toString()
            detailText.text = getString(R.string.bokeh_detail)
        } else {
            sceneText.text = getString(R.string.starting)
            settingsText.text = ""
            detailText.text = ""
        }
    }

    private fun showDiagnostics() {
        val report = try {
            Diagnostics.report(this)
        } catch (e: Exception) {
            "Eroare: " + e.message
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val text = TextView(this)
        text.text = report
        text.textSize = 12f
        text.typeface = Typeface.MONOSPACE
        text.setTextIsSelectable(true)
        text.setPadding(pad, pad, pad, pad)
        val scroll = ScrollView(this)
        scroll.addView(text)
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostic_title)
            .setView(scroll)
            .setPositiveButton(R.string.copy) { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("ScenaCam diagnostic", report))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        steadiness.start()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        } else {
            startCameraIfReady()
        }
    }

    override fun onPause() {
        resumed = false
        steadiness.stop()
        orientationListener.disable()
        controller?.stop()
        shutter.setBackgroundResource(R.drawable.shutter)
        super.onPause()
    }

    override fun onDestroy() {
        controller?.release()
        soundPool?.release()
        soundPool = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCameraIfReady()
        } else {
            sceneText.text = getString(R.string.permission_needed)
        }
    }

    private fun startCameraIfReady() {
        val c = controller ?: return
        if (!resumed || !surfaceReady) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        c.start(surfaceView.holder.surface)
    }

    // ------------------------------------------------------------------ SurfaceHolder.Callback

    override fun surfaceCreated(holder: SurfaceHolder) {
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val c = controller ?: return
        // Așteptăm ca suprafața să aibă exact dimensiunea cerută pentru previzualizare.
        surfaceW = width
        surfaceH = height
        val wanted = c.activePreviewSize
        if (width == wanted.width && height == wanted.height) {
            surfaceReady = true
            startCameraIfReady()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        controller?.stop()
    }

    // ------------------------------------------------------------------ CameraController.Listener

    override fun onAnalysis(result: AnalysisResult) {
        val c = controller ?: return
        if (extensionOn) return
        val input = SceneInput(
            stats = result.stats,
            faces = result.faces,
            labels = result.labels,
            iso = c.aeIso,
            exposureNs = c.aeExposureNs,
            aperture = c.aeAperture,
            gyro = steadiness.value
        )
        val detected = engine.update(input)
        val scene = forcedScene ?: detected
        val plan = engine.plan(scene, input, c.caps, userEv)
        c.setPlan(plan)
        lastPlan = plan
        lastInput = input
        lastDetected = detected

        overlay.setFaces(result.faces.map { it.sensorRect.sensorToUpright(c.sensorOrientation) })
        render(plan, input, detected)
    }

    override fun onPhotoSaved(uri: Uri?, plan: ShotPlan, merged: Int, blur: BlurResult) {
        if (uri == null) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_LONG).show()
            return
        }
        lastPhoto = uri
        val message = if (merged > 1) {
            getString(R.string.saved_merged, plan.scene.title, merged)
        } else {
            getString(R.string.saved, plan.scene.title)
        } + when (blur) {
            BlurResult.OFF -> ""
            BlurResult.DONE -> " · " + getString(R.string.soft_blur_tag)
            BlurResult.NO_PERSON -> " · " + getString(R.string.soft_blur_no_person)
            BlurResult.FAILED -> " · " + getString(R.string.soft_blur_failed)
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onCaptureStarted(frames: Int) {
        // Cerc galben = ține telefonul nemișcat.
        playClick()
        shutter.setBackgroundResource(R.drawable.shutter_busy)
        flash.alpha = 0.7f
        flash.animate().alpha(0f).setDuration(250).start()
    }

    override fun onCaptureFinished(frames: Int) {
        shutter.setBackgroundResource(R.drawable.shutter)
        // La o fotografie simplă captura e aproape instantanee, deci al doilea sunet ar fi doar un ecou.
        if (frames > 1) playClick()
    }

    override fun onCameraError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ afișare

    private fun renderMode() {
        val forced = forcedScene
        modeButton.text = if (forced == null) getString(R.string.mode_ai) else forced.icon + " " + forced.title
    }

    private fun render(plan: ShotPlan, input: SceneInput, detected: Scene) {
        val forced = forcedScene
        sceneText.text = if (forced == null) {
            plan.scene.icon + "  " + plan.scene.title
        } else {
            plan.scene.icon + "  " + plan.scene.title + "  " + getString(R.string.forced_suffix, detected.title)
        }

        val sb = StringBuilder()
        val iso = plan.manualIso
        val exposure = plan.manualExposureNs
        if (plan.hdr) {
            sb.append("HDR")
        } else if (iso != null && exposure != null) {
            sb.append("ISO ").append(iso).append(" · ").append(SceneEngine.formatShutter(exposure))
            sb.append(" · ").append(getString(R.string.manual_tag))
        } else if (input.aeValid) {
            sb.append("ISO ").append(input.iso).append(" · ").append(SceneEngine.formatShutter(input.exposureNs))
            sb.append(" · ").append(getString(R.string.auto_tag))
        } else {
            sb.append(getString(R.string.auto_tag))
        }
        if (plan.evSteps != 0) sb.append(" · EV ").append(String.format("%+.1f", plan.evBias))
        if (plan.userEv != 0f) sb.append(" (").append(getString(R.string.user_ev, plan.userEv)).append(")")
        when (plan.awb) {
            Awb.DAYLIGHT -> sb.append(" · WB ").append(getString(R.string.wb_daylight))
            Awb.CLOUDY -> sb.append(" · WB ").append(getString(R.string.wb_cloudy))
            Awb.AUTO -> {
            }
        }
        if (plan.meterRect != null) sb.append(" · ").append(getString(R.string.face_metering))
        if (nightEnabled && plan.burst > 1) sb.append(" · ").append(getString(R.string.frames, plan.burst))
        if (softBlur) sb.append(" · ").append(getString(R.string.soft_blur_tag))
        if (style != PhotoStyle.ORIGINAL) sb.append(" · ").append(style.title)
        settingsText.text = sb.toString()

        val top = input.labels.entries.sortedByDescending { it.value }.take(3)
            .joinToString(", ") { it.key + " " + (it.value * 100).toInt() + "%" }
        val ev = SceneEngine.ev100(input)
        val light = if (ev == null) "" else String.format("EV %.1f · ", ev)
        detailText.text = light + plan.steadiness.title + (if (top.isEmpty()) "" else " · $top")
    }

    companion object {
        private const val REQUEST_CAMERA = 1
        private const val PREF_STYLE = "style"
        private const val PREF_NIGHT = "night"

        /** Bara de luminozitate merge de la -2 la +2 EV. */
        private const val EV_RANGE = 2f

        /** Volumul sunetului de declanșator (1 = volumul sunetelor de sistem ale telefonului). */
        private const val CLICK_VOLUME = 0.5f
    }
}
