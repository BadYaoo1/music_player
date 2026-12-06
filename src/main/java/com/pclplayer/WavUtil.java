package com.pclplayer;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * 16bit PCM WAV 读写工具：内存里统一用 float[][]（[声道][采样帧]，范围 -1..1）。
 * 只处理人声分离自己链路里的文件（FFmpeg 统一转出的 44.1k / 16bit / 立体声）。
 */
public final class WavUtil {

    private WavUtil() {}

    /** 读出来的波形 */
    public static final class Wav {
        public final float[][] channels;   // [声道][采样帧]
        public final int sampleRate;

        public Wav(float[][] channels, int sampleRate) {
            this.channels = channels;
            this.sampleRate = sampleRate;
        }

        public int frames() {
            return channels.length == 0 ? 0 : channels[0].length;
        }

        public int channelCount() { return channels.length; }
    }

    /** 读取 16bit PCM WAV */
    public static Wav read(File file) throws IOException {
        byte[] all = Files.readAllBytes(file.toPath());
        if (all.length < 44) throw new IOException("不是有效的 WAV 文件（文件过短）");
        ByteBuffer bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt(0) != 0x46464952) throw new IOException("不是有效的 WAV 文件（缺少 RIFF 头）");

        int channels = 0, sampleRate = 0, bits = 0, dataOffset = -1, dataLen = 0;
        int pos = 12;
        while (pos + 8 <= all.length) {
            int id = bb.getInt(pos);
            int size = bb.getInt(pos + 4);
            int body = pos + 8;
            if (id == 0x20746D66) {                    // "fmt "
                int format = bb.getShort(body) & 0xFFFF;
                channels = bb.getShort(body + 2) & 0xFFFF;
                sampleRate = bb.getInt(body + 4);
                bits = bb.getShort(body + 14) & 0xFFFF;
                if (format != 1) throw new IOException("只支持 PCM WAV（当前 format=" + format + "）");
            } else if (id == 0x61746164) {             // "data"
                dataOffset = body;
                dataLen = Math.min(size, all.length - body);
            }
            if (size <= 0) break;
            pos = body + size + (size & 1);
        }
        if (dataOffset < 0 || channels <= 0 || sampleRate <= 0) throw new IOException("WAV 头部信息不完整");
        if (bits != 16) throw new IOException("只支持 16bit WAV（当前 " + bits + "bit）");

        int bytesPerFrame = channels * 2;
        int frames = dataLen / bytesPerFrame;
        float[][] out = new float[channels][frames];
        for (int i = 0; i < frames; i++) {
            int base = dataOffset + i * bytesPerFrame;
            for (int c = 0; c < channels; c++) {
                out[c][i] = bb.getShort(base + c * 2) / 32768f;
            }
        }
        return new Wav(out, sampleRate);
    }

    /** 写出 16bit PCM WAV（超出 -1..1 的值会被截断，避免爆音） */
    public static void write16(File file, float[][] channels, int sampleRate) throws IOException {
        int ch = channels.length;
        int frames = ch == 0 ? 0 : channels[0].length;
        int dataLen = frames * ch * 2;
        ByteBuffer bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN);

        bb.putInt(0x46464952);                       // "RIFF"
        bb.putInt(36 + dataLen);
        bb.putInt(0x45564157);                       // "WAVE"
        bb.putInt(0x20746D66);                       // "fmt "
        bb.putInt(16);
        bb.putShort((short) 1);                      // PCM
        bb.putShort((short) ch);
        bb.putInt(sampleRate);
        bb.putInt(sampleRate * ch * 2);              // byte rate
        bb.putShort((short) (ch * 2));               // block align
        bb.putShort((short) 16);                     // bits
        bb.putInt(0x61746164);                       // "data"
        bb.putInt(dataLen);

        for (int i = 0; i < frames; i++) {
            for (int c = 0; c < ch; c++) {
                float v = Math.max(-1f, Math.min(1f, channels[c][i]));
                bb.putShort((short) Math.round(v * 32767f));
            }
        }
        Files.write(file.toPath(), bb.array());
    }

    /** 周期性汉宁窗（长度须为偶数，50% 重叠时两段相加恒为 1） */
    public static float[] hann(int length) {
        float[] w = new float[length];
        for (int i = 0; i < length; i++) {
            w[i] = (float) (0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / length));
        }
        return w;
    }
}
