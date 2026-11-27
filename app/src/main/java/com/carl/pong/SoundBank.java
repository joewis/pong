package com.carl.pong;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Three short synthesised sounds: a bright "pock" for a paddle, a duller "tok" for a
 * wall, and a low thud for a point.
 *
 * They are generated as PCM at startup rather than shipped as assets: a Pong hit is
 * a decaying sine, and generating it costs a few thousand multiply-adds while giving
 * exact control over pitch, decay and level — which is the difference between a hit
 * that feels connected to the ball and a generic system beep.
 *
 * SoundPool keeps latency low and lets overlapping hits ring out; playback rate is
 * tied to ball speed, so a fast rally sounds faster as well as looking faster.
 */
final class SoundBank {

    private static final int SAMPLE_RATE = 44100;

    private final SoundPool pool;
    private final int paddleId;
    private final int wallId;
    private final int pointId;
    private boolean released;

    SoundBank(Context context) {
        SoundPool built;
        int paddle = 0;
        int wall = 0;
        int point = 0;
        try {
            built = new SoundPool.Builder()
                    .setMaxStreams(4)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .build();

            File dir = context.getCacheDir();
            float[] paddlePcm = hit(620f, 0.075f, 46f, 0.85f, 0.35f);
            float[] wallPcm = hit(285f, 0.060f, 62f, 0.55f, 0.10f);
            float[] pointPcm = hit(150f, 0.220f, 16f, 0.75f, 0.05f);

            paddle = built.load(write(dir, "paddle.wav", paddlePcm), 1);
            wall = built.load(write(dir, "wall.wav", wallPcm), 1);
            point = built.load(write(dir, "point.wav", pointPcm), 1);

            if (BuildConfig.DEBUG) {
                // Debug builds keep a copy where adb can pull it, so the tones can be
                // measured rather than assumed.
                File out = context.getExternalFilesDir("sfx");
                if (out != null) {
                    if (!out.exists() && !out.mkdirs()) throw new IOException("no sfx dir");
                    write(out, "paddle.wav", paddlePcm);
                    write(out, "wall.wav", wallPcm);
                    write(out, "point.wav", pointPcm);
                }
            }
        } catch (RuntimeException | IOException e) {
            built = null;   // a silent game beats a game that will not start
        }
        pool = built;
        paddleId = paddle;
        wallId = wall;
        pointId = point;
    }

    /** Ball speed in px/s, used to make faster hits louder and a touch higher. */
    void paddle(float speed, float maxSpeed) {
        float t = Math.max(0f, Math.min(1f, speed / Math.max(1f, maxSpeed)));
        play(paddleId, 0.55f + 0.4f * t, 0.94f + 0.18f * t);
    }

    void wall() {
        play(wallId, 0.42f, 1f);
    }

    void point() {
        play(pointId, 0.75f, 1f);
    }

    private void play(int id, float volume, float rate) {
        if (pool == null || released || id == 0) return;
        try {
            pool.play(id, volume, volume, 1, 0, rate);
        } catch (RuntimeException ignored) {
            // never let audio break a rally
        }
    }

    void release() {
        released = true;
        if (pool != null) pool.release();
    }

    /* ------------------------------------------------------------- synthesis */

    private static String write(File dir, String name, float[] samples) throws IOException {
        File out = new File(dir, name);
        byte[] wav = toWav(samples);
        try (FileOutputStream stream = new FileOutputStream(out)) {
            stream.write(wav);
        }
        return out.getAbsolutePath();
    }

    /**
     * A decaying sine with a two-millisecond attack and a breath of noise on the front.
     * The attack ramp matters: starting a sine at full amplitude produces a click that
     * sounds like a fault, not a hit.
     */
    private static float[] hit(float hz, float seconds, float decay, float amp, float noise) {
        int n = (int) (SAMPLE_RATE * seconds);
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            double t = (double) i / SAMPLE_RATE;
            double attack = Math.min(1.0, t / 0.002);
            double env = Math.exp(-t * decay) * attack;
            double body = Math.sin(2 * Math.PI * hz * t)
                    + 0.25 * Math.sin(4 * Math.PI * hz * t);   // a little brightness
            double click = noise * (Math.random() * 2 - 1) * Math.exp(-t * 220.0);
            out[i] = (float) ((body * 0.72 + click) * env * amp);
        }
        return out;
    }

    private static byte[] toWav(float[] samples) {
        int dataLength = samples.length * 2;
        ByteBuffer buffer = ByteBuffer.allocate(44 + dataLength).order(ByteOrder.LITTLE_ENDIAN);

        buffer.put("RIFF".getBytes());
        buffer.putInt(36 + dataLength);
        buffer.put("WAVE".getBytes());
        buffer.put("fmt ".getBytes());
        buffer.putInt(16);                    // PCM chunk size
        buffer.putShort((short) 1);           // PCM
        buffer.putShort((short) 1);           // mono
        buffer.putInt(SAMPLE_RATE);
        buffer.putInt(SAMPLE_RATE * 2);       // byte rate
        buffer.putShort((short) 2);           // block align
        buffer.putShort((short) 16);          // bits per sample
        buffer.put("data".getBytes());
        buffer.putInt(dataLength);

        for (float sample : samples) {
            int value = (int) (Math.max(-1f, Math.min(1f, sample)) * 32767);
            buffer.putShort((short) value);
        }
        return buffer.array();
    }
}
