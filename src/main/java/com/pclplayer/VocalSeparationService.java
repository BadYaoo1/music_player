package com.pclplayer;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.io.File;
import java.io.FileNotFoundException;
import java.net.URL;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 人声分离服务（二分离：人声 + 伴奏）。
 *
 * <p>流程：FFmpeg 统一转 44.1k/16bit/立体声 WAV → 读 PCM 成 float → 按模型输入形状分块 →
 * 逐块推理（MDX 系做 STFT / iSTFT，波形系直接吃 PCM）→ 汉宁窗重叠相加拼回整段 → 写出两个 wav。</p>
 *
 * <p>模型输入形状自动识别：
 * <ul>
 *   <li>{@code [1,4,F,T]}：MDX/UVR 系复数频谱（实/虚 × 左/右声道），n_fft = 2*(F-1)，hop = n_fft/4；</li>
 *   <li>{@code [1,2,S]}：波形域模型，直接喂 PCM。</li>
 * </ul>
 * 模型文件需自备，放在 {@code ~/.pcl-player/models/} 或 classpath 的 {@code /models/} 下。</p>
 */
public final class VocalSeparationService {

    /** 统一采样率（FFmpeg 转码与输出都用它） */
    public static final int SAMPLE_RATE = 44100;

    /** 分离结果 */
    public static final class Result {
        public final File vocals;
        public final File instrumental;

        public Result(File vocals, File instrumental) {
            this.vocals = vocals;
            this.instrumental = instrumental;
        }
    }

    private final Map<String, OrtSession> sessions = new LinkedHashMap<>();
    private OrtEnvironment env;
    private volatile boolean cancelled = false;

    // ==================== 模型管理 ====================

    /** 模型目录（不存在时会创建） */
    public Path getModelsDirectory() {
        Path dir = Paths.get(System.getProperty("user.home"), ".pcl-player", "models");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignore) {
            // 创建失败时交给调用方通过"模型不存在"提示处理
        }
        return dir;
    }

    /** 解析模型文件：外部目录优先，其次 classpath:/models/ */
    public File getModelFile(SeparationModel model) {
        if (model == null) return null;
        Path p = getModelsDirectory().resolve(model.fileName());
        if (Files.isRegularFile(p)) return p.toFile();
        URL res = VocalSeparationService.class.getResource("/models/" + model.fileName());
        if (res != null && "file".equals(res.getProtocol())) {
            try {
                return Paths.get(res.toURI()).toFile();
            } catch (Exception ignore) {
                return null;
            }
        }
        return null;
    }

    /** 当前可用的模型（只返回模型文件确实存在的） */
    public List<SeparationModel> getAvailableModels() {
        List<SeparationModel> list = new ArrayList<>();
        for (SeparationModel m : SeparationModel.values()) {
            if (getModelFile(m) != null) list.add(m);
        }
        return list;
    }

    /**
     * 确保模型已在本地：缺了就自动下载（阻塞方法，请放后台线程）。
     * 走 {@link MultiThreadDownloader}：多连接分片 + 多镜像容灾 + 断点续传。
     *
     * @param progress 0..1 下载进度，可为 null
     */
    public File ensureModel(SeparationModel model, Consumer<Double> progress) throws Exception {
        File local = getModelFile(model);
        if (local != null) return local;
        File target = new File(getModelsDirectory().toFile(), model.fileName());
        // 每个模型自带下载源（MDX 走 GitHub 镜像，Spleeter 走 HF 镜像）
        MultiThreadDownloader.download(target, null, null, progress,
                model.sources().toArray(new String[0]));
        // 模型都是几十 MB，明显过小说明下到的是错误页
        long size = target.length();
        if (size < 5L * 1024 * 1024) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw new Exception("下载内容异常（仅 " + size + " 字节）");
        }
        System.out.println("[separate] 模型已保存 " + target.getAbsolutePath());
        return target;
    }

    public synchronized void loadModel(SeparationModel model) throws Exception {
        if (model == null) throw new IllegalArgumentException("模型不能为空");
        if (sessions.containsKey(model.fileName())) return;   // 懒加载 + 缓存，避免重复加载几十 MB 模型
        File file = getModelFile(model);
        if (file == null) {
            throw new FileNotFoundException("未找到模型 " + model.fileName()
                    + "，请把 ONNX 模型放到：" + getModelsDirectory());
        }
        try {
            OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
            // CPU 推理：线程数取一半核心，避免把 UI 线程和播放线程饿死
            opts.setIntraOpNumThreads(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
            opts.setInterOpNumThreads(1);
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            OrtSession session = environment().createSession(file.getAbsolutePath(), opts);
            sessions.put(model.fileName(), session);
            System.out.println("[separate] 已加载模型 " + model.fileName());
        } catch (OrtException e) {
            throw new Exception("ONNX Runtime 初始化失败：" + e.getMessage(), e);
        }
    }

    private synchronized OrtEnvironment environment() {
        if (env == null) env = OrtEnvironment.getEnvironment();
        return env;
    }

    // ==================== 分离 ====================

    /**
     * 默认输出目录：用户音乐目录下的「分离结果」
     */
    public static File defaultOutDir() {
        return new File(System.getProperty("user.home"), "Music/分离结果");
    }

    /**
     * 执行分离（阻塞方法，请放在后台线程调用），输出到默认目录。
     */
    public Result separate(File inputAudio, SeparationModel model, Consumer<Double> progress) throws Exception {
        return separate(inputAudio, model, null, progress);
    }

    /**
     * 执行分离（阻塞方法，请放在后台线程调用）。
     *
     * @param inputAudio 输入音频（mp3/wav/flac/m4a 均可，内部用 FFmpeg 转码）
     * @param model      分离模型
     * @param outDir     输出目录，null 表示用 {@link #defaultOutDir()}
     * @param progress   进度回调 0..1，可为 null
     */
    public Result separate(File inputAudio, SeparationModel model, File outDir,
                           Consumer<Double> progress) throws Exception {
        if (inputAudio == null || !inputAudio.isFile()) throw new FileNotFoundException("音频文件不存在");
        cancelled = false;
        // 模型不在本地时先自动下载（直接调用本 API 的场景也不会因缺模型而失败）
        if (getModelFile(model) == null) ensureModel(model, progress);
        loadModel(model);
        OrtSession session = sessions.get(model.fileName());
        if (session == null) throw new IllegalStateException("模型未加载：" + model.fileName());

        // 1) 统一转码成 44.1k / 16bit / 立体声 WAV
        if (progress != null) progress.accept(0.01);
        File wav = FfmpegUtil.toWavStereo(inputAudio);
        float[][] vocals;
        float[][] instrumental;
        try {
            WavUtil.Wav w = WavUtil.read(wav);
            int n = w.frames();
            if (n <= 0) throw new Exception("音频为空，无法分离");
            float[][] src = new float[2][n];
            System.arraycopy(w.channels[0], 0, src[0], 0, n);
            if (w.channelCount() > 1) System.arraycopy(w.channels[1], 0, src[1], 0, n);
            else System.arraycopy(w.channels[0], 0, src[1], 0, n);   // 单声道复制成双声道

            // 2) 按输入形状选择推理方式，modelOut 是"模型自己那一路"
            float[][] modelOut = new float[2][n];
            Map.Entry<String, ai.onnxruntime.NodeInfo> input = session.getInputInfo().entrySet().iterator().next();
            long[] shape = ((TensorInfo) input.getValue().getInfo()).getShape();
            if (model == SeparationModel.SPLEETER_2STEM) {
                // Spleeter：幅度谱分块推理，STFT 参数固定，与 MDX 的复数谱流程不同
                runSpleeter(session, input.getKey(), src, modelOut, progress);
            } else if (shape.length == 4 && shape[1] == 4) {
                runSpectral(session, input.getKey(), shape, src, modelOut, model.stftHop(), progress);
            } else if (shape.length == 3 && shape[1] == 2) {
                runWaveform(session, input.getKey(), shape, src, modelOut, progress);
            } else {
                throw new Exception("不支持的模型输入形状：" + java.util.Arrays.toString(shape)
                        + "（期望 [1,4,F,T] 或 [1,2,S]）");
            }

            // 3) 另一路由"原音 - 模型输出"得到（二分离的天然约束）。
            // 直接复用这两块内存（原地相减），避免一首歌再多吃两份整曲 float 数组
            boolean modelIsVocal = model.kind() == SeparationModel.Kind.VOCAL;
            if (modelIsVocal) {
                vocals = modelOut;
                instrumental = src;
                for (int c = 0; c < 2; c++) {
                    for (int i = 0; i < n; i++) instrumental[c][i] -= vocals[c][i];
                }
            } else {
                instrumental = modelOut;
                vocals = src;
                for (int c = 0; c < 2; c++) {
                    for (int i = 0; i < n; i++) vocals[c][i] -= instrumental[c][i];
                }
            }
        } finally {
            // 临时 wav 一定要删，几分钟的歌会占几十 MB
            //noinspection ResultOfMethodCallIgnored
            wav.delete();
        }

        // 4) 输出到指定目录（默认 用户音乐目录/分离结果）
        if (progress != null) progress.accept(0.99);
        Path outPath = (outDir != null ? outDir : defaultOutDir()).toPath();
        Files.createDirectories(outPath);
        String base = inputAudio.getName();
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        File vocalFile = outPath.resolve(base + "_vocals.wav").toFile();
        File instFile = outPath.resolve(base + "_instrumental.wav").toFile();
        WavUtil.write16(vocalFile, vocals, SAMPLE_RATE);
        WavUtil.write16(instFile, instrumental, SAMPLE_RATE);
        if (progress != null) progress.accept(1.0);
        return new Result(vocalFile, instFile);
    }

    /**
     * Spleeter 2-stem 推理：幅度谱分块 [2,1,512,1024] → 模型输出人声幅度谱 →
     * 以「人声幅度 / 混合幅度」为掩码贴回复数谱 → iSTFT。
     *
     * <p>STFT 参数与 sherpa-onnx 的 Spleeter 默认值一致：n_fft=4096、hop=1024、hann、center=false，
     * 并且模型只接受前 1024 个频点（4096 点 FFT 共 2049 个频点，其余在重建时置零）。</p>
     */
    private void runSpleeter(OrtSession session, String inputName,
                             float[][] src, float[][] out, Consumer<Double> progress) throws Exception {
        final int nFft = 4096;
        final int hop = 1024;
        final int bins = 1024;              // 模型输入的频点数
        final int framesPerChunk = 512;
        int n = src[0].length;
        if (n < nFft) throw new Exception("音频太短（不足 4096 个采样点），无法用 Spleeter 分离");

        int numFrames = (n - nFft) / hop + 1;
        int totalFrames = numFrames;
        int pad = framesPerChunk - (numFrames % framesPerChunk);
        if (pad < framesPerChunk) totalFrames += pad;   // 补到 512 帧的整数倍

        // 复数谱按 [帧 × 1024 频点] 平铺，每声道一份
        float[][] sre = new float[2][totalFrames * bins];
        float[][] sim = new float[2][totalFrames * bins];
        float[] win = WavUtil.hann(nFft);
        float[] re = new float[nFft];
        float[] im = new float[nFft];

        // 1) 双声道 STFT（只保留前 1024 个频点）
        for (int c = 0; c < 2; c++) {
            for (int f = 0; f < numFrames; f++) {
                int off = f * hop;
                for (int i = 0; i < nFft; i++) {
                    int idx = off + i;
                    re[i] = (idx < n) ? src[c][idx] * win[i] : 0f;
                    im[i] = 0f;
                }
                Fft.transform(re, im, false);
                int base = f * bins;
                for (int k = 0; k < bins; k++) {
                    sre[c][base + k] = re[k];
                    sim[c][base + k] = im[k];
                }
            }
            if (progress != null) progress.accept(0.1 * (c + 1));
        }

        // 2) 每 512 帧一块送入模型，得到人声幅度谱并转成掩码
        int chunks = totalFrames / framesPerChunk;
        int chunkSize = framesPerChunk * bins;
        float[] input = new float[2 * chunkSize];
        for (int k = 0; k < chunks; k++) {
            if (cancelled) throw new InterruptedException("已取消分离");
            for (int c = 0; c < 2; c++) {
                int off = k * chunkSize;
                for (int i = 0; i < chunkSize; i++) {
                    float r = sre[c][off + i];
                    float m = sim[c][off + i];
                    input[c * chunkSize + i] = (float) Math.sqrt(r * r + m * m);
                }
            }
            float[] data;
            try (OnnxTensor tensor = OnnxTensor.createTensor(environment(), FloatBuffer.wrap(input),
                    new long[]{2, 1, framesPerChunk, bins});
                 OrtSession.Result res = session.run(Collections.singletonMap(inputName, tensor))) {
                OnnxTensor output = (OnnxTensor) res.get(0);
                FloatBuffer fb = output.getFloatBuffer();
                data = new float[fb.remaining()];
                fb.get(data);
            }
            for (int c = 0; c < 2; c++) {
                int off = k * chunkSize;
                for (int i = 0; i < chunkSize; i++) {
                    float r = sre[c][off + i];
                    float m = sim[c][off + i];
                    float mix = (float) Math.sqrt(r * r + m * m) + 1e-8f;
                    float mask = data[c * chunkSize + i] / mix;
                    if (mask < 0f) mask = 0f;
                    if (mask > 1f) mask = 1f;      // 掩码超过 1 会放大噪声，直接截断
                    sre[c][off + i] = r * mask;
                    sim[c][off + i] = m * mask;
                }
            }
            if (progress != null) progress.accept(0.1 + 0.7 * (k + 1) / chunks);
        }

        // 3) iSTFT：补共轭对称 → 逆变换 → 汉宁窗重叠相加
        int outLen = Math.min((totalFrames - 1) * hop + nFft, n);
        float[] norm = new float[outLen];
        float[] acc = new float[outLen];
        float[] fr = new float[nFft];
        float[] fi = new float[nFft];
        for (int c = 0; c < 2; c++) {
            java.util.Arrays.fill(acc, 0f);
            java.util.Arrays.fill(norm, 0f);
            for (int f = 0; f < totalFrames; f++) {
                java.util.Arrays.fill(fr, 0f);
                java.util.Arrays.fill(fi, 0f);
                int base = f * bins;
                for (int k = 0; k < bins; k++) {
                    fr[k] = sre[c][base + k];
                    fi[k] = sim[c][base + k];
                }
                for (int k = 1; k <= bins - 1; k++) {
                    fr[nFft - k] = fr[k];
                    fi[nFft - k] = -fi[k];
                }
                fi[0] = 0f;
                Fft.transform(fr, fi, true);
                int off = f * hop;
                int limit = Math.min(nFft, outLen - off);
                for (int i = 0; i < limit; i++) {
                    acc[off + i] += fr[i] * win[i];
                    norm[off + i] += win[i] * win[i];
                }
            }
            for (int i = 0; i < outLen; i++) {
                out[c][i] = (norm[i] > 1e-6f) ? acc[i] / norm[i] : 0f;
            }
        }
        if (progress != null) progress.accept(0.98);
    }

    /** 频谱域（MDX/UVR）推理：输入 [1,4,F,T]，实/虚 × 左/右 */
    private void runSpectral(OrtSession session, String inputName, long[] shape,
                             float[][] src, float[][] out, int hopOverride,
                             Consumer<Double> progress) throws Exception {
        int f = (int) shape[2];
        int t = (int) shape[3];
        int nFft = 2 * (f - 1);
        // hop 无法从输入形状反推：MDX-Net 固定 1024，其他模型按 n_fft/4 估计
        int hop = hopOverride > 0 ? hopOverride : Math.max(1, nFft / 4);
        // 模型固定 t 帧，对应 (t-1)*hop + nFft 个采样点
        int chunkLen = (t - 1) * hop + nFft;
        int step = Math.max(1, chunkLen / 2);   // 块间 50% 重叠
        int n = src[0].length;

        float[] frameWin = WavUtil.hann(nFft);
        float[] chunkWin = WavUtil.hann(chunkLen);
        float[] norm = new float[n];

        float[] frameRe = new float[nFft];
        float[] frameIm = new float[nFft];
        float[] in = new float[4 * f * t];
        float[] acc = new float[chunkLen];
        float[] accNorm = new float[chunkLen];

        for (int start = 0; start < n; start += step) {
            if (cancelled) throw new InterruptedException("已取消分离");
            java.util.Arrays.fill(acc, 0f);
            java.util.Arrays.fill(accNorm, 0f);

            // --- 双声道 STFT 打包成 [1,4,F,T] ---
            for (int c = 0; c < 2; c++) {
                for (int ti = 0; ti < t; ti++) {
                    int off = start + ti * hop;
                    for (int i = 0; i < nFft; i++) {
                        int idx = off + i;
                        float v = (idx >= 0 && idx < n) ? src[c][idx] : 0f;
                        frameRe[i] = v * frameWin[i];
                        frameIm[i] = 0f;
                    }
                    Fft.transform(frameRe, frameIm, false);
                    for (int k = 0; k < f; k++) {
                        in[((c * f + k) * t) + ti] = frameRe[k];              // 实部
                        in[(((2 + c) * f + k) * t) + ti] = frameIm[k];        // 虚部
                    }
                }
            }

            // --- ONNX 推理 ---
            float[] data;
            try (OnnxTensor tensor = OnnxTensor.createTensor(environment(), FloatBuffer.wrap(in),
                    new long[]{1, 4, f, t});
                 OrtSession.Result res = session.run(Collections.singletonMap(inputName, tensor))) {
                OnnxTensor output = (OnnxTensor) res.get(0);
                FloatBuffer fb = output.getFloatBuffer();
                data = new float[fb.remaining()];
                fb.get(data);
            }

            // --- iSTFT（逐声道）+ 帧级重叠相加 ---
            for (int c = 0; c < 2; c++) {
                java.util.Arrays.fill(acc, 0f);
                java.util.Arrays.fill(accNorm, 0f);
                for (int ti = 0; ti < t; ti++) {
                    for (int k = 0; k < f; k++) {
                        frameRe[k] = data[(c * f + k) * t + ti];
                        frameIm[k] = data[((2 + c) * f + k) * t + ti];
                    }
                    // 补共轭对称的另一半，iFFT 才能得到实数信号
                    for (int k = 1; k <= f - 2; k++) {
                        frameRe[nFft - k] = frameRe[k];
                        frameIm[nFft - k] = -frameIm[k];
                    }
                    frameIm[0] = 0f;
                    frameIm[f - 1] = 0f;
                    Fft.transform(frameRe, frameIm, true);

                    int off = ti * hop;
                    for (int i = 0; i < nFft; i++) {
                        acc[off + i] += frameRe[i] * frameWin[i];
                        accNorm[off + i] += frameWin[i] * frameWin[i];
                    }
                }
                for (int i = 0; i < chunkLen; i++) {
                    if (accNorm[i] > 1e-9f) acc[i] /= accNorm[i];
                }
                // 块级重叠相加
                for (int i = 0; i < chunkLen; i++) {
                    int idx = start + i;
                    if (idx >= n) break;
                    out[c][idx] += acc[i] * chunkWin[i];
                }
            }
            // 块窗范数只与位置有关，累加一次即可
            for (int i = 0; i < chunkLen; i++) {
                int idx = start + i;
                if (idx >= n) break;
                norm[idx] += chunkWin[i];
            }
            if (progress != null) {
                progress.accept(Math.min(0.98, (start + chunkLen) / (double) n));
            }
        }

        // 首尾不足一个窗的位置会欠归一，除以累计窗保证音量一致
        for (int c = 0; c < 2; c++) {
            for (int i = 0; i < n; i++) {
                if (norm[i] > 1e-6f) out[c][i] /= norm[i];
            }
        }
    }

    /** 波形域推理：输入 [1,2,S]，直接喂 PCM */
    private void runWaveform(OrtSession session, String inputName, long[] shape,
                             float[][] src, float[][] out, Consumer<Double> progress) throws Exception {
        int s = (int) shape[2];
        int step = Math.max(1, s / 2);
        int n = src[0].length;
        float[] win = WavUtil.hann(s);
        float[] in = new float[2 * s];
        float[] norm = new float[n];

        for (int start = 0; start < n; start += step) {
            if (cancelled) throw new InterruptedException("已取消分离");
            for (int c = 0; c < 2; c++) {
                for (int i = 0; i < s; i++) {
                    int idx = start + i;
                    in[c * s + i] = (idx < n) ? src[c][idx] * win[i] : 0f;
                }
            }
            float[] data;
            try (OnnxTensor tensor = OnnxTensor.createTensor(environment(), FloatBuffer.wrap(in),
                    new long[]{1, 2, s});
                 OrtSession.Result res = session.run(Collections.singletonMap(inputName, tensor))) {
                OnnxTensor output = (OnnxTensor) res.get(0);
                FloatBuffer fb = output.getFloatBuffer();
                data = new float[fb.remaining()];
                fb.get(data);
            }
            for (int c = 0; c < 2; c++) {
                for (int i = 0; i < s; i++) {
                    int idx = start + i;
                    if (idx >= n) break;
                    out[c][idx] += data[c * s + i] * win[i];
                }
            }
            for (int i = 0; i < s; i++) {
                int idx = start + i;
                if (idx >= n) break;
                norm[idx] += win[i] * win[i];
            }
            if (progress != null) {
                progress.accept(Math.min(0.98, (start + s) / (double) n));
            }
        }
        for (int c = 0; c < 2; c++) {
            for (int i = 0; i < n; i++) {
                if (norm[i] > 1e-6f) out[c][i] /= norm[i];
            }
        }
    }

    // ==================== 生命周期 ====================

    public void cancel() { cancelled = true; }

    public boolean isCancelled() { return cancelled; }

    /** 释放 ONNX 会话与运行时资源（退出程序时调用） */
    public synchronized void shutdown() {
        for (OrtSession s : sessions.values()) {
            try {
                s.close();
            } catch (Exception ignore) {
                // 关闭失败无所谓，进程即将退出
            }
        }
        sessions.clear();
        if (env != null) {
            try {
                env.close();
            } catch (Exception ignore) {
                // 同上
            }
            env = null;
        }
    }
}
