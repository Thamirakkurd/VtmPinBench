package com.terrasync.vtmbench

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import okhttp3.OkHttpClient
import org.oscim.android.MapView
import org.oscim.layers.tile.bitmap.BitmapTileLayer
import org.oscim.tiling.QueryResult
import org.oscim.tiling.source.OkHttpEngine
import org.oscim.tiling.source.bitmap.BitmapTileSource
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var mapView: MapView
    private lateinit var pinLayer: GpuPinLayer
    private lateinit var hud: TextView
    private lateinit var osmLayer: BitmapTileLayer
    private lateinit var satLayer: BitmapTileLayer
    private var isSat = false

    private val okTiles = AtomicInteger(0)
    private val errTiles = AtomicInteger(0)

    private val kmlPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) loadKml(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this)
        mapView = MapView(this)
        root.addView(mapView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val orig = chain.request()
                val req = orig.newBuilder()
                    .header("User-Agent", "TerraSyncVtmBench/1.0 (Android)")
                    .build()
                try {
                    val resp = chain.proceed(req)
                    if (resp.isSuccessful) okTiles.incrementAndGet() else errTiles.incrementAndGet()
                    resp
                } catch (e: Exception) {
                    errTiles.incrementAndGet()
                    throw e
                }
            }
            .build()

        val httpFactory = OkHttpEngine.OkHttpFactory(client)

        val osmSrc = object : BitmapTileSource(
            BitmapTileSource.builder()
                .url("https://a.tile.openstreetmap.org")
                .tilePath("/{z}/{x}/{y}.png")
                .zoomMin(1)
                .zoomMax(19)
                .httpFactory(httpFactory)
        ) {
            override fun getDataSource(): org.oscim.tiling.ITileDataSource {
                val base = super.getDataSource()
                return object : org.oscim.tiling.ITileDataSource by base {
                    override fun query(
                        tile: org.oscim.layers.tile.MapTile,
                        sink: org.oscim.tiling.ITileDataSink
                    ) {
                        val beforeErr = errTiles.get()
                        base.query(tile, sink)
                        if (errTiles.get() > beforeErr) {
                            sink.completed(QueryResult.FAILED)
                        }
                    }
                }
            }
        }

        val satSrc = BitmapTileSource.builder()
            .url("https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile")
            .tilePath("/{z}/{y}/{x}")
            .zoomMin(1)
            .zoomMax(17)
            .httpFactory(httpFactory)
            .build()

        osmLayer = BitmapTileLayer(mapView.map(), osmSrc)
        satLayer = BitmapTileLayer(mapView.map(), satSrc).apply { isEnabled = false }
        mapView.map().layers().add(osmLayer)
        mapView.map().layers().add(satLayer)

        hud = TextView(this).apply {
            setBackgroundColor(Color.argb(205, 15, 23, 42))
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(20, 12, 20, 12)
            text = "VTM GPU • Starting..."
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 80, 16, 12)
        }
        topBar.addView(hud, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val btnSat = Button(this).apply {
            text = "Sat"
            setOnClickListener {
                isSat = !isSat
                osmLayer.isEnabled = !isSat
                satLayer.isEnabled = isSat
                text = if (isSat) "Map" else "Sat"
                mapView.map().updateMap(true)
            }
        }
        val btnKml = Button(this).apply {
            text = "KML"
            setOnClickListener { kmlPicker.launch(arrayOf("*/*")) }
        }
        topBar.addView(btnSat)
        topBar.addView(btnKml)
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        setContentView(root)

        pinLayer = GpuPinLayer(mapView.map(), resources.displayMetrics.density) { zoom, fps ->
            runOnUiThread {
                val layerTag = if (isSat) "SAT" else "OSM"
                hud.text = String.format(
                    Locale.US,
                    "%s • %d FPS • %,d pins • z%.1f • t:%d/%d",
                    layerTag,
                    fps,
                    pinLayer.pinCount,
                    zoom,
                    okTiles.get(),
                    errTiles.get()
                )
            }
        }
        mapView.map().layers().add(pinLayer)
        mapView.map().setMapPosition(36.866, 42.988, (1 shl 14).toDouble())

        val demo = ArrayList<BenchPin>(20307)
        val cols = 143
        for (i in 0 until 20307) {
            val r = i / cols
            val c = i % cols
            val lat = 36.820 + r * 0.00065
            val lng = 42.930 + c * 0.00080
            demo.add(BenchPin(lat, lng, i % 3))
        }
        pinLayer.setPins(demo)
    }

    private fun loadKml(uri: Uri) {
        Toast.makeText(this, "Reading KML...", Toast.LENGTH_SHORT).show()
        thread {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull().orEmpty()
            val rx = Regex("""<coordinates>\s*([-\d.]+),([-\d.]+)""")
            val pins = ArrayList<BenchPin>()
            var idx = 0
            for (m in rx.findAll(text)) {
                val lng = m.groupValues[1].toDoubleOrNull() ?: continue
                val lat = m.groupValues[2].toDoubleOrNull() ?: continue
                pins.add(BenchPin(lat, lng, idx++ % 3))
            }
            runOnUiThread {
                if (pins.isEmpty()) {
                    Toast.makeText(this, "No coordinates found in file", Toast.LENGTH_LONG).show()
                } else {
                    pinLayer.setPins(pins)
                    mapView.map().setMapPosition(pins[0].lat, pins[0].lng, (1 shl 14).toDouble())
                    Toast.makeText(this, "Loaded ${pins.size} pins", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onResume() { super.onResume(); mapView.onResume() }
    override fun onPause() { mapView.onPause(); super.onPause() }
    override fun onDestroy() { mapView.onDestroy(); super.onDestroy() }
}
