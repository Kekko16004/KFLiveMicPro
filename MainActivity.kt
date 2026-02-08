package com.example.livemic

import android.Manifest
import android.content.pm.PackageManager
import android.media.*
import android.os.Bundle
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    private var isRunning = false
    private var thread: Thread? = null

    // Audio Config
    private val sampleRate = 44100
    private val channelConfigIn = AudioFormat.CHANNEL_IN_MONO
    private val channelConfigOut = AudioFormat.CHANNEL_OUT_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT

    // DSP Volatiles
    @Volatile private var gateThreshold = 1000.0 // RMS Threshold
    @Volatile private var inputGain = 1.0f       // Gain multiplier
    @Volatile private var lpfAlpha = 0.5f       // Smoothing factor (0.1 = heavy filter, 1.0 = no filter)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Minimal UI Layout programmatically (or you can use XML, but user asked for MainActivity code)
        // I will implement a basic layout using code for simplicity in this single-file output
        setContentView(createLayout())

        checkPermissions()
    }

    private fun createLayout(): android.widget.LinearLayout {
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(50, 50, 50, 50)
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(0xFF121212.toInt())
        }

        val title = TextView(this).apply {
            text = "LIVE MIC PRO (Anti-Larsen)"
            textSize = 24f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(0, 0, 0, 50)
        }
        layout.addView(title)

        val btnStart = Button(this).apply {
            text = "START MICROPHONE"
            textSize = 20f
            setBackgroundColor(0xFF00C853.toInt()) // Green
            setTextColor(0xFFFFFFFF.toInt())
            setOnClickListener {
                if (isRunning) {
                    stopAudio()
                    text = "START MICROPHONE"
                    setBackgroundColor(0xFF00C853.toInt())
                } else {
                    startAudio()
                    text = "STOP MICROPHONE"
                    setBackgroundColor(0xFFD50000.toInt()) // Red
                }
            }
        }
        layout.addView(btnStart)

        // Threshold Seekbar
        layout.addView(createLabel("Soglia Gate (Anti-Eco / Larsen)"))
        val sbThreshold = SeekBar(this).apply {
            max = 5000
            progress = gateThreshold.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, b: Boolean) { gateThreshold = p.toDouble() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        layout.addView(sbThreshold)

        // Gain Seekbar
        layout.addView(createLabel("Volume Input (Guadagno)"))
        val sbGain = SeekBar(this).apply {
            max = 500 // 0.0 to 5.0
            progress = (inputGain * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, b: Boolean) { inputGain = p / 100f }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        layout.addView(sbGain)

        // LPF Seekbar (Smoothing)
        layout.addView(createLabel("Filtro Passa-Basso (Smoothing)"))
        val sbLpf = SeekBar(this).apply {
            max = 100
            progress = (lpfAlpha * 100).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, b: Boolean) { 
                    // Invert: higher progress = less filtering (alpha closer to 1)
                    lpfAlpha = p / 100f 
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        layout.addView(sbLpf)

        return layout
    }

    private fun createLabel(txt: String): TextView {
        return TextView(this).apply {
            text = txt
            setTextColor(0xFFBBBBBB.toInt())
            setPadding(0, 40, 0, 10)
        }
    }

    private fun startAudio() {
        if (isRunning) return
        isRunning = true
        
        thread = Thread {
            val minBufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfigIn, audioFormat)
            
            // VOICE_COMMUNICATION captures audio optimized for voice and enables AEC if available
            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                channelConfigIn,
                audioFormat,
                minBufferSize
            )

            val audioTrack = AudioTrack(
                AudioManager.STREAM_MUSIC,
                sampleRate,
                channelConfigOut,
                audioFormat,
                minBufferSize,
                AudioTrack.MODE_STREAM
            )

            val buffer = ShortArray(minBufferSize)
            var lastSample = 0f // For LPF smoothing

            try {
                audioRecord.startRecording()
                audioTrack.play()

                while (isRunning) {
                    val readSize = audioRecord.read(buffer, 0, buffer.size)
                    if (readSize > 0) {
                        
                        // 1. RMS Calculation (Noise Gate)
                        var sum = 0.0
                        for (i in 0 until readSize) {
                            sum += buffer[i].toDouble() * buffer[i].toDouble()
                        }
                        val rms = sqrt(sum / readSize)

                        // 2. Gate Logic
                        if (rms < gateThreshold) {
                            // Mute the entire buffer if below threshold
                            for (i in 0 until readSize) buffer[i] = 0
                        } else {
                            // 3. Process Audio (LPF + Gain)
                            for (i in 0 until readSize) {
                                var sample = buffer[i].toFloat()
                                
                                // Gain
                                sample *= inputGain

                                // LPF (Single pole: Y = Y_old + alpha * (X - Y_old))
                                // Cutting high frequencies (the "fischio")
                                sample = lastSample + lpfAlpha * (sample - lastSample)
                                lastSample = sample

                                // Clipping protection
                                if (sample > 32767f) sample = 32767f
                                if (sample < -32768f) sample = -32768f

                                buffer[i] = sample.toInt().toShort()
                            }
                        }

                        audioTrack.write(buffer, 0, readSize)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                audioRecord.stop()
                audioRecord.release()
                audioTrack.stop()
                audioTrack.release()
            }
        }
        thread?.start()
    }

    private fun stopAudio() {
        isRunning = false
        thread?.join()
        thread = null
    }

    private fun checkPermissions() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAudio()
    }
}
